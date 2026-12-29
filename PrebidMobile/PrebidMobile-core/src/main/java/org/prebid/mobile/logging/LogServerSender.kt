package org.prebid.mobile.logging

import android.os.AsyncTask
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.prebid.mobile.LogUtil
import org.prebid.mobile.PrebidMobile
import org.prebid.mobile.api.data.AdFormat
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.core.BuildConfig
import org.prebid.mobile.rendering.networking.BaseNetworkTask
import org.prebid.mobile.rendering.networking.ResponseHandler
import org.prebid.mobile.rendering.sdk.LogSampling
import org.prebid.mobile.rendering.sdk.LogSamplingMode
import org.prebid.mobile.rendering.sdk.isValidLogEndpoint
import org.prebid.mobile.rendering.utils.helpers.AppInfoManager
import org.prebid.mobile.tasksmanager.TasksManager
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.BlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

private const val OS = "ANDROID"

/**
 * Handles sending logs to a remote server using TasksManager
 */
class LogServerSender private constructor() {

    companion object {
        private val TAG = LogServerSender::class.java.simpleName
        private val FULL_PERCENT = BigDecimal.valueOf(100L)
        private const val MAX_QUEUE_SIZE = 100
        private const val BATCH_DELAY_MS = 1000L // 1 second delay between batches
        private const val MAX_RETRY_DELAY_MS = 60_000L

        @Volatile
        private var instance: LogServerSender? = null

        @JvmStatic
        @Synchronized
        fun getInstance(): LogServerSender {
            return instance ?: LogServerSender().also { instance = it }
        }
    }

    private val logQueue: BlockingQueue<LogEntry> = LinkedBlockingQueue(MAX_QUEUE_SIZE)
    private val isProcessing = AtomicBoolean(false)
    private val configLock = Any()
    private val retryHandler = Handler(Looper.getMainLooper())
    private var configurationVersion = 0L
    private var retryDelayMs = BATCH_DELAY_MS
    private data class SamplingKey(val format: AdFormat, val adUnitId: String)
    private class SamplingGroup(val keys: Set<SamplingKey>, val selected: Boolean) {
        val requestedKeys = mutableSetOf<SamplingKey>()
    }
    private val samplingGroups = mutableMapOf<SamplingKey, SamplingGroup>()
    private var activeSampling: LogSampling? = null
    private var samplingPosition = BigDecimal.ZERO
    private var requestNumber = 0L
    @Volatile
    private var serverUrl: String? = null
    @Volatile
    private var enabled = false
    internal var randomValue: () -> Double = { Random.nextDouble() }
    internal var requestSender: (String, JSONObject, (Boolean) -> Unit) -> Unit = ::sendToServer
    private val tasksManager = TasksManager.getInstance()

    /**
     * Configure the log server sender
     *
     * @param serverUrl URL of the log server endpoint
     * @param enabled   Whether to enable sending logs to server
     */
    fun configure(serverUrl: String?, enabled: Boolean, sampling: LogSampling?) {
        synchronized(configLock) {
            val validSampling = sampling?.takeIf { it.percentage in 0.0..100.0 }
            if (validSampling != activeSampling) {
                activeSampling = validSampling
                samplingPosition = if (validSampling?.mode == LogSamplingMode.RANDOM &&
                    validSampling.percentage > 0 && validSampling.percentage < 100
                ) {
                    BigDecimal.valueOf(randomValue() * 100.0)
                } else {
                    BigDecimal.ZERO
                }
            }
            val newEnabled = enabled && isValidLogEndpoint(serverUrl) && validSampling != null
            if (!newEnabled || this.serverUrl != serverUrl) {
                logQueue.clear()
                samplingGroups.clear()
                configurationVersion++
                retryDelayMs = BATCH_DELAY_MS
                isProcessing.set(false)
            }
            this.serverUrl = if (newEnabled) serverUrl else null
            this.enabled = newEnabled
        }
    }

    internal fun resetForTests() {
        synchronized(configLock) {
            enabled = false
            serverUrl = null
            samplingGroups.clear()
            activeSampling = null
            samplingPosition = BigDecimal.ZERO
            requestNumber = 0L
            logQueue.clear()
            configurationVersion++
            retryDelayMs = BATCH_DELAY_MS
            isProcessing.set(false)
            randomValue = { Random.nextDouble() }
            requestSender = ::sendToServer
        }
    }

    /**
     * Associates the SDKs participating in one ad load with the same sampling decision.
     */
    fun beginAdRequest(adFormat: AdFormat, vararg adUnitIds: String?) {
        synchronized(configLock) {
            if (!enabled) return
            val keys = adUnitIds.filterNotNull().filter { it.isNotBlank() }
                .map { SamplingKey(adFormat, it) }.toSet()
            if (keys.isNotEmpty()) registerRequest(keys)
        }
    }

    private fun registerRequest(keys: Set<SamplingKey>): SamplingGroup {
        val sampling = activeSampling ?: return SamplingGroup(keys, false)
        samplingPosition += BigDecimal.valueOf(sampling.percentage)
        // FIRST rounds the cumulative quota up, LAST rounds it down.
        val selected = when (sampling.mode) {
            LogSamplingMode.SYSTEMATIC_FIRST -> samplingPosition > BigDecimal.ZERO
            LogSamplingMode.SYSTEMATIC_LAST, LogSamplingMode.RANDOM -> samplingPosition >= FULL_PERCENT
        }
        if (selected) samplingPosition -= FULL_PERCENT
        requestNumber++
        LogUtil.debug(TAG, "Server log sampling: request=$requestNumber, percentage=${sampling.percentage}, " +
            "selected=$selected, mode=${sampling.mode}")
        return SamplingGroup(keys, selected).also { group ->
            keys.forEach { samplingGroups[it] = group }
        }
    }

    private fun groupFor(key: SamplingKey): SamplingGroup? {
        return samplingGroups[key] ?: if (key.format == AdFormat.VAST) {
            samplingGroups[SamplingKey(AdFormat.BANNER, key.adUnitId)]
                ?: samplingGroups[SamplingKey(AdFormat.INTERSTITIAL, key.adUnitId)]
        } else null
    }

    /**
     * Add a log entry to be sent to server
     */
    fun sendLog(status: SdkAdStatus, message: String, adFormat: AdFormat, adUnitId: String, sdkType: SdkType) {
        synchronized(configLock) {
            if (!enabled || serverUrl.isNullOrBlank()) return
            val key = SamplingKey(adFormat, adUnitId)
            var group = groupFor(key)
            if (group == null || (status == SdkAdStatus.REQUESTED && key in group.requestedKeys)) {
                group = registerRequest(group?.keys ?: setOf(key))
            }
            if (status == SdkAdStatus.REQUESTED) group.requestedKeys.add(key)
            if (!group.selected) return
            val entry = LogEntry(
                status = status,
                message = message,
                timestamp = getTimeStamp(),
                accountId = PrebidMobile.getPrebidServerAccountId(),
                appVersion = BuildConfig.VERSION,
                adId = PrebidMobile.getAAID(),
                os = OS,
                adFormat = adFormat.name,
                adUnitId = adUnitId,
                sdkType = sdkType
            )

            // Keep the in-flight entry at the head until the server accepts it.
            if (!logQueue.offer(entry)) {
                if (isProcessing.get()) {
                    val iterator = logQueue.iterator()
                    if (iterator.hasNext()) iterator.next()
                    if (iterator.hasNext()) {
                        iterator.next()
                        iterator.remove()
                    }
                } else {
                    logQueue.poll()
                }
                logQueue.offer(entry)
            }
        }

        processLogQueue()
    }

    private fun processLogQueue() {
        val version = synchronized(configLock) {
            if (!enabled || logQueue.isEmpty() || !isProcessing.compareAndSet(false, true)) return
            configurationVersion
        }
        tasksManager.executeOnBackgroundThread { sendLogBatch(version) }
    }

    private fun sendLogBatch(version: Long) {
        val pending = synchronized(configLock) {
            if (version != configurationVersion || !enabled) return
            val endpoint = serverUrl
            val entry = logQueue.peek()
            if (endpoint == null || entry == null) {
                isProcessing.set(false)
                return
            }
            endpoint to entry
        }
        val (endpoint, entry) = pending
        try {
            requestSender(endpoint, entry.toJson()) { success -> finishRequest(version, entry, success) }
        } catch (e: Exception) {
            LogUtil.error(TAG, "Failed to send logs to server: ${e.message}")
            finishRequest(version, entry, false)
        }
    }

    private fun finishRequest(version: Long, entry: LogEntry, success: Boolean) {
        val delay = synchronized(configLock) {
            if (version != configurationVersion || logQueue.peek() !== entry) return
            val nextDelay = if (success) {
                logQueue.poll()
                retryDelayMs = BATCH_DELAY_MS
                BATCH_DELAY_MS
            } else {
                val currentDelay = retryDelayMs
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_DELAY_MS)
                currentDelay
            }
            if (logQueue.isEmpty() || !enabled) {
                isProcessing.set(false)
                return
            }
            nextDelay
        }
        retryHandler.postDelayed({ tasksManager.executeOnBackgroundThread { sendLogBatch(version) } }, delay)
    }

    private fun sendToServer(logEndpoint: String, jsonData: JSONObject, onComplete: (Boolean) -> Unit) {
        val params = BaseNetworkTask.GetUrlParams().apply {
            url = logEndpoint
            requestType = "POST"
            queryParams = jsonData.toString()
            userAgent = AppInfoManager.getUserAgent()
            name = "logsender"
        }

        val networkTask = BaseNetworkTask(object : ResponseHandler {
            override fun onResponse(response: BaseNetworkTask.GetUrlResult) {
                if (response.isOkStatusCode) {
                    LogUtil.debug(TAG, "Logs sent successfully to server")
                    onComplete(true)
                } else {
                    LogUtil.error(TAG, "Failed to send logs to server: HTTP ${response.statusCode}")
                    onComplete(false)
                }
            }

            override fun onError(msg: String, responseTime: Long) {
                LogUtil.error(TAG, "Failed to send logs to server: $msg")
                onComplete(false)
            }

            override fun onErrorWithException(e: Exception, responseTime: Long) {
                LogUtil.error(TAG, "Failed to send logs to server: ${e.message}")
                onComplete(false)
            }
        })

        networkTask.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR, params)
    }

    private fun getTimeStamp(): String {
        val simpleFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        simpleFormat.timeZone = TimeZone.getTimeZone("UTC")
        return simpleFormat.format(Date())
    }
}
