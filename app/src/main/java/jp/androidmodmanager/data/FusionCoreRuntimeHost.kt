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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 *
 * The runtime runs in the dedicated :fusion_runtime process declared by the
 * fusioncore-runtime library manifest. It does not start the external FusionCore app.
 */
class FusionCoreRuntimeHost(context: Context) {
    private val appContext = context.applicationContext

    suspend fun launchAmongUs(): FusionCoreRuntimeLaunchResult = withContext(Dispatchers.IO) {
        if ("arm64-v8a" !in Build.SUPPORTED_ABIS) {
            return@withContext FusionCoreRuntimeLaunchResult.DEVICE_ABI_UNSUPPORTED
        }

        val gameInfo = installedGameInfo()
            ?: return@withContext FusionCoreRuntimeLaunchResult.GAME_NOT_INSTALLED

        val apkPaths = buildList {
            gameInfo.sourceDir?.takeIf(String::isNotBlank)?.let(::add)
            gameInfo.splitSourceDirs?.filter(String::isNotBlank)?.forEach(::add)
        }.distinct()

        val scan = GameIl2CppAbiInspector.inspectApkPaths(apkPaths)
        if (!scan.isComplete) {
            return@withContext FusionCoreRuntimeLaunchResult.GAME_ABI_SCAN_UNKNOWN
        }
        if ("arm64-v8a" !in scan.detectedAbis) {
            return@withContext FusionCoreRuntimeLaunchResult.GAME_ABI_NOT_SUPPORTED
        }

        if (!hasStorageAccess()) {
            return@withContext FusionCoreRuntimeLaunchResult.STORAGE_PERMISSION_REQUIRED
        }

        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(FusionCoreIntegration.AMONG_US_PACKAGE)
            ?: return@withContext FusionCoreRuntimeLaunchResult.LAUNCH_FAILED

        return@withContext try {
            val intent = Intent(appContext, BootstrapActivity::class.java).apply {
                putExtra(BootstrapActivity.EXTRA_TARGET_PACKAGE, FusionCoreIntegration.AMONG_US_PACKAGE)
                putExtra(BootstrapActivity.EXTRA_USE_ORIGINAL_LIBUNITY, false)
                putExtra(BootstrapActivity.EXTRA_USE_IL2CPP2MONO, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            withContext(Dispatchers.Main) {
                appContext.startActivity(intent)
            }
            FusionCoreRuntimeLaunchResult.STARTED
        } catch (_: Exception) {
            FusionCoreRuntimeLaunchResult.LAUNCH_FAILED
        }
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
