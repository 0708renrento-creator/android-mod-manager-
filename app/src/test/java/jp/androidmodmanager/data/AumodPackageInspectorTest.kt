package jp.androidmodmanager.data

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AumodPackageInspectorTest {
    @Test
    fun validatesAndroidPackageAndEveryPayloadHash() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root)
            val beforeHash = sha256(packageFile)
            val report = AumodPackageInspector.inspect(packageFile)

            assertEquals("com.example.samplemod", report.manifest.modId)
            assertEquals("Sample Mobile Mod", report.manifest.name)
            assertEquals("1.2.3", report.manifest.version)
            assertEquals(AumodPackageInspector.RUNTIME_ID, report.manifest.runtime)
            assertEquals(listOf(AumodPackageInspector.SUPPORTED_ABI), report.manifest.abis)
            assertEquals("payload/SampleMod.dll", report.manifest.entryAssembly)
            assertEquals(2, report.verifiedFileCount)
            assertEquals(beforeHash, report.archiveSha256)
            assertTrue(report.entryAssemblySize > 0L)
            assertEquals(1, report.manifest.dependencies.size)
            assertEquals("com.example.shared", report.manifest.dependencies.single().id)
            assertFalse(report.manifest.dependencies.single().optional)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsNonAndroidPackage() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.getJSONObject("target").put("platform", "windows")
            }
            assertRejected(packageFile, "Android")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsDifferentGamePackage() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.getJSONObject("target").put("gamePackage", "com.example.other")
            }
            assertRejected(packageFile, "Among Us")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnsupportedRuntimeApi() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.getJSONObject("target").put("runtimeApi", "99.0")
            }
            assertRejected(packageFile, "Runtime API")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnsupportedAbi() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.getJSONObject("target").put("abi", JSONArray().put("x86_64"))
            }
            assertRejected(packageFile, "ABI")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsWildcardGameVersion() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.getJSONObject("target").put("gameVersion", "*")
            }
            assertRejected(packageFile, "バージョン")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsPayloadHashMismatch() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.getJSONArray("files").getJSONObject(0).put("sha256", "0".repeat(64))
            }
            assertRejected(packageFile, "SHA-256")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnlistedPayloadFile() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(
                root,
                extraEntries = listOf("payload/unlisted.txt" to "unlisted".toByteArray())
            )
            assertRejected(packageFile, "ファイル数")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsMissingPayloadFile() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.getJSONArray("files").put(
                    JSONObject()
                        .put("path", "assets/missing.bundle")
                        .put("sha256", "0".repeat(64))
                        .put("role", "asset")
                )
            }
            assertRejected(packageFile, "ファイル数")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsDirectoryTraversal() {
        val error = runCatching {
            AumodPackageInspector.normalizePath("../outside.dll", directory = false)
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(error?.message?.contains("相対パス") == true)
    }

    @Test
    fun rejectsCaseInsensitiveDuplicatePaths() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(
                root,
                extraEntries = listOf("PAYLOAD/samplemod.dll" to managedPe())
            )
            assertRejected(packageFile, "重複")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsNativeWindowsDllAsEntrypoint() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root, nativeEntrypoint = true)
            assertRejected(packageFile, "PE/CLRヘッダー")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsMissingManifest() {
        val root = temporaryDirectory()
        try {
            val packageFile = File(root, "missing-manifest.aumod")
            ZipOutputStream(FileOutputStream(packageFile)).use { zip ->
                zip.putNextEntry(ZipEntry("payload/readme.txt"))
                zip.write("missing manifest".toByteArray())
                zip.closeEntry()
            }
            assertRejected(packageFile, "aumod.json")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsArchiveTruncatedBeforeTheCentralDirectory() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root)
            val bytes = packageFile.readBytes()
            val signature = byteArrayOf(0x50, 0x4b, 0x01, 0x02)
            var offset = bytes.size - signature.size
            while (offset >= 0 && !signature.indices.all { bytes[offset + it] == signature[it] }) {
                offset--
            }
            assertTrue("ZIP central directory marker was not found", offset > 0)
            packageFile.writeBytes(bytes.copyOf(offset))
            assertRejected(packageFile, "中央ディレクトリ")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsUnknownFormatVersion() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.put("formatVersion", 2)
            }
            assertRejected(packageFile, "バージョン")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsDuplicateDependencyIds() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.put(
                    "dependencies",
                    JSONArray()
                        .put(JSONObject().put("id", "com.example.shared").put("versionRange", "1.*").put("optional", false))
                        .put(JSONObject().put("id", "com.example.shared").put("versionRange", "1.*").put("optional", true))
                )
            }
            assertRejected(packageFile, "重複")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsFractionalFormatVersion() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.put("formatVersion", 1.9)
            }
            assertRejected(packageFile, "バージョン")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsDeeplyNestedIgnoredJsonValues() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root, manifestTextTransform = { json ->
                json.dropLast(1) + ",\"ignored\":" + "[".repeat(80) + "0" + "]".repeat(80) + "}"
            })
            assertRejected(packageFile, "入れ子")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsDependenciesWhenPresentWithWrongJsonType() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.put("dependencies", "not-an-array")
            }
            assertRejected(packageFile, "配列")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsNullDependenciesWhenFieldIsPresent() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.put("dependencies", JSONObject.NULL)
            }
            assertRejected(packageFile, "配列")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsConflictsWhenPresentWithWrongJsonType() {
        val root = temporaryDirectory()
        try {
            val packageFile = createPackage(root) { manifest ->
                manifest.put("conflicts", JSONObject().put("id", "com.example.other"))
            }
            assertRejected(packageFile, "配列")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsExecutablePayloadDisguisedAsAsset() {
        val root = temporaryDirectory()
        try {
            val disguised = managedPe()
            val packageFile = createPackage(
                root,
                extraEntries = listOf("assets/picture.bin" to disguised)
            ) { manifest ->
                manifest.getJSONArray("files").put(
                    JSONObject()
                        .put("path", "assets/picture.bin")
                        .put("sha256", sha256(disguised))
                        .put("role", "asset")
                )
            }
            assertRejected(packageFile, "実行可能形式")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsFileAndChildPathCollision() {
        val root = temporaryDirectory()
        try {
            val child = "payload/SampleMod.dll/payload.bin"
            val childBytes = byteArrayOf(1, 2, 3)
            val packageFile = createPackage(
                root,
                extraEntries = listOf(child to childBytes)
            ) { manifest ->
                manifest.getJSONArray("files").put(
                    JSONObject()
                        .put("path", child)
                        .put("sha256", sha256(childBytes))
                        .put("role", "asset")
                )
            }
            assertRejected(packageFile, "パスが衝突")
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createPackage(
        root: File,
        extraEntries: List<Pair<String, ByteArray>> = emptyList(),
        nativeEntrypoint: Boolean = false,
        manifestTextTransform: (String) -> String = { it },
        customize: (JSONObject) -> Unit = {}
    ): File {
        val payload = listOf(
            "payload/SampleMod.dll" to if (nativeEntrypoint) nativePe() else managedPe(),
            "assets/roles.bundle" to "sample-role-assets".toByteArray()
        )
        val manifestFiles = JSONArray()
        payload.forEachIndexed { index, (path, bytes) ->
            manifestFiles.put(
                JSONObject()
                    .put("path", path)
                    .put("sha256", sha256(bytes))
                    .put("role", if (index == 0) "entrypoint" else "asset")
            )
        }
        val manifest = JSONObject()
            .put("format", "AUMOD")
            .put("formatVersion", 1)
            .put(
                "mod",
                JSONObject()
                    .put("id", "com.example.samplemod")
                    .put("name", "Sample Mobile Mod")
                    .put("version", "1.2.3")
                    .put("author", "Test Author")
            )
            .put(
                "target",
                JSONObject()
                    .put("platform", "android")
                    .put("gamePackage", AumodPackageInspector.GAME_PACKAGE)
                    .put("runtime", AumodPackageInspector.RUNTIME_ID)
                    .put("runtimeApi", AumodPackageInspector.RUNTIME_API)
                    .put("gameVersion", "2026.12.1")
                    .put("abi", JSONArray().put(AumodPackageInspector.SUPPORTED_ABI))
            )
            .put("entryAssembly", "payload/SampleMod.dll")
            .put(
                "dependencies",
                JSONArray().put(
                    JSONObject()
                        .put("id", "com.example.shared")
                        .put("versionRange", "1.*")
                        .put("optional", false)
                )
            )
            .put("conflicts", JSONArray().put("com.example.conflicting"))
            .put("files", manifestFiles)
        customize(manifest)

        val packageFile = File(root, "sample.aumod")
        ZipOutputStream(FileOutputStream(packageFile)).use { zip ->
            zip.putNextEntry(ZipEntry(AumodPackageInspector.MANIFEST_NAME))
            zip.write(manifestTextTransform(manifest.toString()).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            payload.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
            extraEntries.forEach { (path, bytes) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return packageFile
    }

    private fun assertRejected(file: File, messagePart: String) {
        val error = runCatching { AumodPackageInspector.inspect(file) }.exceptionOrNull()
        assertTrue("Expected IllegalArgumentException but was " + error, error is IllegalArgumentException)
        assertTrue(
            "Expected error containing '" + messagePart + "' but was '" + error?.message + "'",
            error?.message?.contains(messagePart, ignoreCase = true) == true
        )
    }

    private fun managedPe(): ByteArray = pe(isManaged = true)

    private fun nativePe(): ByteArray = pe(isManaged = false)

    private fun pe(isManaged: Boolean): ByteArray {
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
    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun temporaryDirectory(): File =
        File(System.getProperty("java.io.tmpdir"), "aumod-test-" + UUID.randomUUID())
            .apply { check(mkdirs() || isDirectory) }
}
