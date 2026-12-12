package org.prebid.mobile.api.multiadloader.listeners

import org.prebid.mobile.api.data.AdImpression
import org.prebid.mobile.api.data.SdkType

interface MultiInterstitialAdListener {

    fun onAdLoaded(sdk: SdkType)
    fun onAdFailed(error: String?, sdk: SdkType?)
    fun onAdDisplayed(sdk: SdkType)
    fun onAdFailedToShow(error: String?, sdk: SdkType?)
    fun onAdClicked(sdk: SdkType)
    fun onAdClosed(sdk: SdkType)
    fun onImpression(impressionData: AdImpression?, sdk: SdkType)

}