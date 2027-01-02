package jp.androidmodmanager.data

import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Enumeration
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal enum class FusionCoreRuntimeStorageStatus {
    READY,
    EXTERNAL_STORAGE_NOT_MOUNTED,
    EXTERNAL_STORAGE_NOT_WRITABLE,
    APP_STORAGE_NOT_WRITABLE,
    ASSET_SIZE_UNKNOWN,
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
    val appRuntimeAlreadyExtracted: Boolean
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
    const val FIRST_LAUNCH_APP_HEADROOM_BYTES: Long = 256L * MIB
    const val REUSE_RUNTIME_APP_HEADROOM_BYTES: Long = 96L * MIB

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

        val requiredExternal = safeAdd(assetBytes, MIN_EXTERNAL_HEADROOM_BYTES)
        val requiredApp = if (evidence.appRuntimeAlreadyExtracted) {
            REUSE_RUNTIME_APP_HEADROOM_BYTES
        } else {
            FIRST_LAUNCH_APP_HEADROOM_BYTES
        }

        if (evidence.externalAvailableBytes < requiredExternal) {
            return FusionCoreRuntimeStorageReport(
                FusionCoreRuntimeStorageStatus.EXTERNAL_SPACE_INSUFFICIENT,
                requiredExternal,
                requiredApp,
                "共有ストレージの空き容量が不足しています。Assetsコピー容量と安全余裕を確保できません。"
            )
        }
        if (evidence.appAvailableBytes < requiredApp) {
            return FusionCoreRuntimeStorageReport(
                FusionCoreRuntimeStorageStatus.APP_SPACE_INSUFFICIENT,
                requiredExternal,
                requiredApp,
                "アプリ専用ストレージの空き容量が不足しています。内蔵.NETランタイムの展開領域を確保できません。"
            )
        }
        return FusionCoreRuntimeStorageReport(
            FusionCoreRuntimeStorageStatus.READY,
            requiredExternal,
            requiredApp,
            "保存先への書き込みと、共有・アプリ専用ストレージの空き容量を確認しました。"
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
 * The game asset estimate mirrors FusionCore's copyAssets() rule: sum the uncompressed
 * sizes of APK entries below assets/. A matching .fusion_copied fingerprint avoids
 * requiring space for a second copy on subsequent launches.
 */
internal object FusionCoreRuntimeStoragePreflight {
    private data class AssetInventory(val totalBytes: Long, val fingerprint: ByteArray)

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
        val inventory = runCatching { inspectAssets(apkPaths) }.getOrNull()
            ?: return FusionCoreRuntimeStorageAnalyzer.analyze(
                FusionCoreRuntimeStorageEvidence(
                    externalMounted = externalMounted,
                    externalWritable = externalMounted && probeWritable(fusionRoot),
                    appStorageWritable = probeWritable(appRuntimeRoot),
                    assetBytesToCopy = null,
                    externalAvailableBytes = availableBytes(externalRoot),
                    appAvailableBytes = availableBytes(appRuntimeRoot),
                    appRuntimeAlreadyExtracted = false
                )
            )

        val assetCache = File(
            File(fusionRoot, gamePackageName),
            "Assets/.fusion_copied"
        )
        val cacheMatches = markerMatches(assetCache, inventory.fingerprint)
        val dotnetRoot = File(appRuntimeRoot, "dotnet")
        val runtimeAlreadyExtracted =
            File(dotnetRoot, "System.Private.CoreLib.dll").isFile &&
                File(dotnetRoot, "Microsoft.NETCore.App.runtimeconfig.json").isFile

        return FusionCoreRuntimeStorageAnalyzer.analyze(
            FusionCoreRuntimeStorageEvidence(
                externalMounted = externalMounted,
                externalWritable = externalMounted && probeWritable(fusionRoot),
                appStorageWritable = probeWritable(appRuntimeRoot),
                assetBytesToCopy = if (cacheMatches) 0L else inventory.totalBytes,
                externalAvailableBytes = availableBytes(externalRoot),
                appAvailableBytes = availableBytes(appRuntimeRoot),
                appRuntimeAlreadyExtracted = runtimeAlreadyExtracted
            )
        )
    }

    private fun inspectAssets(apkPaths: List<String>): AssetInventory? {
        if (apkPaths.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
        var foundApk = false

        for (path in apkPaths.distinct()) {
            val apkFile = File(path)
            if (!apkFile.isFile) return null
            ZipFile(apkFile).use { zip ->
                foundApk = true
                val entries: Enumeration<out ZipEntry> = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.startsWith("assets/")) continue
                    if (entry.size < 0L || entry.crc < 0L) return null
                    if (totalBytes > Long.MAX_VALUE - entry.size) return null
                    totalBytes += entry.size
                    val record = entry.name + "\u0000" + entry.size + ":" + entry.crc + "\u0000"
                    digest.update(record.toByteArray(Charsets.UTF_8))
                }
            }
        }
        return if (foundApk) AssetInventory(totalBytes, digest.digest()) else null
    }

    private fun markerMatches(marker: File, expected: ByteArray): Boolean {
        if (!marker.isFile || marker.length() != expected.size.toLong()) return false
        return runCatching { marker.readBytes().contentEquals(expected) }.getOrDefault(false)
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
