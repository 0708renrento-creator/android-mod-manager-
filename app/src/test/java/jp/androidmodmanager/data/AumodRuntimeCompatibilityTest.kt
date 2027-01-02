package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AumodRuntimeCompatibilityTest {
    @Test
    fun acceptsArm64OnlyWhenBothDeviceAndManifestSupportIt() {
        assertTrue(
            AumodRuntimeCompatibility.supportsDeviceAbis(
                deviceAbis = listOf("arm64-v8a", "armeabi-v7a"),
                manifestAbis = listOf("arm64-v8a")
            )
        )
    }

    @Test
    fun rejectsDeviceWithoutArm64EvenWhenManifestDeclaresIt() {
        assertFalse(
            AumodRuntimeCompatibility.supportsDeviceAbis(
                deviceAbis = listOf("armeabi-v7a", "x86"),
                manifestAbis = listOf("arm64-v8a")
            )
        )
    }

    @Test
    fun rejectsManifestWithoutArm64EvenOnArm64Device() {
        assertFalse(
            AumodRuntimeCompatibility.supportsDeviceAbis(
                deviceAbis = listOf("arm64-v8a"),
                manifestAbis = listOf("x86_64")
            )
        )
    }

    @Test
    fun packageRootUsesFullArchiveHashNotDisplayNameOrEightCharacterPrefix() {
        val firstHash = "12345678" + "a".repeat(56)
        val secondHash = "12345678" + "b".repeat(56)

        val first = FusionCorePackageIdentity.rootPath(firstHash)
        val second = FusionCorePackageIdentity.rootPath(secondHash)

        assertEquals("mod-$firstHash", first)
        assertEquals("mod-$secondHash", second)
        assertFalse(first == second)
    }

    @Test
    fun packageRootRejectsIncompleteArchiveHash() {
        assertTrue(runCatching { FusionCorePackageIdentity.rootPath("12345678") }.isFailure)
    }

    @Test
    fun legacyRootReproducesFormerSanitizedDisplayNameAndHashPrefix() {
        val hash = "12345678" + "a".repeat(56)
        assertEquals("Sample_MOD-" + hash.take(8),
            FusionCorePackageIdentity.legacyRootPath("Sample MOD!.zip", hash))
        assertEquals("AndroidMod-" + hash.take(8),
            FusionCorePackageIdentity.legacyRootPath("!!!.aumod", hash))
    }

    @Test
    fun legacyRootRejectsIncompleteArchiveHash() {
        assertTrue(runCatching {
            FusionCorePackageIdentity.legacyRootPath("Sample.zip", "12345678")
        }.isFailure)
    }
}
