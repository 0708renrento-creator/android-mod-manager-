package jp.androidmodmanager.data

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import dev.allofus.fusioncore.BootstrapActivity
import dev.allofus.fusioncore.tools.RuntimeEvidence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class FusionCoreRuntimeLaunchResult {
    STARTED,
    ALREADY_LAUNCHING,
    GAME_NOT_INSTALLED,
    DEVICE_ABI_UNSUPPORTED,
    GAME_ABI_NOT_SUPPORTED,
    GAME_ABI_SCAN_UNKNOWN,
    STORAGE_PERMISSION_REQUIRED,
    STORAGE_NOT_MOUNTED,
    STORAGE_NOT_WRITABLE,
    APP_STORAGE_NOT_WRITABLE,
    STORAGE_ASSET_SIZE_UNKNOWN,
    RUNTIME_ARCHIVE_SIZE_UNKNOWN,
    EXTERNAL_SPACE_INSUFFICIENT,
    APP_SPACE_INSUFFICIENT,
    STORAGE_PREFLIGHT_FAILED,
    LAUNCH_FAILED
}

/**
 * Starts the pinned FusionCore bootstrap embedded in this application.
 * STARTED means Android accepted the Activity launch request only. Later process events
 * and BepInEx log evidence are inspected separately.
 */
class FusionCoreRuntimeHost(context: Context) {
    private val appContext = context.applicationContext

    suspend fun launchAmongUs(): FusionCoreRuntimeLaunchResult {
        if (!launchInProgress.compareAndSet(false, true)) {
            return FusionCoreRuntimeLaunchResult.ALREADY_LAUNCHING
        }
        return try {
            withContext(Dispatchers.IO) {
                if (isRuntimeProcessRunning() ||
                    SystemClock.elapsedRealtime() < launchCooldownUntilElapsedMs.get()
                ) {
                    return@withContext FusionCoreRuntimeLaunchResult.ALREADY_LAUNCHING
                }

                val sessionId = UUID.randomUUID().toString()
                RuntimeEvidence.startSession(appContext, sessionId)

                if ("arm64-v8a" !in Build.SUPPORTED_ABIS) {
                    return@withContext recordFailure(FusionCoreRuntimeLaunchResult.DEVICE_ABI_UNSUPPORTED)
                }

                val gameInfo = installedGameInfo()
                    ?: return@withContext recordFailure(FusionCoreRuntimeLaunchResult.GAME_NOT_INSTALLED)

                val apkPaths = buildList {
                    gameInfo.sourceDir?.takeIf(String::isNotBlank)?.let(::add)
                    gameInfo.splitSourceDirs?.filter(String::isNotBlank)?.forEach(::add)
                }.distinct()

                val scan = GameIl2CppAbiInspector.inspectApkPaths(apkPaths)
                if (!scan.isComplete) {
                    return@withContext recordFailure(FusionCoreRuntimeLaunchResult.GAME_ABI_SCAN_UNKNOWN)
                }
                if ("arm64-v8a" !in scan.detectedAbis) {
                    return@withContext recordFailure(FusionCoreRuntimeLaunchResult.GAME_ABI_NOT_SUPPORTED)
                }

                if (!hasStorageAccess()) {
                    return@withContext recordFailure(FusionCoreRuntimeLaunchResult.STORAGE_PERMISSION_REQUIRED)
                }

                val storage = try {
                    FusionCoreRuntimeStoragePreflight.inspect(
                        appContext,
                        apkPaths,
                        FusionCoreIntegration.AMONG_US_PACKAGE
                    )
                } catch (error: Exception) {
                    RuntimeEvidence.recordCurrent(
                        "RUNTIME_STORAGE_PREFLIGHT_FAILED",
                        error.javaClass.simpleName
                    )
                    return@withContext recordFailure(
                        FusionCoreRuntimeLaunchResult.STORAGE_PREFLIGHT_FAILED,
                        error.javaClass.simpleName
                    )
                }

                val storageFailure = when (storage.status) {
                    FusionCoreRuntimeStorageStatus.READY -> null
                    FusionCoreRuntimeStorageStatus.EXTERNAL_STORAGE_NOT_MOUNTED ->
                        FusionCoreRuntimeLaunchResult.STORAGE_NOT_MOUNTED
                    FusionCoreRuntimeStorageStatus.EXTERNAL_STORAGE_NOT_WRITABLE ->
                        FusionCoreRuntimeLaunchResult.STORAGE_NOT_WRITABLE
                    FusionCoreRuntimeStorageStatus.APP_STORAGE_NOT_WRITABLE ->
                        FusionCoreRuntimeLaunchResult.APP_STORAGE_NOT_WRITABLE
                    FusionCoreRuntimeStorageStatus.ASSET_SIZE_UNKNOWN ->
                        FusionCoreRuntimeLaunchResult.STORAGE_ASSET_SIZE_UNKNOWN
                    FusionCoreRuntimeStorageStatus.RUNTIME_ARCHIVE_SIZE_UNKNOWN ->
                        FusionCoreRuntimeLaunchResult.RUNTIME_ARCHIVE_SIZE_UNKNOWN
                    FusionCoreRuntimeStorageStatus.EXTERNAL_SPACE_INSUFFICIENT ->
                        FusionCoreRuntimeLaunchResult.EXTERNAL_SPACE_INSUFFICIENT
                    FusionCoreRuntimeStorageStatus.APP_SPACE_INSUFFICIENT ->
                        FusionCoreRuntimeLaunchResult.APP_SPACE_INSUFFICIENT
                }
                if (storageFailure != null) {
                    RuntimeEvidence.recordCurrent(
                        "RUNTIME_STORAGE_PREFLIGHT_FAILED",
                        storage.status.name + ": " + storage.detail
                    )
                    return@withContext recordFailure(storageFailure, storage.detail)
                }

                appContext.packageManager.getLaunchIntentForPackage(FusionCoreIntegration.AMONG_US_PACKAGE)
                    ?: return@withContext recordFailure(FusionCoreRuntimeLaunchResult.LAUNCH_FAILED)

                try {
                    val intent = Intent(appContext, BootstrapActivity::class.java).apply {
                        putExtra(BootstrapActivity.EXTRA_TARGET_PACKAGE, FusionCoreIntegration.AMONG_US_PACKAGE)
                        putExtra(BootstrapActivity.EXTRA_USE_ORIGINAL_LIBUNITY, false)
                        putExtra(BootstrapActivity.EXTRA_USE_IL2CPP2MONO, false)
                        putExtra(RuntimeEvidence.EXTRA_SESSION_ID, sessionId)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    withContext(Dispatchers.Main) {
                        appContext.startActivity(intent)
                    }
                    launchCooldownUntilElapsedMs.set(
                        SystemClock.elapsedRealtime() + LAUNCH_ACCEPT_COOLDOWN_MS
                    )
                    RuntimeEvidence.recordCurrent(
                        "BOOTSTRAP_START_ACCEPTED",
                        "Android accepted startActivity after storage preflight"
                    )
                    FusionCoreRuntimeLaunchResult.STARTED
                } catch (error: Exception) {
                    recordFailure(
                        FusionCoreRuntimeLaunchResult.LAUNCH_FAILED,
                        error.javaClass.simpleName
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            RuntimeEvidence.recordCurrent(
                "RUNTIME_LAUNCH_UNEXPECTED_ERROR",
                error.javaClass.simpleName
            )
            FusionCoreRuntimeLaunchResult.LAUNCH_FAILED
        } finally {
            launchInProgress.set(false)
        }
    }

    private fun isRuntimeProcessRunning(): Boolean {
        return try {
            val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return true
            val runningProcesses = manager.runningAppProcesses ?: return true
            val processNames = runningProcesses.mapNotNull { it.processName }
            FusionCoreRuntimeProcessIdentity.isRunning(appContext.packageName, processNames)
        } catch (error: Exception) {
            RuntimeEvidence.recordCurrent(
                "RUNTIME_PROCESS_CHECK_FAILED",
                error.javaClass.simpleName
            )
            true
        }
    }

    private fun recordFailure(
        result: FusionCoreRuntimeLaunchResult,
        detail: String = result.name
    ): FusionCoreRuntimeLaunchResult {
        RuntimeEvidence.recordCurrent("LAUNCH_FAILED", result.name + ": " + detail)
        return result
    }

    fun openStoragePermissionSettings(): Boolean = try {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                .setData(Uri.parse("package:" + appContext.packageName))
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:" + appContext.packageName))
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
    }

    private fun installedGameInfo(): ApplicationInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.getApplicationInfo(
                FusionCoreIntegration.AMONG_US_PACKAGE,
                android.content.pm.PackageManager.ApplicationInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getApplicationInfo(FusionCoreIntegration.AMONG_US_PACKAGE, 0)
        }
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }
    companion object {
        private const val LAUNCH_ACCEPT_COOLDOWN_MS = 8_000L
        private val launchInProgress = AtomicBoolean(false)
        private val launchCooldownUntilElapsedMs = AtomicLong(0L)
    }
}

internal object FusionCoreRuntimeProcessIdentity {
    const val PROCESS_SUFFIX = ":fusion_runtime"

    fun processName(packageName: String): String = packageName + PROCESS_SUFFIX

    fun isRunning(packageName: String, runningProcessNames: Collection<String>): Boolean =
        processName(packageName) in runningProcessNames
}
