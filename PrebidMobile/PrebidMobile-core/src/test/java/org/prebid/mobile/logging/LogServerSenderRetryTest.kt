package org.prebid.mobile.logging

import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.prebid.mobile.api.data.AdFormat
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.rendering.sdk.LogSampling
import org.prebid.mobile.testutils.BaseSetup
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [BaseSetup.testSDK])
class LogServerSenderRetryTest {
    private val sender = LogServerSender.getInstance()
    private val endpoint = "https://example.com/log"

    @Before
    fun setUp() {
        sender.resetForTests()
        sender.configure(endpoint, true, LogSampling(100.0))
    }

    @After
    fun tearDown() = sender.resetForTests()

    @Test
    fun failedLogRemainsQueuedAndIsRetriedAfterServerRecovers() {
        val requests = LinkedBlockingQueue<Pair<String, (Boolean) -> Unit>>()
        sender.requestSender = { _, json, callback -> requests.offer(json.getString("message") to callback) }

        sender.sendLog(SdkAdStatus.REQUESTED, "first", AdFormat.BANNER, "unit", SdkType.GAM)
        sender.sendLog(SdkAdStatus.REQUESTED, "second", AdFormat.BANNER, "unit", SdkType.GAM)

        val firstAttempt = requests.poll(5, TimeUnit.SECONDS)
        assertEquals("first", firstAttempt?.first)
        assertEquals(2, queuedCount())

        firstAttempt?.second?.invoke(false)
        assertEquals(2, queuedCount())

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        val retry = requests.poll(5, TimeUnit.SECONDS)
        assertEquals("first", retry?.first)
        retry?.second?.invoke(true)
        assertEquals(1, queuedCount())

        Shadows.shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        val second = requests.poll(5, TimeUnit.SECONDS)
        assertEquals("second", second?.first)
        second?.second?.invoke(true)
        assertEquals(0, queuedCount())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun oldResponseCannotRemoveLogForNewEndpoint() {
        val requests = LinkedBlockingQueue<Triple<String, String, (Boolean) -> Unit>>()
        sender.requestSender = { url, json, callback ->
            requests.offer(Triple(url, json.getString("message"), callback))
        }

        sender.sendLog(SdkAdStatus.REQUESTED, "old", AdFormat.BANNER, "unit", SdkType.GAM)
        val oldRequest = requests.poll(5, TimeUnit.SECONDS)
        assertEquals(endpoint, oldRequest?.first)

        val newEndpoint = "https://example.com/new-log"
        sender.configure(newEndpoint, true, LogSampling(100.0))
        sender.sendLog(SdkAdStatus.REQUESTED, "new", AdFormat.BANNER, "unit", SdkType.GAM)
        val newRequest = requests.poll(5, TimeUnit.SECONDS)
        assertEquals(newEndpoint, newRequest?.first)
        assertEquals("new", newRequest?.second)

        oldRequest?.third?.invoke(true)
        assertEquals(1, queuedCount())
        newRequest?.third?.invoke(true)
        assertEquals(0, queuedCount())
    }

    private fun queuedCount(): Int {
        val field = LogServerSender::class.java.getDeclaredField("logQueue")
        field.isAccessible = true
        return (field.get(sender) as Collection<*>).size
    }
}
