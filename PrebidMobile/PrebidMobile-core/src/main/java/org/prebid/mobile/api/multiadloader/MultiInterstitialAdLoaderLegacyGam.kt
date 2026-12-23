package org.prebid.mobile.api.multiadloader

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError as GamAdError
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.admanager.AdManagerAdRequest
import com.google.android.gms.ads.admanager.AdManagerInterstitialAd
import com.google.android.gms.ads.admanager.AdManagerInterstitialAdLoadCallback
import com.yandex.mobile.ads.common.AdError
import com.yandex.mobile.ads.common.AdRequest
import com.yandex.mobile.ads.common.AdRequestError
import com.yandex.mobile.ads.common.ImpressionData
import com.yandex.mobile.ads.interstitial.InterstitialAd
import com.yandex.mobile.ads.interstitial.InterstitialAdEventListener
import com.yandex.mobile.ads.interstitial.InterstitialAdLoadListener
import com.yandex.mobile.ads.interstitial.InterstitialAdLoader
import org.prebid.mobile.LogUtil
import org.prebid.mobile.PrebidMobile
import org.prebid.mobile.api.data.AdFormat
import org.prebid.mobile.api.data.AdUnitFormat
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.api.exceptions.AdException
import org.prebid.mobile.api.multiadloader.listeners.MultiInterstitialAdListener
import org.prebid.mobile.api.rendering.InterstitialAdUnit
import org.prebid.mobile.api.rendering.listeners.InterstitialAdUnitListener
import org.prebid.mobile.configuration.SdkConfigHolder
import org.prebid.mobile.logging.SdkAdStatus
import org.prebid.mobile.logging.SdkLogUtil
import java.util.EnumSet

class MultiInterstitialAdLoaderLegacyGam(
    private val context: Context,
    private val configId: String?,
    private val gamAdUnitId: String?,
    private val yandexAdUnitId: String?,
) {

    companion object {
        private val TAG = MultiInterstitialAdLoaderLegacyGam::class.java.simpleName
    }

    enum class SdkState {
        NOT_STARTED,
        LOADING,
        LOADED,
        FAILED
    }

    private var selectedSDK: SdkType? = null
    private var listener: MultiInterstitialAdListener? = null
    private val sdkStates = mutableMapOf<SdkType, SdkState>()
    private val priorityOrder = SdkConfigHolder.priorityOrderSDK.toMutableList()
    private val gamAdLoader = GamAdLoader()

    private val adLoaders = mapOf(
        SdkType.PREBID to PrebidAdLoader(),
        SdkType.GAM to gamAdLoader,
        SdkType.YANDEX to YandexAdLoader()
    )

    init {
        SdkType.values().forEach { sdk ->
            sdkStates[sdk] = SdkState.NOT_STARTED
        }
    }

    fun setListener(listener: MultiInterstitialAdListener) {
        this.listener = listener
    }

    fun loadAd() {
        destroy()
        selectedSDK = null

        sdkStates.keys.forEach { sdk ->
            sdkStates[sdk] = SdkState.NOT_STARTED
        }
        priorityOrder.addAll(SdkConfigHolder.priorityOrderSDK)

        val order = priorityOrder.toList()
        order.forEach { sdk ->
            if (sdk != SdkType.PREBID) {
                setSdkState(sdk, SdkState.LOADING)
                adLoaders[sdk]?.load()
            }
        }

        if (priorityOrder.firstOrNull() == SdkType.PREBID) {
            setSdkState(SdkType.PREBID, SdkState.LOADING)
            adLoaders[SdkType.PREBID]?.load()
        }
    }

    fun showAd() {
        if (gamAdLoader.isDisplaying()) {
            listener?.onAdFailedToShow("GAM interstitial is already displayed", SdkType.GAM)
            return
        }
        selectedSDK?.let { sdk ->
            adLoaders[sdk]?.show()
        } ?: run {
            listener?.onAdFailedToShow("No loaded interstitial ad to show", null)
        }
    }

    fun destroy() {
        priorityOrder.clear()
        adLoaders.values.forEach { it.destroy() }
        sdkStates.keys.forEach { sdk ->
            sdkStates[sdk] = SdkState.NOT_STARTED
        }
    }

    private fun setSdkState(sdk: SdkType, state: SdkState) {
        sdkStates[sdk] = state
    }

    private fun getSdkState(sdk: SdkType): SdkState {
        return sdkStates[sdk] ?: SdkState.NOT_STARTED
    }

    private fun handleAdLoaded(sdk: SdkType) {
        setSdkState(sdk, SdkState.LOADED)
        selectSdkIfFirstPriority(sdk)
    }

    private fun handleAdFailed(error: String?, sdk: SdkType) {
        LogUtil.debug(TAG, "Ad failed $sdk: $error")
        setSdkState(sdk, SdkState.FAILED)
        priorityOrder.remove(sdk)
        selectSdkIfFirstPriority(sdk)
        listener?.onAdFailed(error, sdk)
    }

    private fun selectSdkIfFirstPriority(sdk: SdkType) {
        if (selectedSDK != null) return

        if (isFirstPriorityAndLoaded()) {
            selectedSDK = getFirstLoadedSdk()
            selectedSDK?.let {
                cancelOtherRequests(it)
                listener?.onAdLoaded(it)
            }
        } else {
            maybeLoadPrebid(sdk)
        }
    }

    private fun isFirstPriorityAndLoaded(): Boolean {
        return priorityOrder.firstOrNull()?.let { firstPriority ->
            getSdkState(firstPriority) == SdkState.LOADED
        } ?: false
    }

    private fun getFirstLoadedSdk(): SdkType? {
        return priorityOrder.firstOrNull { sdk ->
            getSdkState(sdk) == SdkState.LOADED
        }
    }

    private fun cancelOtherRequests(successfulSdk: SdkType) {
        adLoaders.keys
            .filter { it != successfulSdk }
            .forEach { sdk ->
                adLoaders[sdk]?.destroy()
                setSdkState(sdk, SdkState.NOT_STARTED)
            }
    }

    private fun maybeLoadPrebid(sdk: SdkType) {
        if (sdk == SdkType.PREBID) return

        if (getSdkState(SdkType.PREBID) == SdkState.NOT_STARTED && priorityOrder.contains(SdkType.PREBID)) {
            val prebidIndex = priorityOrder.indexOf(SdkType.PREBID)
            if (prebidIndex != -1) {
                val highPrioritySDKs = priorityOrder.take(prebidIndex)

                val allHighPriorityFailed = highPrioritySDKs.all { highPrioritySdk ->
                    getSdkState(highPrioritySdk) == SdkState.FAILED
                }

                if (allHighPriorityFailed) {
                    setSdkState(SdkType.PREBID, SdkState.LOADING)
                    adLoaders[SdkType.PREBID]?.load()
                }
            }
        }
    }

    private inner class PrebidAdLoader : AdLoader {
        private var interstitial: InterstitialAdUnit? = null

        override fun load() {
            if (!PrebidMobile.isSdkInitialized()) {
                handleAdFailed("Prebid SDK is not initialized!", SdkType.PREBID)
                return
            }

            if (configId.isNullOrEmpty()) {
                handleAdFailed("ConfigId is empty", SdkType.PREBID)
                return
            }

            interstitial = InterstitialAdUnit(context, configId, EnumSet.of(AdUnitFormat.BANNER)).apply {
                setInterstitialAdUnitListener(object : InterstitialAdUnitListener {
                    override fun onAdLoaded(unit: InterstitialAdUnit?) = handleAdLoaded(SdkType.PREBID)
                    override fun onAdDisplayed(unit: InterstitialAdUnit?) = listener?.onAdDisplayed(SdkType.PREBID) ?: Unit
                    override fun onAdFailed(unit: InterstitialAdUnit?, e: AdException?) =
                        handleAdFailed(e?.message ?: "Unknown error", SdkType.PREBID)

                    override fun onAdClicked(unit: InterstitialAdUnit?) = listener?.onAdClicked(SdkType.PREBID) ?: Unit
                    override fun onAdClosed(unit: InterstitialAdUnit?) = listener?.onAdClosed(SdkType.PREBID) ?: Unit
                })
                loadAd()
            }
        }

        override fun show() {
            interstitial?.show()
        }

        override fun destroy() {
            interstitial?.destroy()
            interstitial = null
            LogUtil.debug(TAG, "Ad destroyed: ${SdkType.PREBID}")
        }
    }

    private inner class GamAdLoader : AdLoader {
        private var interstitial: AdManagerInterstitialAd? = null
        private var displayedInterstitial: AdManagerInterstitialAd? = null

        fun isDisplaying() = displayedInterstitial != null

        override fun load() {
            if (gamAdUnitId.isNullOrEmpty()) {
                handleAdFailed("GAM AdUnitId is empty", SdkType.GAM)
                return
            }

            SdkLogUtil.info("GAM Ad requested", SdkAdStatus.REQUESTED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
            val request = AdManagerAdRequest.Builder().build()
            AdManagerInterstitialAd.load(context, gamAdUnitId, request, object : AdManagerInterstitialAdLoadCallback() {
                override fun onAdLoaded(interstitialAd: AdManagerInterstitialAd) {
                    interstitial = interstitialAd
                    interstitialAd.fullScreenContentCallback = object : FullScreenContentCallback() {
                        override fun onAdShowedFullScreenContent() {
                            if (displayedInterstitial !== interstitialAd) return
                            listener?.onAdDisplayed(SdkType.GAM)
                            SdkLogUtil.info("GAM Ad shown", SdkAdStatus.DISPLAYED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdImpression() {
                            if (displayedInterstitial !== interstitialAd) return
                            listener?.onImpression(null, SdkType.GAM)
                            SdkLogUtil.info("GAM Ad impression", SdkAdStatus.IMPRESSION, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdClicked() {
                            if (displayedInterstitial !== interstitialAd) return
                            listener?.onAdClicked(SdkType.GAM)
                            SdkLogUtil.info("GAM Ad clicked", SdkAdStatus.CLICKED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdDismissedFullScreenContent() {
                            if (displayedInterstitial !== interstitialAd) return
                            displayedInterstitial = null
                            listener?.onAdClosed(SdkType.GAM)
                            SdkLogUtil.info("GAM Ad closed", SdkAdStatus.CLOSED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdFailedToShowFullScreenContent(adError: GamAdError) {
                            if (displayedInterstitial !== interstitialAd) return
                            displayedInterstitial = null
                            listener?.onAdFailedToShow(adError.message, SdkType.GAM)
                            SdkLogUtil.info("GAM Ad failed to show: ${adError.message}", SdkAdStatus.FAILED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }
                    }
                    handleAdLoaded(SdkType.GAM)
                    SdkLogUtil.info("GAM Ad loaded", SdkAdStatus.LOADED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    handleAdFailed(loadAdError.message, SdkType.GAM)
                    SdkLogUtil.info(
                        "GAM Ad failed to load: ${loadAdError.message}", SdkAdStatus.FAILED,
                        AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM
                    )
                }
            })
        }

        override fun show() {
            val activity = context as? Activity
            if (activity == null) {
                reportShowFailure("GAM interstitial requires an Activity context")
                return
            }
            interstitial?.let { ad ->
                displayedInterstitial = ad
                interstitial = null
                try {
                    ad.show(activity)
                } catch (e: Exception) {
                    if (displayedInterstitial === ad) {
                        displayedInterstitial = null
                        reportShowFailure(e.message ?: "GAM interstitial failed to show")
                    }
                }
            }
        }

        private fun reportShowFailure(message: String) {
            listener?.onAdFailedToShow(message, SdkType.GAM)
            SdkLogUtil.info("GAM Ad failed to show: $message", SdkAdStatus.FAILED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
        }

        override fun destroy() {
            interstitial = null
            LogUtil.debug(TAG, "Ad destroyed: ${SdkType.GAM}")
        }
    }

    private inner class YandexAdLoader : AdLoader {
        private var interstitialAd: InterstitialAd? = null
        private var interstitialAdLoader: InterstitialAdLoader? = null

        override fun load() {
            if (yandexAdUnitId.isNullOrEmpty()) {
                handleAdFailed("Yandex AdUnitId is empty", SdkType.YANDEX)
                return
            }

            interstitialAdLoader = InterstitialAdLoader(context)
            val adRequest = AdRequest.Builder(yandexAdUnitId).build()

            SdkLogUtil.info("Yandex Ad requested", SdkAdStatus.REQUESTED, AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX)
            interstitialAdLoader?.loadAd(adRequest, createLoadListener())
        }

        private fun createLoadListener(): InterstitialAdLoadListener =
            object : InterstitialAdLoadListener {
                override fun onAdLoaded(ad: InterstitialAd) {
                    SdkLogUtil.info("Yandex Ad loaded", SdkAdStatus.LOADED, AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX)
                    interstitialAd = ad
                    handleAdLoaded(SdkType.YANDEX)
                }

                override fun onAdFailedToLoad(adRequestError: AdRequestError) {
                    SdkLogUtil.info(
                        "Yandex Ad failed to load: ${adRequestError.description}", SdkAdStatus.FAILED,
                        AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX
                    )
                    handleAdFailed(adRequestError.description, SdkType.YANDEX)
                }
            }

        private fun createAdEventListener(): InterstitialAdEventListener =
            object : InterstitialAdEventListener {
                override fun onAdShown() {
                    listener?.onAdDisplayed(SdkType.YANDEX) ?: Unit
                    SdkLogUtil.info(
                        "Yandex Ad shown", SdkAdStatus.DISPLAYED,
                        AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX
                    )
                }

                override fun onAdFailedToShow(adError: AdError) {
                    listener?.onAdFailedToShow(adError.description, SdkType.YANDEX) ?: Unit
                    SdkLogUtil.info(
                        "Yandex Ad failed to show: ${adError.description}", SdkAdStatus.FAILED,
                        AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX
                    )
                    // Clean resources after Ad dismissed
                    interstitialAd?.setAdEventListener(null)
                    interstitialAd = null
                }

                override fun onAdDismissed() {
                    listener?.onAdClosed(SdkType.YANDEX) ?: Unit
                    SdkLogUtil.info(
                        "Yandex Ad closed", SdkAdStatus.CLOSED,
                        AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX
                    )
                    // Clean resources after Ad dismissed
                    interstitialAd?.setAdEventListener(null)
                    interstitialAd = null
                }

                override fun onAdClicked() {
                    listener?.onAdClicked(SdkType.YANDEX) ?: Unit
                    SdkLogUtil.info(
                        "Yandex Ad clicked", SdkAdStatus.CLICKED,
                        AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX
                    )
                }

                override fun onAdImpression(impressionData: ImpressionData?) {
                    listener?.onImpression(impressionData, SdkType.YANDEX) ?: Unit
                    SdkLogUtil.info(
                        "Yandex Ad impression", SdkAdStatus.IMPRESSION,
                        AdFormat.INTERSTITIAL, yandexAdUnitId, SdkType.YANDEX
                    )
                }
            }

        override fun show() {
            interstitialAd?.apply {
                setAdEventListener(createAdEventListener())
                show(context as Activity)
            }
        }

        override fun destroy() {
            interstitialAd?.setAdEventListener(null)
            interstitialAd = null
            interstitialAdLoader = null
            LogUtil.debug(TAG, "Ad destroyed: ${SdkType.YANDEX}")
        }
    }

    private interface AdLoader {
        fun load()
        fun show()
        fun destroy()
    }
}
