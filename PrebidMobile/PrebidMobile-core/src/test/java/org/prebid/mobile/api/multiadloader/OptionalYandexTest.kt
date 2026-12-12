package org.prebid.mobile.api.multiadloader

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.verify
import org.mockito.Mockito.mock
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.api.multiadloader.listeners.MultiBannerViewListener
import org.prebid.mobile.api.multiloadernextgen.MultiBannerLoaderNextGenGam
import org.prebid.mobile.configuration.SdkConfigHolder
import org.prebid.mobile.test.utils.WhiteBox

class OptionalYandexTest {
    @Test
    fun loadersCanRunWithoutRegisteredYandex() {
        YandexAdapterRegistry.unregister()
        assertNull(YandexAdapterRegistry.factory)
        val originalOrder = SdkConfigHolder.priorityOrderSDK
        try {
            SdkConfigHolder.priorityOrderSDK = listOf(SdkType.YANDEX)
            val context = mock(Context::class.java)
            MultiBannerLoaderLegacyGam(context, null, null, null, "yandex").loadAd()
            MultiInterstitialAdLoaderLegacyGam(context, null, null, "yandex").loadAd()
            MultiBannerLoaderNextGenGam(context, null, null, null, "yandex").loadAd()
            assertFalse(YandexAdapterRegistry.activePriorityOrder(SdkConfigHolder.priorityOrderSDK, false).contains(SdkType.YANDEX))
        } finally {
            SdkConfigHolder.priorityOrderSDK = originalOrder
        }
    }

    @Test
    fun gamStillStartsWhenYandexIsNotRegistered() {
        YandexAdapterRegistry.unregister()
        val originalOrder = SdkConfigHolder.priorityOrderSDK
        try {
            SdkConfigHolder.priorityOrderSDK = listOf(SdkType.YANDEX, SdkType.GAM)
            val listener = mock(MultiBannerViewListener::class.java)
            val loader = MultiBannerLoaderLegacyGam(mock(Context::class.java), null, null, null, "yandex")
            loader.setListener(listener)
            loader.loadAd()
            verify(listener).onAdFailed("GAM AdUnitId is empty", SdkType.GAM)
            @Suppress("UNCHECKED_CAST")
            val states = WhiteBox.getInternalState(loader, "sdkStates") as Map<SdkType, *>
            assertFalse(states.containsKey(SdkType.YANDEX))
            assertTrue(states.containsKey(SdkType.GAM))
        } finally {
            SdkConfigHolder.priorityOrderSDK = originalOrder
        }
    }
}
