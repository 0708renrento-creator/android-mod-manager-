package jp.androidmodmanager.data

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.Properties
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal enum class FusionCoreRuntimeStorageStatus {
    READY,
    EXTERNAL_STORAGE_NOT_MOUNTED,
    EXTERNAL_STORAGE_NOT_WRITABLE,
    APP_STORAGE_NOT_WRITABLE,
    ASSET_SIZE_UNKNOWN,
    RUNTIME_ARCHIVE_SIZE_UNKNOWN,
    EXTERNAL_SPACE_INSUFFICIENT,
    APP_SPACE_INSUFFICIENT
}

internal data class FusionCoreRuntimeStorageEvidence(
    val externalMounted: Boolean,
    val externalWritable: Boolean,
    val appStorageWritable: Boolean,
    val assetBytesToCopy: Long?,
    val externalAvailableBytes: Long,
    val appAvailableBytes: Long,
    val externalRuntimeBytes: Long? = 0L,
    val appRuntimeBytes: Long? = 0L
)

internal data class FusionCoreRuntimeStorageReport(
    val status: FusionCoreRuntimeStorageStatus,
    val requiredExternalBytes: Long = 0L,
    val requiredAppBytes: Long = 0L,
    val detail: String
) {
    val isReady: Boolean get() = status == FusionCoreRuntimeStorageStatus.READY
}

/** Pure decision logic so storage thresholds and failure paths can be regression-tested. */
internal object FusionCoreRuntimeStorageAnalyzer {
    const val MIB: Long = 1024L * 1024L
    const val MIN_EXTERNAL_HEADROOM_BYTES: Long = 128L * MIB
    const val MIN_APP_HEADROOM_BYTES: Long = 256L * MIB

    fun analyze(evidence: FusionCoreRuntimeStorageEvidence): FusionCoreRuntimeStorageReport {
        if (!evidence.externalMounted) {
            return report(
                FusionCoreRuntimeStorageStatus.EXTERNAL_STORAGE_NOT_MOUNTED,
                "共有ストレージが利用可能な状態ではありません。"
            )
        }
        if (!evidence.externalWritable) {
            return report(
                FusionCoreRuntimeStorageStatus.EXTERNAL_STORAGE_NOT_WRITABLE,
                "FusionCore共有フォルダーへテスト書き込みできません。"
            )
        }
        if (!evidence.appStorageWritable) {
            return report(
                FusionCoreRuntimeStorageStatus.APP_STORAGE_NOT_WRITABLE,
                "アプリ専用ランタイム保存領域へテスト書き込みできません。"
            )
        }

        val assetBytes = evidence.assetBytesToCopy
        if (assetBytes == null || assetBytes < 0L) {
            return report(
                FusionCoreRuntimeStorageStatus.ASSET_SIZE_UNKNOWN,
                "Among Us APK内のAssets容量を安全に見積もれません。"
            )
        }

        val externalRuntimeBytes = evidence.externalRuntimeBytes
        val appRuntimeBytes = evidence.appRuntimeBytes
        if (externalRuntimeBytes == null || externalRuntimeBytes < 0L ||
            appRuntimeBytes == null || appRuntimeBytes < 0L
        ) {
            return report(
                FusionCoreRuntimeStorageStatus.RUNTIME_ARCHIVE_SIZE_UNKNOWN,
                "内蔵BepInEx/.NETランタイムの展開容量を確認できません。"
            )
        }

        val requiredExternal = safeAdd(
            safeAdd(assetBytes, externalRuntimeBytes),
            MIN_EXTERNAL_HEADROOM_BYTES
        )
        val requiredApp = safeAdd(appRuntimeBytes, MIN_APP_HEADROOM_BYTES)

        if (evidence.externalAvailableBytes < requiredExternal) {
            return FusionCoreRuntimeStorageReport(
                FusionCoreRuntimeStorageStatus.EXTERNAL_SPACE_INSUFFICIENT,
                requiredExternal,
                requiredApp,
                "共有ストレージの空き容量が不足しています。ゲームAssets・BepInEx展開容量と安全余裕を確保できません。"
            )
        }
        if (evidence.appAvailableBytes < requiredApp) {
            return FusionCoreRuntimeStorageReport(
                FusionCoreRuntimeStorageStatus.APP_SPACE_INSUFFICIENT,
                requiredExternal,
                requiredApp,
                "アプリ専用ストレージの空き容量が不足しています。.NETランタイム展開容量と安全余裕を確保できません。"
            )
        }
        return FusionCoreRuntimeStorageReport(
            FusionCoreRuntimeStorageStatus.READY,
            requiredExternal,
            requiredApp,
            "保存先への書き込みと、Assets・BepInEx・.NETの展開容量を確認しました。"
        )
    }

    private fun safeAdd(left: Long, right: Long): Long =
        if (left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right

    private fun report(status: FusionCoreRuntimeStorageStatus, detail: String) =
        FusionCoreRuntimeStorageReport(status, detail = detail)
}

/**
 * Performs non-destructive storage checks before FusionCore starts.
 *
 * Game assets follow SafeUnityAssetCache's fingerprint and final-file checks. Runtime
 * archive sizes are generated from the exact embedded ZIPs at build time so preflight
 * does not need to decompress large archives on the Android main or worker thread.
 */
internal object FusionCoreRuntimeStoragePreflight {
    private const val RUNTIME_METADATA_ASSET = "fusioncore-runtime-storage.properties"
    private data class AssetInventory(
        val totalBytes: Long,
        val fingerprint: ByteArray,
        val expectedFiles: Map<String, Long>
    )
    private data class RuntimeArchiveSizes(
        val bepinexBytes: Long,
        val dotnetBytes: Long,
        val bepinexSha256: ByteArray,
        val dotnetSha256: ByteArray
    )

    fun inspect(
        context: Context,
        apkPaths: List<String>,
        gamePackageName: String
    ): FusionCoreRuntimeStorageReport {
        val appContext = context.applicationContext
        val externalRoot = Environment.getExternalStorageDirectory()
        val fusionRoot = File(externalRoot, "FusionCore")
        val appRuntimeRoot = appContext.getDir("fusion_runtime", Context.MODE_PRIVATE)
        val externalMounted = Environment.MEDIA_MOUNTED == Environment.getExternalStorageState()
        val externalWritable = externalMounted && probeWritable(fusionRoot)
        val appStorageWritable = probeWritable(appRuntimeRoot)
        val runtimeSizes = readRuntimeArchiveSizes(appContext)
        val gameRoot = File(fusionRoot, gamePackageName)
        val bepinexDirectory = File(gameRoot, "BepInEx")
        val dotnetDirectory = File(appRuntimeRoot, "dotnet")
        val externalRuntimeBytes = runtimeSizes?.let { sizes ->
            if (isRuntimeArchiveInstalled(bepinexDirectory, "BepInEx-arm64.zip", sizes.bepinexSha256)) {
                0L
            } else {
                sizes.bepinexBytes
            }
        }
        val appRuntimeBytes = runtimeSizes?.let { sizes ->
            if (isRuntimeArchiveInstalled(dotnetDirectory, "dotnet-arm64.zip", sizes.dotnetSha256)) {
                0L
            } else {
                sizes.dotnetBytes
            }
        }

        val inventory = runCatching { inspectAssets(apkPaths) }.getOrNull()
        if (inventory == null) {
            return FusionCoreRuntimeStorageAnalyzer.analyze(
                FusionCoreRuntimeStorageEvidence(
                    externalMounted = externalMounted,
                    externalWritable = externalWritable,
                    appStorageWritable = appStorageWritable,
                    assetBytesToCopy = null,
                    externalAvailableBytes = availableBytes(externalRoot),
                    appAvailableBytes = availableBytes(appRuntimeRoot),
                    externalRuntimeBytes = externalRuntimeBytes,
                    appRuntimeBytes = appRuntimeBytes
                )
            )
        }

        val assetCache = File(gameRoot, "Assets")
        val cacheMatches = isCompleteAssetCache(assetCache, inventory)
        return FusionCoreRuntimeStorageAnalyzer.analyze(
            FusionCoreRuntimeStorageEvidence(
                externalMounted = externalMounted,
                externalWritable = externalWritable,
                appStorageWritable = appStorageWritable,
                assetBytesToCopy = if (cacheMatches) 0L else inventory.totalBytes,
                externalAvailableBytes = availableBytes(externalRoot),
                appAvailableBytes = availableBytes(appRuntimeRoot),
                externalRuntimeBytes = externalRuntimeBytes,
                appRuntimeBytes = appRuntimeBytes
            )
        )
    }

    private fun readRuntimeArchiveSizes(context: Context): RuntimeArchiveSizes? = runCatching {
        val properties = Properties()
        context.assets.open(RUNTIME_METADATA_ASSET).use { input ->
            properties.load(input)
        }
        require(properties.getProperty("format_version") == "1")
        val bepinex = properties.getProperty("bepinex_uncompressed_bytes")?.toLongOrNull()
            ?: return@runCatching null
        val dotnet = properties.getProperty("dotnet_uncompressed_bytes")?.toLongOrNull()
            ?: return@runCatching null
        val bepinexHash = parseSha256(properties.getProperty("bepinex_sha256"))
            ?: return@runCatching null
        val dotnetHash = parseSha256(properties.getProperty("dotnet_sha256"))
            ?: return@runCatching null
        require(bepinex >= 0L && dotnet >= 0L)
        RuntimeArchiveSizes(bepinex, dotnet, bepinexHash, dotnetHash)
    }.getOrNull()

    private fun parseSha256(value: String?): ByteArray? {
        if (value == null || value.length != 64 ||
            !value.all { it in '0'..'9' || it in 'a'..'f' }
        ) {
            return null
        }
        return runCatching {
            ByteArray(32) { index ->
                value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }

    private fun isRuntimeArchiveInstalled(
        directory: File,
        assetName: String,
        expectedHash: ByteArray
    ): Boolean {
        val safeAssetName = assetName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val markerName = ".fusioncore-" + safeAssetName + ".manifest"
        return dev.allofus.fusioncore.tools.SafeRuntimeArchiveInstaller.isInstalled(
            directory,
            markerName,
            expectedHash
        )
    }

    private fun inspectAssets(apkPaths: List<String>): AssetInventory? {
        if (apkPaths.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val expectedFiles = LinkedHashMap<String, Long>()
        var totalBytes = 0L
        var foundApk = false

        for (path in apkPaths.distinct()) {
            val apkFile = File(path)
            if (!apkFile.isFile) return null
            ZipFile(apkFile).use { zip ->
                foundApk = true
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.startsWith("assets/")) continue
                    if (entry.size < 0L || entry.crc < 0L) return null
                    if (totalBytes > Long.MAX_VALUE - entry.size) return null
                    totalBytes += entry.size
                    val relative = entry.name.removePrefix("assets/")
                    if (!isSafeRelativePath(relative)) return null
                    expectedFiles[relative] = entry.size
                    val record = entry.name + "\u0000" + entry.size + ":" + entry.crc + "\u0000"
                    digest.update(record.toByteArray(Charsets.UTF_8))
                }
            }
        }
        return if (foundApk && expectedFiles.isNotEmpty()) {
            AssetInventory(totalBytes, digest.digest(), expectedFiles)
        } else {
            null
        }
    }

    private fun isCompleteAssetCache(assetRoot: File, inventory: AssetInventory): Boolean {
        if (Files.isSymbolicLink(assetRoot.toPath())) return false
        val marker = File(assetRoot, ".fusion_copied")
        if (Files.isSymbolicLink(marker.toPath()) || !marker.isFile ||
            marker.length() != inventory.fingerprint.size.toLong()
        ) return false
        val actualFingerprint = runCatching { marker.readBytes() }.getOrNull() ?: return false
        if (!MessageDigest.isEqual(inventory.fingerprint, actualFingerprint)) return false

        val canonicalRoot = runCatching { assetRoot.canonicalPath + File.separator }.getOrNull()
            ?: return false
        return inventory.expectedFiles.all { (relative, expectedSize) ->
            runCatching {
                val target = File(assetRoot, relative)
                target.canonicalPath.startsWith(canonicalRoot) &&
                    target.isFile &&
                    target.length() == expectedSize
            }.getOrDefault(false)
        }
    }

    private fun isSafeRelativePath(relative: String): Boolean {
        if (relative.isEmpty() || relative.startsWith("/") ||
            relative.contains('\\') || relative.contains('\u0000') || relative.contains(':')
        ) return false
        return relative.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    private fun probeWritable(directory: File): Boolean {
        return try {
            if (!directory.isDirectory && !directory.mkdirs()) return false
            if (!directory.isDirectory || !directory.canWrite()) return false
            val probe = File.createTempFile(".runtime-preflight-", ".tmp", directory)
            try {
                FileOutputStream(probe).use { output ->
                    output.write(byteArrayOf(0x46, 0x43, 0x50, 0x31))
                    output.fd.sync()
                }
                probe.delete() && !probe.exists()
            } finally {
                if (probe.exists()) probe.delete()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun availableBytes(directory: File): Long = try {
        StatFs(directory.absolutePath).availableBytes
    } catch (_: Exception) {
        0L
    }
}
