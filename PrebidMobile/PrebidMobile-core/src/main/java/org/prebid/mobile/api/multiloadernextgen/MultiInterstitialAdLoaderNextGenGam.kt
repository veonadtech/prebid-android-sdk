package org.prebid.mobile.api.multiloadernextgen

import android.app.Activity
import android.content.Context
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import org.prebid.mobile.LogUtil
import org.prebid.mobile.PrebidMobile
import org.prebid.mobile.api.data.AdFormat
import org.prebid.mobile.api.data.AdUnitFormat
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.api.data.AdImpression
import org.prebid.mobile.api.multiadloader.OptionalAdEvents
import org.prebid.mobile.api.multiadloader.YandexAdapterRegistry
import org.prebid.mobile.api.exceptions.AdException
import org.prebid.mobile.api.rendering.InterstitialAdUnit
import org.prebid.mobile.api.rendering.listeners.InterstitialAdUnitListener
import org.prebid.mobile.configuration.SdkConfigHolder
import org.prebid.mobile.api.multiloadernextgen.listeners.MultiInterstitialAdListenerNextGen
import org.prebid.mobile.logging.SdkAdStatus
import org.prebid.mobile.logging.SdkLogUtil
import java.util.EnumSet

class MultiInterstitialAdLoaderNextGenGam(
    private val context: Context,
    private val configId: String?,
    private val gamAdUnitId: String?,
    private val yandexAdUnitId: String?,
    private val gamLoad: (AdRequest, AdLoadCallback<InterstitialAd>) -> Unit =
        { request, callback -> InterstitialAd.load(request, callback) },
) {

    companion object {
        private val TAG = MultiInterstitialAdLoaderNextGenGam::class.java.simpleName
    }

    enum class SdkState {
        NOT_STARTED,
        LOADING,
        LOADED,
        FAILED
    }

    private var selectedSDK: SdkType? = null
    private var listener: MultiInterstitialAdListenerNextGen? = null
    private val sdkStates = mutableMapOf<SdkType, SdkState>()

    private val yandexAdapter = YandexAdapterRegistry.createInterstitial(context, yandexAdUnitId, object : OptionalAdEvents {
        override fun onLoaded(view: android.view.View?) = handleAdLoaded(SdkType.YANDEX)
        override fun onFailed(message: String?) = handleAdFailed(message, SdkType.YANDEX)
        override fun onClicked() { listener?.onAdClicked(SdkType.YANDEX) }
        override fun onImpression(impression: AdImpression?) { listener?.onImpression(impression, SdkType.YANDEX) }
        override fun onDisplayed() { listener?.onAdDisplayed(SdkType.YANDEX) }
        override fun onClosed() { listener?.onAdClosed(SdkType.YANDEX) }
        override fun onFailedToShow(message: String?) { listener?.onAdFailedToShow(message, SdkType.YANDEX) }
    })

    private val priorityOrder = YandexAdapterRegistry.activePriorityOrder(SdkConfigHolder.priorityOrderSDK, yandexAdapter != null).toMutableList()

    private val adLoaders = buildMap<SdkType, AdLoader> {
        put(SdkType.PREBID, PrebidAdLoader())
        put(SdkType.GAM, GamAdLoader())
        if (yandexAdapter != null) put(SdkType.YANDEX, object : AdLoader {
            override fun load() = yandexAdapter.load()
            override fun destroy() = yandexAdapter.destroy()
            override fun show() = yandexAdapter.show()
        })
    }

    init {
        adLoaders.keys.forEach { sdk ->
            sdkStates[sdk] = SdkState.NOT_STARTED
        }
    }

    fun setListener(listener: MultiInterstitialAdListenerNextGen) {
        this.listener = listener
    }

    fun loadAd() {
        destroy()
        selectedSDK = null
        priorityOrder.addAll(YandexAdapterRegistry.activePriorityOrder(SdkConfigHolder.priorityOrderSDK, yandexAdapter != null))

        sdkStates.keys.forEach { sdk ->
            sdkStates[sdk] = SdkState.NOT_STARTED
        }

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
        private var interstitial: InterstitialAd? = null

        override fun load() {
            if (gamAdUnitId.isNullOrEmpty()) {
                handleAdFailed("GAM AdUnitId is empty", SdkType.GAM)
                return
            }

            SdkLogUtil.info("GAM Ad requested", SdkAdStatus.REQUESTED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
            try {
                val request = AdRequest.Builder(gamAdUnitId).build()
                gamLoad(request, object : AdLoadCallback<InterstitialAd> {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        super.onAdLoaded(ad)
                        interstitial = ad
                        ad.adEventCallback = object : InterstitialAdEventCallback {
                            override fun onAdShowedFullScreenContent() {
                                super.onAdShowedFullScreenContent()
                                listener?.onAdDisplayed(SdkType.GAM)
                            }

                            override fun onAdDismissedFullScreenContent() {
                                super.onAdDismissedFullScreenContent()
                                listener?.onAdClosed(SdkType.GAM)
                            }

                            override fun onAdClicked() {
                                super.onAdClicked()
                                listener?.onAdClicked(SdkType.GAM)
                            }

                            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                                super.onAdFailedToShowFullScreenContent(error)
                                listener?.onAdFailedToShow(error.message, SdkType.GAM)
                            }
                        }
                        handleAdLoaded(SdkType.GAM)
                        SdkLogUtil.info("GAM Ad loaded", SdkAdStatus.LOADED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        super.onAdFailedToLoad(loadAdError)
                        handleAdFailed(loadAdError.message, SdkType.GAM)
                        SdkLogUtil.info(
                            "GAM Ad failed to load: ${loadAdError.message}", SdkAdStatus.FAILED,
                            AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM
                        )
                    }
                })
            } catch (t: Throwable) {
                handleAdFailed(t.message, SdkType.GAM)
            }
        }

        override fun show() {
            interstitial?.show(context as Activity)
        }

        override fun destroy() {
            interstitial = null
            LogUtil.debug(TAG, "Ad destroyed: ${SdkType.GAM}")
        }
    }



    private interface AdLoader {
        fun load()
        fun show()
        fun destroy()
    }

}
