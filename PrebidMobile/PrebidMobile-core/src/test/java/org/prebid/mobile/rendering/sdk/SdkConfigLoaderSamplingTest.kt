package org.prebid.mobile.rendering.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.testutils.BaseSetup
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [BaseSetup.testSDK])
class SdkConfigLoaderSamplingTest {
    private val loader = SdkConfigLoader()

    private fun config(extra: String) = """
        {"isActive":true,"sdkType":["PREBID","GAM"],"level":"INFO",
         "priority":["GAM","PREBID"],$extra}
    """.trimIndent()

    @Test
    fun parsesLogEndpointSamplingAndExistingPriority() {
        val result = loader.parseConfigResponse(config(""""logEndpoint":"https://example.com/log","sampling":{"mode":"RANDOM","percentage":5}"""))
        assertEquals("https://example.com/log", result.logEndpoint)
        assertEquals(5.0, result.sampling?.percentage)
        assertEquals(listOf(SdkType.GAM, SdkType.PREBID), result.priority)
    }

    @Test
    fun missingSamplingDefaultsToAllRequests() {
        val result = loader.parseConfigResponse(config(""""logEndpoint":"https://example.com/log""""))
        assertEquals(100.0, result.sampling?.percentage)
    }

    @Test
    fun missingOrInvalidLogEndpointDisablesServerLoggingConfig() {
        assertNull(loader.parseConfigResponse(config(""""sampling":{"mode":"RANDOM","percentage":5}""")).logEndpoint)
        assertNull(loader.parseConfigResponse(config(""""endpoint":"https://example.com/log"""")).logEndpoint)
        assertNull(loader.parseConfigResponse(config(""""logEndpoint":"http://example.com/log"""")).logEndpoint)
        assertNull(loader.parseConfigResponse(config(""""logEndpoint":"not-a-url"""")).logEndpoint)
    }

    @Test
    fun invalidExplicitSamplingDoesNotDefaultToAllRequests() {
        for (sampling in listOf(
            """{"mode":"OTHER","percentage":5}""",
            """{"mode":"RANDOM","percentage":-1}""",
            """{"mode":"RANDOM","percentage":101}""",
            """{"mode":"RANDOM","percentage":"5"}""",
            "null"
        )) {
            val result = loader.parseConfigResponse(config(""""logEndpoint":"https://example.com/log","sampling":$sampling"""))
            assertNull(result.sampling)
        }
    }
}
