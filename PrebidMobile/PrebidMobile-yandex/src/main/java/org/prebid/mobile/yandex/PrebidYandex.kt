package org.prebid.mobile.yandex

import android.app.Activity
import android.content.Context
import android.view.View
import com.yandex.mobile.ads.banner.BannerAdEventListener
import com.yandex.mobile.ads.banner.BannerAdSize
import com.yandex.mobile.ads.banner.BannerAdView
import com.yandex.mobile.ads.common.AdError
import com.yandex.mobile.ads.common.AdRequest
import com.yandex.mobile.ads.common.AdRequestError
import com.yandex.mobile.ads.common.ImpressionData
import com.yandex.mobile.ads.interstitial.InterstitialAd
import com.yandex.mobile.ads.interstitial.InterstitialAdEventListener
import com.yandex.mobile.ads.interstitial.InterstitialAdLoadListener
import com.yandex.mobile.ads.interstitial.InterstitialAdLoader
import org.prebid.mobile.AdSize
import org.prebid.mobile.api.data.AdFormat
import org.prebid.mobile.api.data.AdImpression
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.api.multiadloader.OptionalAdAdapter
import org.prebid.mobile.api.multiadloader.OptionalAdEvents
import org.prebid.mobile.api.multiadloader.YandexAdapterFactory
import org.prebid.mobile.api.multiadloader.YandexAdapterRegistry
import org.prebid.mobile.logging.SdkAdStatus
import org.prebid.mobile.logging.SdkLogUtil

/** Register once before creating a multi-ad loader. The app supplies com.yandex.android:mobileads. */
object PrebidYandex {
    @JvmStatic fun register() = YandexAdapterRegistry.register(Factory)

    private object Factory : YandexAdapterFactory {
        override fun createBanner(context: Context, size: AdSize?, adUnitId: String?, events: OptionalAdEvents): OptionalAdAdapter =
            BannerAdapter(context, size, adUnitId, events)

        override fun createInterstitial(context: Context, adUnitId: String?, events: OptionalAdEvents): OptionalAdAdapter =
            InterstitialAdapter(context, adUnitId, events)
    }

    private class BannerAdapter(
        private val context: Context,
        private val size: AdSize?,
        private val adUnitId: String?,
        private val events: OptionalAdEvents
    ) : OptionalAdAdapter {
        private var banner: BannerAdView? = null
        private var loaded = false
        override val view: View? get() = banner

        override fun load() {
            if (adUnitId.isNullOrEmpty()) return events.onFailed("Yandex AdUnitId is empty")
            val bannerSize = size ?: return events.onFailed("Yandex adSize is null")
            loaded = false
            try {
                banner = BannerAdView(context).apply {
                    setAdSize(BannerAdSize.fixed(context, bannerSize.width, bannerSize.height))
                    setBannerAdEventListener(object : BannerAdEventListener {
                        override fun onAdLoaded() {
                            if (!loaded) {
                                loaded = true
                                log("Yandex Ad loaded", SdkAdStatus.LOADED, AdFormat.BANNER, adUnitId)
                                events.onLoaded(this@apply)
                            }
                        }

                        override fun onAdFailedToLoad(error: AdRequestError) {
                            log("Yandex Ad failed to load: ${error.description}", SdkAdStatus.FAILED, AdFormat.BANNER, adUnitId)
                            events.onFailed(error.description)
                        }

                        override fun onAdClicked() {
                            events.onClicked()
                            log("Yandex Ad clicked", SdkAdStatus.CLICKED, AdFormat.BANNER, adUnitId)
                        }

                        override fun onImpression(impressionData: ImpressionData?) {
                            events.onImpression(AdImpression(SdkType.YANDEX, impressionData?.rawData))
                            log("Yandex Ad impression", SdkAdStatus.IMPRESSION, AdFormat.BANNER, adUnitId)
                        }
                    })
                    log("Yandex Ad requested", SdkAdStatus.REQUESTED, AdFormat.BANNER, adUnitId)
                    loadAd(AdRequest.Builder(adUnitId).build())
                }
            } catch (error: Throwable) {
                destroy()
                events.onFailed("Yandex SDK error: ${error.message}")
            }
        }

        override fun destroy() {
            try { banner?.destroy() } catch (_: Throwable) { /* A mismatched SDK must not block other networks. */ }
            banner = null
            loaded = false
        }
    }

    private class InterstitialAdapter(
        private val context: Context,
        private val adUnitId: String?,
        private val events: OptionalAdEvents
    ) : OptionalAdAdapter {
        private var ad: InterstitialAd? = null
        private var loader: InterstitialAdLoader? = null

        override fun load() {
            if (adUnitId.isNullOrEmpty()) return events.onFailed("Yandex AdUnitId is empty")
            try {
                loader = InterstitialAdLoader(context)
                log("Yandex Ad requested", SdkAdStatus.REQUESTED, AdFormat.INTERSTITIAL, adUnitId)
                loader?.loadAd(AdRequest.Builder(adUnitId).build(), object : InterstitialAdLoadListener {
                    override fun onAdLoaded(interstitialAd: InterstitialAd) {
                        ad = interstitialAd
                        log("Yandex Ad loaded", SdkAdStatus.LOADED, AdFormat.INTERSTITIAL, adUnitId)
                        events.onLoaded()
                    }

                    override fun onAdFailedToLoad(error: AdRequestError) {
                        log("Yandex Ad failed to load: ${error.description}", SdkAdStatus.FAILED, AdFormat.INTERSTITIAL, adUnitId)
                        events.onFailed(error.description)
                    }
                })
            } catch (error: Throwable) {
                destroy()
                events.onFailed("Yandex SDK error: ${error.message}")
            }
        }

        override fun show() {
            try {
                ad?.apply {
                    setAdEventListener(object : InterstitialAdEventListener {
                        override fun onAdShown() {
                            events.onDisplayed()
                            log("Yandex Ad shown", SdkAdStatus.DISPLAYED, AdFormat.INTERSTITIAL, adUnitId)
                        }

                        override fun onAdFailedToShow(error: AdError) {
                            events.onFailedToShow(error.description)
                            log("Yandex Ad failed to show: ${error.description}", SdkAdStatus.FAILED, AdFormat.INTERSTITIAL, adUnitId)
                            destroy()
                        }

                        override fun onAdDismissed() {
                            events.onClosed()
                            log("Yandex Ad closed", SdkAdStatus.CLOSED, AdFormat.INTERSTITIAL, adUnitId)
                            destroy()
                        }

                        override fun onAdClicked() {
                            events.onClicked()
                            log("Yandex Ad clicked", SdkAdStatus.CLICKED, AdFormat.INTERSTITIAL, adUnitId)
                        }

                        override fun onAdImpression(impressionData: ImpressionData?) {
                            events.onImpression(AdImpression(SdkType.YANDEX, impressionData?.rawData))
                            log("Yandex Ad impression", SdkAdStatus.IMPRESSION, AdFormat.INTERSTITIAL, adUnitId)
                        }
                    })
                    show(context as Activity)
                }
            } catch (error: Throwable) {
                events.onFailedToShow("Yandex SDK error: ${error.message}")
                destroy()
            }
        }

        override fun destroy() {
            try { ad?.setAdEventListener(null) } catch (_: Throwable) { /* A mismatched SDK must not block other networks. */ }
            ad = null
            loader = null
        }
    }

    private fun log(message: String, status: SdkAdStatus, format: AdFormat, id: String?) {
        SdkLogUtil.info(message, status, format, id, SdkType.YANDEX)
    }
}
