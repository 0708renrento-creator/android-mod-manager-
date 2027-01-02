package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.json.JSONObject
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

    @Test
    fun versionTwoSnapshotRoundTripsAndMerges() {
        val snapshot = FusionCoreModSnapshot(
            modId = "sample.mod",
            modName = "Sample",
            version = "1.2.0",
            gameVersion = "2026.1",
            loader = "BepInEx",
            dependenciesJson = """[{"name":"CoreLib","version":">=1.0.0"}]""",
            conflicts = listOf("OtherMod"),
            dllNames = listOf("Plugin.dll")
        )
        val firstFile = FusionCoreManagedFile("Owned/Plugin.dll", "a".repeat(64), 100L)
        val first = FusionCoreInstallRegistry.merge(
            emptyList(), "Owned", "Sample.zip", listOf(firstFile), 10L, snapshot
        )
        val encoded = FusionCoreInstallRegistry.encode(first)
        val decoded = FusionCoreInstallRegistry.decodeOrNull(encoded)
        assertEquals(snapshot, decoded?.single()?.modSnapshot)
        assertEquals(first, decoded)
    }

    @Test
    fun rejectsFractionalRegistryFormatVersion() {
        val raw = JSONObject(FusionCoreInstallRegistry.encode(emptyList()))
            .put("version", 2.9)
            .toString()
        assertNull(FusionCoreInstallRegistry.decodeOrNull(raw))
    }

    @Test
    fun rejectsWrongTypeSnapshotArraysInsteadOfDroppingThem() {
        val snapshot = FusionCoreModSnapshot(
            modId = "sample.mod",
            modName = "Sample",
            version = "1.0.0",
            gameVersion = "2026.1",
            loader = "BepInEx",
            dependenciesJson = "[]",
            conflicts = listOf("OtherMod"),
            dllNames = listOf("Plugin.dll")
        )
        val file = FusionCoreManagedFile("Owned/Plugin.dll", "a".repeat(64), 100L)
        val encoded = FusionCoreInstallRegistry.encode(
            FusionCoreInstallRegistry.merge(emptyList(), "Owned", "Sample.zip", listOf(file), 1L, snapshot)
        )
        val root = JSONObject(encoded)
        root.getJSONArray("installs")
            .getJSONObject(0)
            .getJSONObject("mod")
            .put("conflicts", "not-an-array")

        assertNull(FusionCoreInstallRegistry.decodeOrNull(root.toString()))
    }

    @Test
    fun rejectsNullSnapshotArraysInsteadOfDroppingEvidence() {
        val snapshot = FusionCoreModSnapshot(
            modId = "sample.mod",
            modName = "Sample",
            version = "1.0.0",
            gameVersion = "2026.1",
            loader = "BepInEx",
            dependenciesJson = "[]",
            conflicts = listOf("OtherMod"),
            dllNames = listOf("Plugin.dll")
        )
        val file = FusionCoreManagedFile("Owned/Plugin.dll", "a".repeat(64), 100L)
        val encoded = FusionCoreInstallRegistry.encode(
            FusionCoreInstallRegistry.merge(emptyList(), "Owned", "Sample.zip", listOf(file), 1L, snapshot)
        )
        listOf("conflicts", "dllNames").forEach { key ->
            val root = JSONObject(encoded)
            root.getJSONArray("installs")
                .getJSONObject(0)
                .getJSONObject("mod")
                .put(key, JSONObject.NULL)
            assertNull("Explicit null for " + key + " must be rejected",
                FusionCoreInstallRegistry.decodeOrNull(root.toString()))
        }
    }

    @Test
    fun readsLegacyVersionOneRecordsAndKeepsOwnershipInformation() {
        val legacyHash = "a".repeat(64)
        val legacy = """{"version":1,"installs":[{"rootPath":"OldMod","displayName":"OldMod.zip","installedAt":7,"files":[{"path":"OldMod/Plugin.dll","sha256":"$legacyHash","sizeBytes":10}]}]}"""
        val decoded = FusionCoreInstallRegistry.decodeOrNull(legacy)
        assertEquals(1, decoded?.size)
        assertEquals("OldMod/Plugin.dll", decoded?.single()?.files?.single()?.relativePath)
        assertEquals(null, decoded?.single()?.modSnapshot)
        val upgraded = FusionCoreInstallRegistry.encode(decoded!!)
        assertTrue(upgraded.contains("\"version\":2"))
        assertEquals(decoded, FusionCoreInstallRegistry.decodeOrNull(upgraded))
    }

}
