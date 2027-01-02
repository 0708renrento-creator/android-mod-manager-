package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreRuntimeLaunchEvidenceTest {
    private val session = "12345678-1234-1234-1234-123456789abc"

    @Test
    fun ignoresLogsWhenNoManagerLaunchRequestExists() {
        val report = analyze(
            events = event("BOOTSTRAP_ACTIVITY_CREATED", 11_000L),
            logModified = 50_000L,
            chainloaderComplete = true
        )
        assertEquals(FusionCoreRuntimeEvidenceState.NO_REQUEST, report.state)
    }

    @Test
    fun rejectsMalformedAndCrossSessionEvents() {
        val old = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
        val raw = listOf(
            "bad-line",
            "10000\t123\tinvalid-session\tLAUNCH_REQUESTED\t",
            "10000\t123\t$session\tBAD EVENT\t",
            event("LAUNCH_REQUESTED", 10_000L),
            event("BOOTSTRAP_ACTIVITY_CREATED", 11_000L, session = old)
        ).joinToString("\n")
        val report = analyze(raw, 30_000L, true)
        assertEquals(FusionCoreRuntimeEvidenceState.BOOTSTRAP_START_NOT_CONFIRMED, report.state)
    }

    @Test
    fun reportsPreflightFailure() {
        val report = analyze(
            events = event("LAUNCH_REQUESTED", 10_000L) +
                event("LAUNCH_FAILED", 10_010L, "DEVICE_ABI_UNSUPPORTED"),
            logModified = null,
            chainloaderComplete = false
        )
        assertEquals(FusionCoreRuntimeEvidenceState.LAUNCH_FAILED, report.state)
        assertTrue(report.message.contains("DEVICE_ABI_UNSUPPORTED"))
    }

    @Test
    fun distinguishesAcceptedIntentFromBootstrapProcessCreation() {
        val accepted = event("LAUNCH_REQUESTED", 10_000L) +
            event("BOOTSTRAP_START_ACCEPTED", 10_100L)
        assertEquals(
            FusionCoreRuntimeEvidenceState.BOOTSTRAP_PROCESS_NOT_REACHED,
            analyze(accepted, 20_000L, true).state
        )
    }

    @Test
    fun detectsFallbackStubInsteadOfGameActivityHandoff() {
        val raw = event("LAUNCH_REQUESTED", 10_000L) +
            event("BOOTSTRAP_START_ACCEPTED", 10_100L) +
            event("BOOTSTRAP_ACTIVITY_CREATED", 10_200L) +
            event("FALLBACK_STUB_CREATED", 10_300L, "dev.allofus.fusioncore.StubActivity")
        assertEquals(
            FusionCoreRuntimeEvidenceState.FALLBACK_STUB_REACHED,
            analyze(raw, 20_000L, true).state
        )
    }

    @Test
    fun reportsTheLastObservedBootstrapPhaseWhenBootstrapFails() {
        val raw = event("LAUNCH_REQUESTED", 10_000L) +
            event("BOOTSTRAP_START_ACCEPTED", 10_100L) +
            event("BOOTSTRAP_ACTIVITY_CREATED", 10_200L) +
            event("BOOTSTRAP_PHASE_PREPARING", 10_250L) +
            event("BOOTSTRAP_PHASE_EXTRACTING_RUNTIME", 10_300L) +
            event("BOOTSTRAP_PHASE_ERROR", 10_400L)
        val report = analyze(raw, null, false)
        assertEquals(FusionCoreRuntimeEvidenceState.BOOTSTRAP_FAILED_AT_PHASE, report.state)
        assertTrue(report.message.contains("BOOTSTRAP_PHASE_EXTRACTING_RUNTIME"))
    }

    @Test
    fun reportsGameContextPreparationFailure() {
        val raw = bootstrapEvents() +
            event("GAME_CONTEXT_PREPARATION_FAILED", 10_300L, "ClassNotFoundException")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_CONTEXT_PREPARATION_FAILED,
            analyze(raw, null, false).state
        )
    }

    @Test
    fun reportsGameActivityHookInstallationFailure() {
        val raw = bootstrapEvents() +
            event("GAME_ACTIVITY_HOOK_INSTALLING", 10_300L) +
            event("GAME_ACTIVITY_HOOK_INSTALL_FAILED", 10_400L, "NoSuchFieldException")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_HOOK_INSTALL_FAILED,
            analyze(raw, null, false).state
        )
    }

    @Test
    fun reportsNativeInitializationGapAfterInstrumentationInstall() {
        val raw = bootstrapEvents() +
            event("GAME_INSTRUMENTATION_INSTALLED", 10_300L)
        assertEquals(
            FusionCoreRuntimeEvidenceState.FUSION_NATIVE_INITIALIZATION_INCOMPLETE,
            analyze(raw, null, false).state
        )
    }

    @Test
    fun distinguishesNativeLibraryRoutingFailureFromGenericInitializationGap() {
        val failed = bootstrapEvents() +
            event("GAME_INSTRUMENTATION_INSTALLED", 10_300L) +
            event("FUSION_NATIVE_ROUTING_INSTALLING", 10_350L, "com.innersloth.spacemafia") +
            event("FUSION_NATIVE_LIBRARY_LINK_FAILED", 10_375L, "il2cpp:ErrnoException") +
            event("FUSION_NATIVE_ROUTING_FAILED", 10_400L, "IllegalStateException:Cannot configure libraries")
        val report = analyze(failed, null, false)
        assertEquals(FusionCoreRuntimeEvidenceState.FUSION_NATIVE_ROUTING_FAILED, report.state)
        assertTrue(report.message.contains("il2cpp:ErrnoException"))

        val readyButGameAppMissing = bootstrapEvents() +
            event("GAME_INSTRUMENTATION_INSTALLED", 10_300L) +
            event("FUSION_NATIVE_ROUTING_READY", 10_350L, "/data/user/0/jp.androidmodmanager.phase36/code_cache") +
            event("GAME_APPLICATION_INITIALIZATION_FAILED", 10_400L, "ClassNotFoundException")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_APPLICATION_INITIALIZATION_FAILED,
            analyze(readyButGameAppMissing, null, false).state
        )
    }

    @Test
    fun reportsMissingNativeRoutingCompletionWhenApplicationNeverInitializes() {
        val raw = bootstrapEvents() +
            event("GAME_INSTRUMENTATION_INSTALLED", 10_300L)
        assertEquals(
            FusionCoreRuntimeEvidenceState.FUSION_NATIVE_INITIALIZATION_INCOMPLETE,
            analyze(raw, null, false).state
        )
    }

    @Test
    fun reportsGameApplicationInitializationFailure() {
        val raw = bootstrapEvents() +
            event("GAME_INSTRUMENTATION_INSTALLED", 10_300L) +
            event("GAME_APPLICATION_INITIALIZING", 10_350L) +
            event("GAME_APPLICATION_INITIALIZATION_FAILED", 10_400L, "InvocationTargetException")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_APPLICATION_INITIALIZATION_FAILED,
            analyze(raw, null, false).state
        )
    }

    @Test
    fun reportsGameActivityInstantiationFailure() {
        val raw = bootstrapEvents() +
            event("GAME_ACTIVITY_INSTANTIATION_FAILED", 10_300L, "UnityPlayerActivity:ClassNotFoundException")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_LIFECYCLE_FAILED,
            analyze(raw, null, false).state
        )
    }

    @Test
    fun reportsGameActivityCreateAndResumeFailures() {
        val createFailure = bootstrapEvents() +
            event("GAME_ACTIVITY_CREATE_FAILED", 10_300L, "UnityPlayerActivity:RuntimeException")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_LIFECYCLE_FAILED,
            analyze(createFailure, null, false).state
        )

        val resumeFailure = bootstrapEvents() +
            event("GAME_ACTIVITY_RESUME_FAILED", 10_300L, "UnityPlayerActivity:IllegalStateException")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_LIFECYCLE_FAILED,
            analyze(resumeFailure, null, false).state
        )
    }

    @Test
    fun reportsGameActivityThatNeverResumed() {
        val raw = bootstrapEvents() + event("GAME_ACTIVITY_CREATED", 10_300L, "UnityPlayerActivity")
        assertEquals(
            FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_NOT_RESUMED,
            analyze(raw, 20_000L, true).state
        )
    }

    @Test
    fun confirmsGameActivityResumedButKeepsLoaderUnconfirmedWithoutChainloader() {
        val raw = bootstrapEvents() +
            event("GAME_ACTIVITY_PREPARED", 10_250L, "com.innersloth.spacemafia.UnityPlayerActivity") +
            event("GAME_ACTIVITY_CREATED", 10_300L, "com.innersloth.spacemafia.UnityPlayerActivity") +
            event("GAME_ACTIVITY_RESUMED", 10_400L, "com.innersloth.spacemafia.UnityPlayerActivity")
        val report = analyze(raw, 20_000L, false)
        assertEquals(FusionCoreRuntimeEvidenceState.GAME_ACTIVITY_RESUMED, report.state)
        assertEquals("com.innersloth.spacemafia.UnityPlayerActivity", report.gameActivityClass)
    }

    @Test
    fun rejectsOldBepInExLogAfterGameActivityResumed() {
        val report = analyze(fullGameEvents(), 8_000L, true)
        assertEquals(FusionCoreRuntimeEvidenceState.LOG_NOT_UPDATED_AFTER_LAUNCH, report.state)
    }

    @Test
    fun distinguishesUnknownLogTimestamp() {
        val report = analyze(fullGameEvents(), null, true)
        assertEquals(FusionCoreRuntimeEvidenceState.LOG_TIMESTAMP_UNKNOWN, report.state)
    }

    @Test
    fun confirmsChainloaderOnlyAfterGameActivityAndFreshLog() {
        val report = analyze(fullGameEvents(), 20_000L, true)
        assertEquals(FusionCoreRuntimeEvidenceState.CHAINLOADER_COMPLETED, report.state)
        assertTrue(report.message.contains("別途テスト"))
    }

    @Test
    fun ignoresPreviousSessionEventsWhenCurrentSessionRequestIsLatest() {
        val old = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
        val raw = event("LAUNCH_REQUESTED", 1_000L, session = old) +
            event("BOOTSTRAP_ACTIVITY_CREATED", 1_100L, session = old) +
            fullGameEvents()
        assertEquals(
            FusionCoreRuntimeEvidenceState.CHAINLOADER_COMPLETED,
            analyze(raw, 20_000L, true).state
        )
    }

    private fun bootstrapEvents() =
        event("LAUNCH_REQUESTED", 10_000L) +
            event("BOOTSTRAP_START_ACCEPTED", 10_100L) +
            event("BOOTSTRAP_ACTIVITY_CREATED", 10_200L) +
            event("BOOTSTRAP_ACTIVITY_RESUMED", 10_210L)

    private fun fullGameEvents() = bootstrapEvents() +
        event("GAME_INSTRUMENTATION_INSTALLED", 10_220L) +
        event("GAME_APPLICATION_INITIALIZED", 10_230L, "com.innersloth.spacemafia.GameApplication") +
        event("GAME_ACTIVITY_PREPARED", 10_250L, "com.innersloth.spacemafia.UnityPlayerActivity") +
        event("GAME_ACTIVITY_CREATED", 10_300L, "com.innersloth.spacemafia.UnityPlayerActivity") +
        event("GAME_ACTIVITY_RESUMED", 10_400L, "com.innersloth.spacemafia.UnityPlayerActivity")

    private fun event(type: String, time: Long, detail: String = "", session: String = this.session) =
        "$time\t1234\t$session\t$type\t$detail\n"

    private fun analyze(events: String, logModified: Long?, chainloaderComplete: Boolean) =
        FusionCoreRuntimeLaunchEvidenceAnalyzer.analyze(events, logModified, chainloaderComplete)
}
