package org.prebid.mobile.api.multiadloader

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.admanager.AdManagerAdRequest
import com.google.android.gms.ads.admanager.AdManagerInterstitialAd
import com.google.android.gms.ads.admanager.AdManagerInterstitialAdLoadCallback
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.api.multiadloader.listeners.MultiInterstitialAdListener
import org.prebid.mobile.configuration.SdkConfigHolder
import org.prebid.mobile.logging.SdkLogUtil
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class MultiInterstitialAdLoaderTest {

    private lateinit var activity: Activity
    private lateinit var listener: MultiInterstitialAdListener
    private lateinit var gamStatic: MockedStatic<AdManagerInterstitialAd>
    private lateinit var logStatic: MockedStatic<SdkLogUtil>
    private val loadCallbacks = mutableListOf<AdManagerInterstitialAdLoadCallback>()
    private lateinit var originalPriority: List<SdkType>

    @Before
    fun setUp() {
        originalPriority = SdkConfigHolder.priorityOrderSDK
        SdkConfigHolder.priorityOrderSDK = listOf(SdkType.GAM)
        activity = Robolectric.buildActivity(Activity::class.java).create().get()
        listener = Mockito.mock(MultiInterstitialAdListener::class.java)
        logStatic = Mockito.mockStatic(SdkLogUtil::class.java)
        gamStatic = Mockito.mockStatic(AdManagerInterstitialAd::class.java)
        gamStatic.`when`<Unit> {
            AdManagerInterstitialAd.load(
                any(Context::class.java),
                any(String::class.java),
                any(AdManagerAdRequest::class.java),
                any(AdManagerInterstitialAdLoadCallback::class.java)
            )
        }.thenAnswer { invocation ->
            loadCallbacks.add(invocation.getArgument(3))
            null
        }
    }

    @After
    fun tearDown() {
        gamStatic.close()
        logStatic.close()
        SdkConfigHolder.priorityOrderSDK = originalPriority
    }

    private fun newLoader(): MultiInterstitialAdLoader =
        MultiInterstitialAdLoader(activity, "config-id", "gam/unit").also { it.setListener(listener) }

    private fun loadGamAd(index: Int): Pair<AdManagerInterstitialAd, FullScreenContentCallback> {
        val ad = Mockito.mock(AdManagerInterstitialAd::class.java)
        loadCallbacks[index].onAdLoaded(ad)
        val captor = ArgumentCaptor.forClass(FullScreenContentCallback::class.java)
        verify(ad).setFullScreenContentCallback(captor.capture())
        return ad to captor.value
    }

    @Test
    fun gamEventsAreForwardedOnceAndAdCannotShowTwice() {
        val loader = newLoader()
        loader.loadAd()
        val (ad, callback) = loadGamAd(0)

        loader.showAd()
        loader.showAd()
        verify(ad, times(1)).show(activity)
        verify(listener).onAdFailedToShow("GAM interstitial is already displayed", SdkType.GAM)

        callback.onAdShowedFullScreenContent()
        callback.onAdImpression()
        callback.onAdClicked()
        callback.onAdDismissedFullScreenContent()
        callback.onAdDismissedFullScreenContent()

        verify(listener).onAdDisplayed(SdkType.GAM)
        verify(listener).onImpression(SdkType.GAM)
        verify(listener).onAdClicked(SdkType.GAM)
        verify(listener, times(1)).onAdClosed(SdkType.GAM)
        loader.showAd()
        verify(ad, times(1)).show(activity)
    }

    @Test
    fun displayedAdKeepsItsCallbackAcrossReload() {
        val loader = newLoader()
        loader.loadAd()
        val (_, callback) = loadGamAd(0)
        loader.showAd()

        loader.loadAd()
        callback.onAdShowedFullScreenContent()
        loader.showAd()
        verify(listener).onAdDisplayed(SdkType.GAM)
        verify(listener).onAdFailedToShow("GAM interstitial is already displayed", SdkType.GAM)

        callback.onAdDismissedFullScreenContent()
        val (nextAd, _) = loadGamAd(1)
        loader.showAd()
        verify(nextAd).show(activity)
    }

    @Test
    fun showFailureAllowsAnotherAdToLoadAndShow() {
        val loader = newLoader()
        loader.loadAd()
        val (_, callback) = loadGamAd(0)
        loader.showAd()

        val error = Mockito.mock(AdError::class.java)
        Mockito.`when`(error.message).thenReturn("GAM show failed")
        callback.onAdFailedToShowFullScreenContent(error)
        verify(listener).onAdFailedToShow("GAM show failed", SdkType.GAM)

        loader.loadAd()
        val (nextAd, _) = loadGamAd(1)
        loader.showAd()
        verify(nextAd).show(activity)
    }
}
