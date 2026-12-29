package org.prebid.mobile.logging

import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.prebid.mobile.PrebidMobile
import org.prebid.mobile.api.data.AdFormat
import org.prebid.mobile.api.data.SdkType
import org.prebid.mobile.rendering.sdk.LogSampling
import org.prebid.mobile.rendering.sdk.SdkConfigLoader
import org.prebid.mobile.rendering.sdk.Level
import org.prebid.mobile.rendering.sdk.SdkConfig
import org.prebid.mobile.testutils.BaseSetup
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.BlockingQueue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [BaseSetup.testSDK])
class LogServerSenderSamplingTest {
    private val sender = LogServerSender.getInstance()
    private val firstEndpoint = "https://example.com/first"
    private val secondEndpoint = "https://example.com/second"

    private fun enabled() = LogServerSender::class.java.getDeclaredField("enabled").let {
        it.isAccessible = true
        it.getBoolean(sender)
    }

    @Suppress("UNCHECKED_CAST")
    private fun queue() = LogServerSender::class.java.getDeclaredField("logQueue").let {
        it.isAccessible = true
        it.get(sender) as BlockingQueue<LogEntry>
    }

    @Before
    fun setUp() = sender.resetForTests()

    @After
    fun tearDown() {
        sender.resetForTests()
        PrebidMobile.setSdkLogState(null)
    }

    @Test
    fun systematicModesChooseFixedPositionsWithinOneLaunch() {
        sender.randomValue = { error("Systematic sampling must not draw a random phase") }
        sender.requestSender = { _, _, _ -> }

        fun sample(mode: String, percentage: Int): List<String> {
            val config = SdkConfigLoader().parseConfigResponse("""
                {"isActive":true,"sdkType":["GAM"],"level":"INFO","priority":["GAM"],
                 "logEndpoint":"$firstEndpoint","sampling":{"mode":"$mode","percentage":$percentage}}
            """.trimIndent())
            val before = queue().size
            for (number in 1..8) {
                // Reapplying the same configuration must preserve the sequence.
                sender.configure(config.logEndpoint, config.isActive, config.sampling)
                sender.sendLog(SdkAdStatus.REQUESTED, "$number", AdFormat.BANNER, "unit", SdkType.GAM)
                sender.sendLog(SdkAdStatus.LOADED, "loaded $number", AdFormat.BANNER, "unit", SdkType.GAM)
            }
            return queue().drop(before).map { it.message }
        }

        assertEquals(listOf("1", "loaded 1", "5", "loaded 5"), sample("SYSTEMATIC_FIRST", 25))
        assertEquals(listOf("4", "loaded 4", "8", "loaded 8"), sample("SYSTEMATIC_LAST", 25))
        assertEquals(listOf("1", "3", "5", "7"), sample("SYSTEMATIC_FIRST", 50).filterNot { it.startsWith("loaded") })
        assertEquals(listOf("2", "4", "6", "8"), sample("SYSTEMATIC_LAST", 50).filterNot { it.startsWith("loaded") })
        assertTrue(sample("SYSTEMATIC_FIRST", 0).isEmpty())
        assertEquals(16, sample("SYSTEMATIC_LAST", 100).size)
    }

    @Test
    fun zeroAndHundredPercentHaveDeterministicOutcomes() {
        sender.resetForTests()
        sender.randomValue = { error("Random must not be used at 0%") }
        sender.configure(firstEndpoint, true, LogSampling(0.0))
        assertTrue(enabled())
        sender.sendLog(SdkAdStatus.REQUESTED, "request", AdFormat.BANNER, "unit", SdkType.GAM)
        assertTrue(queue().isEmpty())
        sender.configure(firstEndpoint, true, LogSampling(100.0))
        assertTrue(enabled())

        sender.resetForTests()
        sender.randomValue = { error("Random must not be used at 100%") }
        sender.configure(firstEndpoint, true, LogSampling(100.0))
        assertTrue(enabled())
    }

    @Test
    fun fiftyPercentAlternatesRequestsAndKeepsCallbacksTogetherAcrossSdks() {
        sender.randomValue = { 0.0 }
        sender.configure(firstEndpoint, true, LogSampling(50.0))
        sender.requestSender = { _, _, _ -> }

        sender.beginAdRequest(AdFormat.BANNER, "prebid-banner", "gam-banner")
        sender.sendLog(SdkAdStatus.REQUESTED, "first GAM", AdFormat.BANNER, "gam-banner", SdkType.GAM)
        sender.sendLog(SdkAdStatus.REQUESTED, "first Prebid", AdFormat.BANNER, "prebid-banner", SdkType.PREBID)
        sender.sendLog(SdkAdStatus.FAILED, "first failed", AdFormat.BANNER, "gam-banner", SdkType.GAM)
        assertTrue(queue().isEmpty())

        sender.beginAdRequest(AdFormat.BANNER, "prebid-banner", "gam-banner")
        sender.sendLog(SdkAdStatus.REQUESTED, "second GAM", AdFormat.BANNER, "gam-banner", SdkType.GAM)
        sender.sendLog(SdkAdStatus.REQUESTED, "second Prebid", AdFormat.BANNER, "prebid-banner", SdkType.PREBID)
        sender.sendLog(SdkAdStatus.FAILED, "second failed", AdFormat.BANNER, "gam-banner", SdkType.GAM)
        assertEquals(listOf("second GAM", "second Prebid", "second failed"), queue().map { it.message })

        sender.beginAdRequest(AdFormat.INTERSTITIAL, "prebid-interstitial", "gam-interstitial")
        sender.sendLog(SdkAdStatus.REQUESTED, "third GAM", AdFormat.INTERSTITIAL, "gam-interstitial", SdkType.GAM)
        assertEquals(3, queue().size)

        sender.beginAdRequest(AdFormat.INTERSTITIAL, "prebid-interstitial", "gam-interstitial")
        sender.sendLog(SdkAdStatus.REQUESTED, "fourth GAM", AdFormat.INTERSTITIAL, "gam-interstitial", SdkType.GAM)
        assertEquals("fourth GAM", queue().last().message)
    }

    @Test
    fun fivePercentSelectsEveryTwentiethRequest() {
        sender.randomValue = { 0.0 }
        sender.configure(firstEndpoint, true, LogSampling(5.0))
        sender.requestSender = { _, _, _ -> }
        repeat(19) { index ->
            sender.sendLog(SdkAdStatus.REQUESTED, "request $index", AdFormat.BANNER, "unit", SdkType.GAM)
        }
        assertTrue(queue().isEmpty())
        sender.sendLog(SdkAdStatus.REQUESTED, "request 20", AdFormat.BANNER, "unit", SdkType.GAM)
        assertEquals("request 20", queue().single().message)
    }

    @Test
    fun fiftyPercentCanStartWithSelectedRequest() {
        sender.randomValue = { 0.75 }
        sender.configure(firstEndpoint, true, LogSampling(50.0))
        sender.requestSender = { _, _, _ -> }

        sender.sendLog(SdkAdStatus.REQUESTED, "first", AdFormat.BANNER, "unit", SdkType.GAM)
        sender.sendLog(SdkAdStatus.LOADED, "first loaded", AdFormat.BANNER, "unit", SdkType.GAM)
        sender.sendLog(SdkAdStatus.REQUESTED, "second", AdFormat.BANNER, "unit", SdkType.GAM)
        sender.sendLog(SdkAdStatus.LOADED, "second loaded", AdFormat.BANNER, "unit", SdkType.GAM)

        assertEquals(listOf("first", "first loaded"), queue().map { it.message })
    }

    @Test
    fun invalidConfigurationAndDisableClearQueuedEntries() {
        sender.resetForTests()
        sender.configure(firstEndpoint, true, LogSampling(100.0))
        val entry = LogEntry(SdkAdStatus.REQUESTED, "request", "now", "account", "version",
            "ad", "ANDROID", "BANNER", "unit", SdkType.GAM)
        queue().add(entry)
        sender.configure(secondEndpoint, true, LogSampling(100.0))
        assertTrue(queue().isEmpty())

        queue().add(entry)
        sender.configure(secondEndpoint, false, LogSampling(100.0))
        assertFalse(enabled())
        assertTrue(queue().isEmpty())

        sender.configure(secondEndpoint, true, null)
        assertFalse(enabled())
        sender.configure("http://example.com/insecure", true, LogSampling(100.0))
        assertFalse(enabled())
    }

    @Test
    fun existingLevelAndSdkTypeFiltersStillBlockServerEntries() {
        sender.configure(firstEndpoint, true, LogSampling(100.0))
        PrebidMobile.setSdkLogState(SdkConfig(true, listOf(SdkType.GAM), Level.NONE,
            listOf(SdkType.GAM), firstEndpoint, LogSampling(100.0)))
        SdkLogUtil.info("request", SdkAdStatus.REQUESTED, AdFormat.BANNER, "unit", SdkType.GAM)
        assertTrue(queue().isEmpty())

        PrebidMobile.setSdkLogState(SdkConfig(true, listOf(SdkType.PREBID), Level.INFO,
            listOf(SdkType.GAM), firstEndpoint, LogSampling(100.0)))
        SdkLogUtil.info("request", SdkAdStatus.REQUESTED, AdFormat.BANNER, "unit", SdkType.GAM)
        assertTrue(queue().isEmpty())
    }
}
