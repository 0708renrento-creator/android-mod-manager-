package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreRuntimeLogAnalyzerTest {
    @Test
    fun missingLogExplainsHowToCreateRuntimeEvidence() {
        val report = FusionCoreRuntimeLogAnalyzer.analyze(null)
        assertEquals("BepInExログなし", report.status)
        assertFalse(report.startupComplete)
        assertTrue(report.details.contains("FusionCoreから"))
    }

    @Test
    fun reportsCompletedChainloaderAndPluginAttempts() {
        val log = """
            [Info : BepInEx] Chainloader initialized
            [Info : BepInEx] 2 plugins to load
            [Info : BepInEx] Loading [Alpha 1.0.0]
            [Info : BepInEx] Loading [Beta 2.0.0]
            [Message : BepInEx] Chainloader startup complete
        """.trimIndent()
        val report = FusionCoreRuntimeLogAnalyzer.analyze(log, "LogOutput.log", 100L)
        assertTrue(report.startupComplete)
        assertEquals(2, report.pluginsDiscovered)
        assertEquals(listOf("Alpha 1.0.0", "Beta 2.0.0"), report.pluginLoadAttempts)
        assertTrue(report.pluginLoadFailures.isEmpty())
        assertTrue(report.status.contains("失敗なし"))
    }

    @Test
    fun reportsPluginLoadFailures() {
        val log = """
            [Info : BepInEx] Chainloader initialized
            [Info : BepInEx] 2 plugins to load
            [Info : BepInEx] Loading [Alpha 1.0.0]
            [Error : BepInEx] Error loading [Alpha 1.0.0]: missing method
            [Error : BepInEx] Could not load [Beta 1.0.0] because it has missing dependencies
            [Message : BepInEx] Chainloader startup complete
        """.trimIndent()
        val report = FusionCoreRuntimeLogAnalyzer.analyze(log)
        assertTrue(report.startupComplete)
        assertEquals(2, report.pluginLoadFailures.size)
        assertTrue(report.errorLines.any { it.contains("missing method") })
        assertTrue(report.status.contains("エラーあり"))
    }

    @Test
    fun distinguishesZeroDiscoveredPlugins() {
        val log = """
            [Info : BepInEx] Chainloader initialized
            [Info : BepInEx] 0 plugins to load
            [Message : BepInEx] Chainloader startup complete
        """.trimIndent()
        val report = FusionCoreRuntimeLogAnalyzer.analyze(log)
        assertEquals(0, report.pluginsDiscovered)
        assertTrue(report.status.contains("未検出"))
    }

    @Test
    fun reportsIncompleteStartupAndCrashLog() {
        val log = """
            [Info : BepInEx] Chainloader initialized
            [Info : BepInEx] 1 plugin to load
            [Fatal : BepInEx] Failed to initialize plugin system
        """.trimIndent()
        val report = FusionCoreRuntimeLogAnalyzer.analyze(
            log,
            "LogOutput.log",
            200L,
            "java_crash_1.txt",
            "Example crash"
        )
        assertFalse(report.startupComplete)
        assertTrue(report.status.contains("エラー"))
        assertEquals("java_crash_1.txt", report.crashLogName)
        assertTrue(report.crashExcerpt.contains("Example crash"))
    }

    @Test
    fun doesNotTreatCompletionMarkerAsCurrentStartupWithoutInitializationMarker() {
        val log = """
            [Message : BepInEx] Chainloader startup complete
            [Info : BepInEx] Logging resumed
        """.trimIndent()
        val report = FusionCoreRuntimeLogAnalyzer.analyze(log)
        assertFalse(report.startupComplete)
        assertTrue(report.status.contains("Chainloader未完了"))
    }

    @Test
    fun ignoresEarlierLaunchAttemptsWhenLastChainloaderStartExists() {
        val log = """
            [Info : BepInEx] Chainloader initialized
            [Info : BepInEx] 1 plugin to load
            [Info : BepInEx] Loading [Old 1.0.0]
            [Error : BepInEx] Error loading [Old 1.0.0]: old failure
            [Message : BepInEx] Chainloader startup complete
            [Info : BepInEx] Chainloader initialized
            [Info : BepInEx] 1 plugin to load
            [Info : BepInEx] Loading [New 1.0.0]
            [Message : BepInEx] Chainloader startup complete
        """.trimIndent()
        val report = FusionCoreRuntimeLogAnalyzer.analyze(log)
        assertEquals(listOf("New 1.0.0"), report.pluginLoadAttempts)
        assertTrue(report.pluginLoadFailures.isEmpty())
    }
}