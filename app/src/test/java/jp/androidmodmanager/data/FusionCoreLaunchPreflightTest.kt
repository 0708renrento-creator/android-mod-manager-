package jp.androidmodmanager.data

import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class FusionCoreLaunchPreflightTest {
    @Test fun arm64DeviceAndGameAreLaunchCandidates() {
        val r = FusionCoreLaunchPreflightAnalyzer.analyze(evidence())
        assertEquals(FusionCoreLaunchPreflightLevel.CAUTION, r.level)
        assertTrue(r.canOpenFusionCore)
        assertTrue(r.isGameLaunchCandidate)
        assertTrue(r.blockers.isEmpty())
    }

    @Test fun missingLaunchersAreBlocked() {
        assertEquals(FusionCoreLaunchPreflightLevel.BLOCKED,
            FusionCoreLaunchPreflightAnalyzer.analyze(evidence(fusionCoreInstalled = false)).level)
        assertFalse(FusionCoreLaunchPreflightAnalyzer.analyze(evidence(fusionCoreLauncherAvailable = false)).canOpenFusionCore)
        assertEquals(FusionCoreLaunchPreflightLevel.BLOCKED,
            FusionCoreLaunchPreflightAnalyzer.analyze(evidence(gameInstalled = false)).level)
        assertEquals(FusionCoreLaunchPreflightLevel.BLOCKED,
            FusionCoreLaunchPreflightAnalyzer.analyze(evidence(gameLauncherAvailable = false)).level)
    }

    @Test fun missingArm64OnDeviceOrGameIsBlocked() {
        val device = FusionCoreLaunchPreflightAnalyzer.analyze(evidence(deviceAbis = listOf("armeabi-v7a")))
        val game = FusionCoreLaunchPreflightAnalyzer.analyze(evidence(gameIl2CppAbis = setOf("armeabi-v7a")))
        assertEquals(FusionCoreLaunchPreflightLevel.BLOCKED, device.level)
        assertEquals(FusionCoreLaunchPreflightLevel.BLOCKED, game.level)
        assertFalse(device.isGameLaunchCandidate)
        assertFalse(game.isGameLaunchCandidate)
    }

    @Test fun unreadableApkIsUnknownNotUnsupported() {
        val r = FusionCoreLaunchPreflightAnalyzer.analyze(
            evidence(gameApkScanComplete = false, gameApkScanNote = "split APKを読み取れません"))
        assertEquals(FusionCoreLaunchPreflightLevel.UNKNOWN, r.level)
        assertFalse(r.isGameLaunchCandidate)
        assertTrue(r.blockers.any { it.contains("読み取れません") })
    }

    @Test fun oldButSupportedAndroidApiIsCaution() {
        val r = FusionCoreLaunchPreflightAnalyzer.analyze(evidence(androidApiLevel = 29))
        assertEquals(FusionCoreLaunchPreflightLevel.CAUTION, r.level)
        assertTrue(r.isGameLaunchCandidate)
    }

    @Test fun missingStoragePermissionDoesNotBlockRuntimeCandidate() {
        val r = FusionCoreLaunchPreflightAnalyzer.analyze(evidence(storageRootConfigured = false))
        assertEquals(FusionCoreLaunchPreflightLevel.CAUTION, r.level)
        assertTrue(r.isGameLaunchCandidate)
        assertTrue(r.warnings.any { it.contains("保存先") })
    }


    @Test fun nonExportedBootstrapIsNeverAdvertisedAsDirectLaunch() {
        val r = FusionCoreLaunchPreflightAnalyzer.analyze(evidence(
            selectorActivityExported = true,
            bootstrapActivityExported = false
        ))
        assertTrue(r.canOpenFusionCore)
        assertTrue(r.isGameLaunchCandidate)
        assertEquals(false, r.bootstrapActivityExported)
        assertTrue(r.launchRouteSummary.contains("SelectorActivity"))
        assertTrue(r.launchRouteSummary.contains("exported=false"))
        assertTrue(r.warnings.any { it.contains("直接呼び出さず") })
    }

    @Test fun missingPublicSelectorBlocksExternalLaunch() {
        val r = FusionCoreLaunchPreflightAnalyzer.analyze(evidence(selectorActivityExported = false))
        assertEquals(FusionCoreLaunchPreflightLevel.BLOCKED, r.level)
        assertFalse(r.canOpenFusionCore)
        assertFalse(r.isGameLaunchCandidate)
        assertTrue(r.blockers.any { it.contains("SelectorActivity") })
    }

    @Test fun unknownActivityVisibilityKeepsLaunchUnverified() {
        val r = FusionCoreLaunchPreflightAnalyzer.analyze(evidence(selectorActivityExported = null))
        assertEquals(FusionCoreLaunchPreflightLevel.UNKNOWN, r.level)
        assertFalse(r.canOpenFusionCore)
        assertFalse(r.isGameLaunchCandidate)
    }

    @Test fun readsBaseAndSplitApkAbiEntriesWithoutExtractingFiles() {
        val root = tempDir()
        try {
            val base = apk(root, "base.apk", listOf("assets/bin/Data/Managed/Assembly-CSharp.dll"))
            val split = apk(root, "split.apk", listOf("lib/arm64-v8a/libil2cpp.so", "lib/armeabi-v7a/libil2cpp.so"))
            val r = GameIl2CppAbiInspector.inspectApkPaths(listOf(base.path, split.path))
            assertTrue(r.isComplete)
            assertEquals(setOf("arm64-v8a", "armeabi-v7a"), r.detectedAbis)
            assertEquals(2, r.scannedArchiveCount)
        } finally { root.deleteRecursively() }
    }

    @Test fun missingApkPathMakesScanIncomplete() {
        val root = tempDir()
        try {
            val valid = apk(root, "base.apk", listOf("lib/arm64-v8a/libil2cpp.so"))
            val r = GameIl2CppAbiInspector.inspectApkFiles(listOf(valid, File(root, "missing.apk")))
            assertFalse(r.isComplete)
            assertEquals(setOf("arm64-v8a"), r.detectedAbis)
            assertTrue(r.unreadableArchives.isNotEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun ignoresDirectoriesAndUnknownAbis() {
        val root = tempDir()
        try {
            val file = apk(root, "test.apk", listOf("lib/arm64-v8a/", "lib/mips/libil2cpp.so"))
            val r = GameIl2CppAbiInspector.inspectApkFiles(listOf(file))
            assertTrue(r.isComplete)
            assertTrue(r.detectedAbis.isEmpty())
        } finally { root.deleteRecursively() }
    }

    private fun evidence(
        fusionCoreInstalled: Boolean = true,
        fusionCoreLauncherAvailable: Boolean = true,
        gameInstalled: Boolean = true,
        gameLauncherAvailable: Boolean = true,
        androidApiLevel: Int = 35,
        deviceAbis: List<String> = listOf("arm64-v8a", "armeabi-v7a"),
        gameIl2CppAbis: Set<String> = setOf("arm64-v8a"),
        gameApkScanComplete: Boolean = true,
        gameApkScanNote: String? = null,
        storageRootConfigured: Boolean = true,
        selectorActivityExported: Boolean? = true,
        bootstrapActivityExported: Boolean? = false
    ) = FusionCoreLaunchPreflightEvidence(
        fusionCoreInstalled, fusionCoreLauncherAvailable, gameInstalled, gameLauncherAvailable,
        androidApiLevel, deviceAbis, gameIl2CppAbis, gameApkScanComplete, gameApkScanNote,
        storageRootConfigured, selectorActivityExported, bootstrapActivityExported)

    private fun apk(root: File, name: String, entries: List<String>): File {
        val f = File(root, name)
        ZipOutputStream(FileOutputStream(f)).use { z ->
            entries.forEach { path ->
                z.putNextEntry(ZipEntry(path))
                if (!path.endsWith("/")) z.write(byteArrayOf(0))
                z.closeEntry()
            }
        }
        return f
    }

    private fun tempDir() = File(System.getProperty("java.io.tmpdir"), "fusion-preflight-" + UUID.randomUUID())
        .apply { check(mkdirs() || isDirectory) }
}
