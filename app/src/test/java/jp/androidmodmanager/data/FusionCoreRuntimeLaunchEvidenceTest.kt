package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreRuntimeLaunchEvidenceTest {
    @Test
    fun doesNotInferEmbeddedLaunchFromOldLogsWithoutManagerRequest() {
        val report = analyze(
            requested = null,
            accepted = null,
            failure = null,
            logModified = 50_000L,
            chainloaderComplete = true
        )
        assertEquals(FusionCoreRuntimeEvidenceState.NO_REQUEST, report.state)
    }

    @Test
    fun reportsPreflightOrActivityLaunchFailure() {
        val report = analyze(
            requested = 10_000L,
            accepted = null,
            failure = "DEVICE_ABI_UNSUPPORTED",
            logModified = null,
            chainloaderComplete = false
        )
        assertEquals(FusionCoreRuntimeEvidenceState.LAUNCH_FAILED, report.state)
        assertTrue(report.message.contains("DEVICE_ABI_UNSUPPORTED"))
    }

    @Test
    fun requiresBootstrapActivityStartToBeRecorded() {
        val report = analyze(
            requested = 10_000L,
            accepted = null,
            failure = null,
            logModified = 20_000L,
            chainloaderComplete = true
        )
        assertEquals(FusionCoreRuntimeEvidenceState.ACTIVITY_START_NOT_CONFIRMED, report.state)
    }

    @Test
    fun doesNotGuessWhenSafProviderHasNoModificationTimestamp() {
        val report = analyze(
            requested = 10_000L,
            accepted = 11_000L,
            failure = null,
            logModified = 0L,
            chainloaderComplete = true
        )
        assertEquals(FusionCoreRuntimeEvidenceState.LOG_TIMESTAMP_UNKNOWN, report.state)
    }

    @Test
    fun marksOldLogAsNotRelatedToLatestLaunchRequest() {
        val report = analyze(
            requested = 20_000L,
            accepted = 21_000L,
            failure = null,
            logModified = 10_000L,
            chainloaderComplete = true
        )
        assertEquals(FusionCoreRuntimeEvidenceState.LOG_NOT_UPDATED_AFTER_LAUNCH, report.state)
    }

    @Test
    fun distinguishesUpdatedLogFromCompletedChainloader() {
        val report = analyze(
            requested = 20_000L,
            accepted = 21_000L,
            failure = null,
            logModified = 22_000L,
            chainloaderComplete = false
        )
        assertEquals(FusionCoreRuntimeEvidenceState.CHAINLOADER_NOT_COMPLETED, report.state)
    }

    @Test
    fun confirmsLoaderCompletionOnlyWhenLogUpdatedAfterLaunchRequest() {
        val report = analyze(
            requested = 20_000L,
            accepted = 21_000L,
            failure = null,
            logModified = 22_000L,
            chainloaderComplete = true
        )
        assertEquals(FusionCoreRuntimeEvidenceState.CHAINLOADER_COMPLETED, report.state)
        assertTrue(report.message.contains("保証するものではありません"))
    }

    private fun analyze(
        requested: Long?,
        accepted: Long?,
        failure: String?,
        logModified: Long?,
        chainloaderComplete: Boolean
    ) = FusionCoreRuntimeLaunchEvidenceAnalyzer.analyze(
        requestedAtMs = requested,
        activityAcceptedAtMs = accepted,
        failureCode = failure,
        logLastModifiedMs = logModified,
        chainloaderComplete = chainloaderComplete
    )
}
