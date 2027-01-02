package jp.androidmodmanager.data

import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCorePackageArchiveTest {
    @Test
    fun preparesManagedDllAndKeepsRelativeResources() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(
                root,
                listOf(
                    "SampleMod/Example.dll" to managedPe(),
                    "SampleMod/Assets/roles.bundle" to "asset-data".toByteArray(),
                    "SampleMod/config.json" to "{}".toByteArray()
                )
            )
            val workspace = File(root, "prepared")
            val result = FusionCorePackageArchive.prepare(zip, workspace)

            assertEquals(1, result.managedDllCount)
            assertTrue(result.files.any { it.relativePath == "SampleMod/Example.dll" && it.isManagedAssembly })
            assertTrue(result.files.any { it.relativePath == "SampleMod/Assets/roles.bundle" })
            assertTrue(result.files.any { it.relativePath == "SampleMod/config.json" })
            assertTrue(File(workspace, "SampleMod/Assets/roles.bundle").isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsNativeWindowsDll() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(root, listOf("NativePlugin.dll" to managedPe(isManaged = false)))
            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsLocalEntriesWithoutZipCentralDirectory() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(root, listOf("SampleMod/Plugin.dll" to managedPe()))
            val completeBytes = zip.readBytes()
            val centralDirectoryOffset = (0..completeBytes.size - 4).firstOrNull { offset ->
                (completeBytes[offset].toInt() and 0xff) == 0x50 &&
                    (completeBytes[offset + 1].toInt() and 0xff) == 0x4b &&
                    (completeBytes[offset + 2].toInt() and 0xff) == 0x01 &&
                    (completeBytes[offset + 3].toInt() and 0xff) == 0x02
            } ?: error("Test ZIP did not contain a central directory")
            zip.writeBytes(completeBytes.copyOf(centralDirectoryOffset))

            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsZipTraversal() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(root, listOf("../outside.dll" to managedPe()))
            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsCaseInsensitiveDuplicatePaths() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(
                root,
                listOf(
                    "SampleMod/Plugin.dll" to managedPe(),
                    "samplemod/plugin.DLL" to managedPe()
                )
            )
            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsNativeLibrariesUntilAndroidAbiDeploymentIsSupported() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(
                root,
                listOf(
                    "SampleMod/Plugin.dll" to managedPe(),
                    "SampleMod/lib/arm64-v8a/libhelper.so" to byteArrayOf(1, 2, 3)
                )
            )
            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsDirectoryEntriesThatContainFileData() {
        val root = temporaryDirectory()
        try {
            val zip = File(root, "directory-data.zip")
            ZipOutputStream(FileOutputStream(zip)).use { output ->
                output.putNextEntry(ZipEntry("SampleMod/"))
                output.write(ByteArray(4096) { 1 })
                output.closeEntry()
                output.putNextEntry(ZipEntry("SampleMod/Plugin.dll"))
                output.write(managedPe())
                output.closeEntry()
            }
            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsPackagesWithoutManagedDlls() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(root, listOf("SampleMod/README.txt" to "not a plugin".toByteArray()))
            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsPcBootstrapPackages() {
        val root = temporaryDirectory()
        try {
            val zip = createZip(
                root,
                listOf(
                    "BepInEx/plugins/Plugin.dll" to managedPe(),
                    "winhttp.dll" to byteArrayOf(1, 2, 3)
                )
            )
            val workspace = File(root, "prepared")
            val error = runCatching { FusionCorePackageArchive.prepare(zip, workspace) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertFalse(workspace.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createZip(root: File, entries: List<Pair<String, ByteArray>>): File {
        val output = File(root, "package.zip")
        ZipOutputStream(FileOutputStream(output)).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output
    }

    private fun managedPe(isManaged: Boolean = true): ByteArray {
        val bytes = ByteArray(0x200 + 0x100)
        fun put16(offset: Int, value: Int) {
            bytes[offset] = (value and 0xff).toByte()
            bytes[offset + 1] = ((value ushr 8) and 0xff).toByte()
        }
        fun put32(offset: Int, value: Int) {
            for (index in 0 until 4) {
                bytes[offset + index] = ((value ushr (index * 8)) and 0xff).toByte()
            }
        }

        val peOffset = 0x80
        val optionalHeader = peOffset + 24
        put16(0, 0x5A4D)
        put32(0x3c, peOffset)
        put32(peOffset, 0x00004550)
        put16(peOffset + 4, 0x014c)
        put16(peOffset + 6, 1)
        put16(peOffset + 20, 224)
        put16(optionalHeader, 0x10b)
        put32(optionalHeader + 92, 16)
        if (isManaged) {
            val clrDirectory = optionalHeader + 96 + (14 * 8)
            put32(clrDirectory, 0x2000)
            put32(clrDirectory + 4, 72)
            val section = optionalHeader + 224
            put32(section + 8, 0x100)
            put32(section + 12, 0x2000)
            put32(section + 16, 0x100)
            put32(section + 20, 0x200)
            put32(0x200, 72)
            put32(0x208, 0x2048)
            put32(0x20c, 16)
            put32(0x248, 0x424a5342)
        }
        return bytes
    }
    private fun temporaryDirectory(): File =
        File(System.getProperty("java.io.tmpdir"), "fusion-package-test-" + UUID.randomUUID())
            .apply { check(mkdirs() || isDirectory) }
}
