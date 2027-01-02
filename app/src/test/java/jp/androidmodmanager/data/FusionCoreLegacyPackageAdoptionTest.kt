package jp.androidmodmanager.data

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreLegacyPackageAdoptionTest {
    private val root = "Sample-12345678"
    private val firstHash = "a".repeat(64)
    private val secondHash = "b".repeat(64)

    @Test
    fun acceptsOnlyExactRecordedPayloadPathsHashesAndSizes() {
        val expected = listOf(
            staged("Plugin.dll", firstHash, 100L),
            staged("Assets/roles.bundle", secondHash, 250L)
        )
        val record = record(
            FusionCoreManagedFile("$root/Plugin.dll", firstHash, 100L),
            FusionCoreManagedFile("$root/Assets/roles.bundle", secondHash, 250L)
        )
        assertTrue(FusionCoreLegacyPackageAdoption.recordMatches(root, record, expected))
    }

    @Test
    fun rejectsDifferentHashesOrSizes() {
        val expected = listOf(staged("Plugin.dll", firstHash, 100L))
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(
            root,
            record(FusionCoreManagedFile("$root/Plugin.dll", secondHash, 100L)),
            expected
        ))
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(
            root,
            record(FusionCoreManagedFile("$root/Plugin.dll", firstHash, 99L)),
            expected
        ))
    }

    @Test
    fun rejectsMissingOrAdditionalOwnedFiles() {
        val expected = listOf(
            staged("Plugin.dll", firstHash, 100L),
            staged("Extra.dll", secondHash, 80L)
        )
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(
            root,
            record(FusionCoreManagedFile("$root/Plugin.dll", firstHash, 100L)),
            expected
        ))
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(
            root,
            record(
                FusionCoreManagedFile("$root/Plugin.dll", firstHash, 100L),
                FusionCoreManagedFile("$root/Extra.dll", secondHash, 80L),
                FusionCoreManagedFile("$root/Old.dll", "c".repeat(64), 90L)
            ),
            expected
        ))
    }

    @Test
    fun rejectsForeignRootAndUnsafeRelativePath() {
        val expected = listOf(staged("Plugin.dll", firstHash, 100L))
        val foreignRootRecord = FusionCoreManagedInstall(
            rootPath = "OtherRoot",
            displayName = "Sample.zip",
            installedAt = 1L,
            files = listOf(FusionCoreManagedFile("OtherRoot/Plugin.dll", firstHash, 100L))
        )
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(root, foreignRootRecord, expected))
        val traversalRecord = record(FusionCoreManagedFile("$root/../Plugin.dll", firstHash, 100L))
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(root, traversalRecord, expected))
    }

    @Test
    fun rejectsNullRecordAndDuplicateCaseInsensitiveExpectedPaths() {
        val duplicateExpected = listOf(
            staged("Plugin.dll", firstHash, 100L),
            staged("plugin.DLL", firstHash, 100L)
        )
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(root, null, emptyList()))
        assertFalse(FusionCoreLegacyPackageAdoption.recordMatches(
            root,
            record(
                FusionCoreManagedFile("$root/Plugin.dll", firstHash, 100L),
                FusionCoreManagedFile("$root/plugin.DLL", firstHash, 100L)
            ),
            duplicateExpected
        ))
    }

    private fun record(vararg files: FusionCoreManagedFile) = FusionCoreManagedInstall(
        rootPath = root,
        displayName = "Sample.zip",
        installedAt = 1L,
        files = files.toList()
    )

    private fun staged(path: String, hash: String, size: Long) = PreparedFusionPluginFile(
        relativePath = path,
        localFile = File(path),
        sizeBytes = size,
        sha256 = hash,
        isManagedAssembly = path.endsWith(".dll", ignoreCase = true),
        architecture = "ARM64"
    )
}
