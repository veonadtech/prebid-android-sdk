package org.prebid.mobile.api.data

/** Network-neutral impression details. [rawData] contains the network's original payload. */
data class AdImpression(val sdk: SdkType, val rawData: String?)
