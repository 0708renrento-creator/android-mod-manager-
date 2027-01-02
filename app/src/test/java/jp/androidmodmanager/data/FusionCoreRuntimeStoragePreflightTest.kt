package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreRuntimeStoragePreflightTest {
    @Test
    fun blocksWhenSharedStorageIsNotMounted() {
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(externalMounted = false)
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.EXTERNAL_STORAGE_NOT_MOUNTED,
            report.status
        )
    }

    @Test
    fun blocksWhenFusionCoreFolderCannotBeWritten() {
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(externalWritable = false)
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.EXTERNAL_STORAGE_NOT_WRITABLE,
            report.status
        )
    }

    @Test
    fun blocksWhenPrivateRuntimeFolderCannotBeWritten() {
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(appStorageWritable = false)
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.APP_STORAGE_NOT_WRITABLE,
            report.status
        )
    }

    @Test
    fun blocksWhenGameAssetSizeCannotBeCalculated() {
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(assetBytesToCopy = null)
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.ASSET_SIZE_UNKNOWN,
            report.status
        )
    }

    @Test
    fun requiresAssetCopySizePlusExternalHeadroom() {
        val assetBytes = 300L * FusionCoreRuntimeStorageAnalyzer.MIB
        val required = assetBytes +
            FusionCoreRuntimeStorageAnalyzer.MIN_EXTERNAL_HEADROOM_BYTES
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(
                assetBytesToCopy = assetBytes,
                externalAvailableBytes = required - 1L
            )
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.EXTERNAL_SPACE_INSUFFICIENT,
            report.status
        )
        assertEquals(required, report.requiredExternalBytes)
    }

    @Test
    fun requiresLargerPrivateReserveBeforeFirstRuntimeExtraction() {
        val required = FusionCoreRuntimeStorageAnalyzer.MIN_APP_HEADROOM_BYTES
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(appAvailableBytes = required - 1L)
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.APP_SPACE_INSUFFICIENT,
            report.status
        )
        assertEquals(required, report.requiredAppBytes)
    }

    @Test
    fun allowsReadyStateAtExactStorageThresholds() {
        val externalRequired =
            FusionCoreRuntimeStorageAnalyzer.MIN_EXTERNAL_HEADROOM_BYTES
        val appRequired =
            FusionCoreRuntimeStorageAnalyzer.MIN_APP_HEADROOM_BYTES
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(
                assetBytesToCopy = 0L,
                externalAvailableBytes = externalRequired,
                appAvailableBytes = appRequired
            )
        )
        assertEquals(FusionCoreRuntimeStorageStatus.READY, report.status)
        assertTrue(report.isReady)
        assertEquals(externalRequired, report.requiredExternalBytes)
        assertEquals(appRequired, report.requiredAppBytes)
    }

    @Test
    fun keepsFullPrivateReserveEvenWhenRuntimeFilesMayAlreadyExist() {
        val required = FusionCoreRuntimeStorageAnalyzer.MIN_APP_HEADROOM_BYTES
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(appAvailableBytes = required)
        )
        assertEquals(FusionCoreRuntimeStorageStatus.READY, report.status)
        assertEquals(required, report.requiredAppBytes)
    }

    @Test
    fun includesBepInExExpansionSizeInExternalStorageRequirement() {
        val gameAssets = 100L * FusionCoreRuntimeStorageAnalyzer.MIB
        val bepinex = 12L * FusionCoreRuntimeStorageAnalyzer.MIB
        val required = gameAssets + bepinex +
            FusionCoreRuntimeStorageAnalyzer.MIN_EXTERNAL_HEADROOM_BYTES
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(
                assetBytesToCopy = gameAssets,
                externalRuntimeBytes = bepinex,
                externalAvailableBytes = required - 1L
            )
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.EXTERNAL_SPACE_INSUFFICIENT,
            report.status
        )
        assertEquals(required, report.requiredExternalBytes)
    }

    @Test
    fun includesDotNetExpansionSizeInPrivateStorageRequirement() {
        val dotnet = 70L * FusionCoreRuntimeStorageAnalyzer.MIB
        val required = dotnet + FusionCoreRuntimeStorageAnalyzer.MIN_APP_HEADROOM_BYTES
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(
                appRuntimeBytes = dotnet,
                appAvailableBytes = required - 1L
            )
        )
        assertEquals(FusionCoreRuntimeStorageStatus.APP_SPACE_INSUFFICIENT, report.status)
        assertEquals(required, report.requiredAppBytes)
    }

    @Test
    fun blocksWhenEmbeddedRuntimeArchiveSizesAreUnknown() {
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(externalRuntimeBytes = null)
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.RUNTIME_ARCHIVE_SIZE_UNKNOWN,
            report.status
        )
    }

    @Test
    fun saturatesExternalRequirementInsteadOfOverflowing() {
        val report = FusionCoreRuntimeStorageAnalyzer.analyze(
            evidence(
                assetBytesToCopy = Long.MAX_VALUE,
                externalAvailableBytes = Long.MAX_VALUE - 1L
            )
        )
        assertEquals(
            FusionCoreRuntimeStorageStatus.EXTERNAL_SPACE_INSUFFICIENT,
            report.status
        )
        assertEquals(Long.MAX_VALUE, report.requiredExternalBytes)
    }

    private fun evidence(
        externalMounted: Boolean = true,
        externalWritable: Boolean = true,
        appStorageWritable: Boolean = true,
        assetBytesToCopy: Long? = 0L,
        externalAvailableBytes: Long = Long.MAX_VALUE,
        appAvailableBytes: Long = Long.MAX_VALUE,
        externalRuntimeBytes: Long? = 0L,
        appRuntimeBytes: Long? = 0L
    ) = FusionCoreRuntimeStorageEvidence(
        externalMounted = externalMounted,
        externalWritable = externalWritable,
        appStorageWritable = appStorageWritable,
        assetBytesToCopy = assetBytesToCopy,
        externalAvailableBytes = externalAvailableBytes,
        appAvailableBytes = appAvailableBytes,
        externalRuntimeBytes = externalRuntimeBytes,
        appRuntimeBytes = appRuntimeBytes
    )
}
