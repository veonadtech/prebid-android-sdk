package org.prebid.mobile.api.multiadloader

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.admanager.AdManagerAdRequest
import com.google.android.gms.ads.admanager.AdManagerInterstitialAd
import com.google.android.gms.ads.admanager.AdManagerInterstitialAdLoadCallback
import org.prebid.mobile.LogUtil
import org.prebid.mobile.api.data.AdFormat
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.api.multiloadercommon.BaseMultiInterstitialAdLoader
import org.prebid.mobile.logging.SdkAdStatus
import org.prebid.mobile.logging.SdkLogUtil

class MultiInterstitialAdLoaderLegacyGam(
    context: Context,
    configId: String?,
    gamAdUnitId: String?,
) : BaseMultiInterstitialAdLoader(context, configId, gamAdUnitId) {

    override fun createGamAdLoader(): AdLoader = GamAdLoader()

    private inner class GamAdLoader : AdLoader {
        private var interstitial: AdManagerInterstitialAd? = null
        private var displayedInterstitial: AdManagerInterstitialAd? = null

        override fun isDisplaying() = displayedInterstitial != null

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
                            notifyAdDisplayed(SdkType.GAM)
                            SdkLogUtil.info("GAM Ad shown", SdkAdStatus.DISPLAYED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdImpression() {
                            if (displayedInterstitial !== interstitialAd) return
                            notifyAdImpression(SdkType.GAM)
                            SdkLogUtil.info("GAM Ad impression", SdkAdStatus.IMPRESSION, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdClicked() {
                            if (displayedInterstitial !== interstitialAd) return
                            notifyAdClicked(SdkType.GAM)
                            SdkLogUtil.info("GAM Ad clicked", SdkAdStatus.CLICKED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdDismissedFullScreenContent() {
                            if (displayedInterstitial !== interstitialAd) return
                            displayedInterstitial = null
                            notifyAdClosed(SdkType.GAM)
                            SdkLogUtil.info("GAM Ad closed", SdkAdStatus.CLOSED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
                        }

                        override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                            if (displayedInterstitial !== interstitialAd) return
                            displayedInterstitial = null
                            notifyAdFailedToShow(adError.message, SdkType.GAM)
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
            notifyAdFailedToShow(message, SdkType.GAM)
            SdkLogUtil.info("GAM Ad failed to show: $message", SdkAdStatus.FAILED, AdFormat.INTERSTITIAL, gamAdUnitId, SdkType.GAM)
        }

        override fun destroy() {
            interstitial = null
            LogUtil.debug(logTag, "Ad destroyed: ${SdkType.GAM}")
        }
    }

}
