package org.prebid.mobile.rendering.sdk

import org.prebid.mobile.api.data.SdkType
import java.net.URI

data class SdkConfig @JvmOverloads constructor(
    val isActive: Boolean,
    val sdkType: List<SdkType>,
    val level: Level,
    val priority: List<SdkType>,
    val logEndpoint: String? = null,
    val sampling: LogSampling? = LogSampling(100.0),
)

enum class LogSamplingMode {
    RANDOM, SYSTEMATIC_FIRST, SYSTEMATIC_LAST
}

/** Share of ad requests selected for server logging. */
data class LogSampling @JvmOverloads constructor(
    val percentage: Double,
    val mode: LogSamplingMode = LogSamplingMode.RANDOM
)

internal fun isValidLogEndpoint(value: String?): Boolean = try {
    if (value.isNullOrBlank()) false else {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && uri.fragment == null
    }
} catch (_: Exception) {
    false
}

enum class Level {
    WARN, ERROR, INFO, ASSERT, VERBOSE, NONE, DEBUG
}
