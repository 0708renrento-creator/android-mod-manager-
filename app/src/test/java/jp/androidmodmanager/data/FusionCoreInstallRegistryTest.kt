package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreInstallRegistryTest {
    @Test
    fun roundTripsAndMergesOnlyManagerOwnedFiles() {
        val first = FusionCoreManagedFile(
            relativePath = "Sample-12345678/Plugin.dll",
            sha256 = "a".repeat(64),
            sizeBytes = 100L
        )
        val second = FusionCoreManagedFile(
            relativePath = "Sample-12345678/Assets/roles.bundle",
            sha256 = "b".repeat(64),
            sizeBytes = 250L
        )
        val initial = FusionCoreInstallRegistry.merge(
            emptyList(), "Sample-12345678", "Sample.zip", listOf(first), 1000L
        )
        val merged = FusionCoreInstallRegistry.merge(
            initial, "Sample-12345678", "Sample.zip", listOf(second), 2000L
        )

        assertEquals(1, merged.size)
        assertEquals(2, merged.single().files.size)
        assertEquals(1000L, merged.single().installedAt)
        assertEquals(merged, FusionCoreInstallRegistry.decode(FusionCoreInstallRegistry.encode(merged)))
    }

    @Test
    fun rejectsTraversalAndAbsolutePaths() {
        assertFalse(FusionCoreInstallRegistry.isSafeRelativePath("../Plugin.dll"))
        assertFalse(FusionCoreInstallRegistry.isSafeRelativePath("Sample/../../Plugin.dll"))
        assertFalse(FusionCoreInstallRegistry.isSafeRelativePath("/storage/Plugin.dll"))
        assertFalse(FusionCoreInstallRegistry.isSafeRelativePath("C:/Plugin.dll"))
        assertFalse(FusionCoreInstallRegistry.isSafeRelativePath("Sample\\Plugin.dll"))
        assertTrue(FusionCoreInstallRegistry.isSafeRelativePath("Sample/Assets/Plugin.dll"))
    }

    @Test
    fun refusesRecordsThatEscapeTheirManagedRoot() {
        val invalid = FusionCoreManagedInstall(
            rootPath = "OwnedMod",
            displayName = "OwnedMod.zip",
            installedAt = 1L,
            files = listOf(
                FusionCoreManagedFile("OtherMod/Plugin.dll", "c".repeat(64), 10L)
            )
        )
        val encoded = runCatching { FusionCoreInstallRegistry.encode(listOf(invalid)) }
        assertTrue(encoded.isFailure)
    }

    @Test
    fun malformedRegistryFailsClosed() {
        assertTrue(FusionCoreInstallRegistry.decode("{not-json").isEmpty())
        assertTrue(FusionCoreInstallRegistry.decode(null).isEmpty())
    }

    @Test
    fun validEmptyRegistryIsDistinguishedFromCorruptData() {
        assertEquals(emptyList<FusionCoreManagedInstall>(), FusionCoreInstallRegistry.decodeOrNull(null))
        assertEquals(emptyList<FusionCoreManagedInstall>(), FusionCoreInstallRegistry.decodeOrNull(FusionCoreInstallRegistry.encode(emptyList())))
        assertEquals(null, FusionCoreInstallRegistry.decodeOrNull("{not-json"))
    }

    @Test
    fun refusesConflictingHashesForSamePath() {
        val first = FusionCoreManagedFile("OwnedMod/Plugin.dll", "d".repeat(64), 10L)
        val initial = FusionCoreInstallRegistry.merge(
            emptyList(), "OwnedMod", "OwnedMod.zip", listOf(first), 1L
        )
        val changed = first.copy(sha256 = "e".repeat(64))
        assertTrue(
            runCatching {
                FusionCoreInstallRegistry.merge(initial, "OwnedMod", "OwnedMod.zip", listOf(changed), 2L)
            }.isFailure
        )
    }
}
