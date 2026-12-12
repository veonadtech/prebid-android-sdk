package org.prebid.mobile.api.multiadloader

import android.content.Context
import android.view.View
import org.prebid.mobile.AdSize
import org.prebid.mobile.api.data.AdImpression
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.LogUtil

interface OptionalAdAdapter {
    val view: View? get() = null
    fun load()
    fun show() = Unit
    fun destroy()
}

interface OptionalAdEvents {
    fun onLoaded(view: View? = null)
    fun onFailed(message: String?)
    fun onClicked() = Unit
    fun onImpression(impression: AdImpression?) = Unit
    fun onDisplayed() = Unit
    fun onClosed() = Unit
    fun onFailedToShow(message: String?) = Unit
}

interface YandexAdapterFactory {
    fun createBanner(context: Context, size: AdSize?, adUnitId: String?, events: OptionalAdEvents): OptionalAdAdapter
    fun createInterstitial(context: Context, adUnitId: String?, events: OptionalAdEvents): OptionalAdAdapter
}

object YandexAdapterRegistry {
    @Volatile var factory: YandexAdapterFactory? = null
        private set

    @JvmStatic fun register(adapterFactory: YandexAdapterFactory) {
        factory = adapterFactory
    }

    @JvmStatic fun unregister() {
        factory = null
    }

    internal fun createBanner(context: Context, size: AdSize?, adUnitId: String?, events: OptionalAdEvents): OptionalAdAdapter? =
        try { factory?.createBanner(context, size, adUnitId, events) }
        catch (error: Throwable) {
            LogUtil.warning("YandexAdapterRegistry", "Unable to create Yandex banner adapter: ${error.message}")
            null
        }

    internal fun createInterstitial(context: Context, adUnitId: String?, events: OptionalAdEvents): OptionalAdAdapter? =
        try { factory?.createInterstitial(context, adUnitId, events) }
        catch (error: Throwable) {
            LogUtil.warning("YandexAdapterRegistry", "Unable to create Yandex interstitial adapter: ${error.message}")
            null
        }

    internal fun activePriorityOrder(order: List<SdkType>, available: Boolean): List<SdkType> {
        if (SdkType.YANDEX in order && !available) {
            LogUtil.warning("YandexAdapterRegistry", "Yandex is in priorityOrderSDK but its adapter is unavailable or not registered")
        }
        return order.filter { it != SdkType.YANDEX || available }
    }
}
