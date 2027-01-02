package jp.androidmodmanager.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import dev.allofus.fusioncore.BootstrapActivity
import dev.allofus.fusioncore.tools.RuntimeEvidence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

enum class FusionCoreRuntimeLaunchResult {
    STARTED,
    GAME_NOT_INSTALLED,
    DEVICE_ABI_UNSUPPORTED,
    GAME_ABI_NOT_SUPPORTED,
    GAME_ABI_SCAN_UNKNOWN,
    STORAGE_PERMISSION_REQUIRED,
    LAUNCH_FAILED
}

/**
 * Starts the pinned FusionCore bootstrap embedded in this application.
 * STARTED means Android accepted the Activity launch request only. Later process events
 * and BepInEx log evidence are inspected separately.
 */
class FusionCoreRuntimeHost(context: Context) {
    private val appContext = context.applicationContext

    suspend fun launchAmongUs(): FusionCoreRuntimeLaunchResult = withContext(Dispatchers.IO) {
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

        appContext.packageManager.getLaunchIntentForPackage(FusionCoreIntegration.AMONG_US_PACKAGE)
            ?: return@withContext recordFailure(FusionCoreRuntimeLaunchResult.LAUNCH_FAILED)

        return@withContext try {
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
            RuntimeEvidence.recordCurrent("BOOTSTRAP_START_ACCEPTED", "Android accepted startActivity")
            FusionCoreRuntimeLaunchResult.STARTED
        } catch (_: Exception) {
            recordFailure(FusionCoreRuntimeLaunchResult.LAUNCH_FAILED)
        }
    }

    private fun recordFailure(
        result: FusionCoreRuntimeLaunchResult
    ): FusionCoreRuntimeLaunchResult {
        RuntimeEvidence.recordCurrent("LAUNCH_FAILED", result.name)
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
}
