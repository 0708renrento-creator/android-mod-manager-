package jp.androidmodmanager.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

data class GameInstallStatus(
    val installed: Boolean,
    val versionName: String? = null,
    val versionCode: Long? = null,
    val lastUpdated: Long? = null
)

class GameIntegration(private val context: Context) {
    fun checkInstalled(): GameInstallStatus {
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    GAME_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(GAME_PACKAGE, 0)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return GameInstallStatus(installed = false)
        } catch (_: SecurityException) {
            return GameInstallStatus(installed = false)
        }

        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

        return GameInstallStatus(
            installed = true,
            versionName = info.versionName,
            versionCode = code,
            lastUpdated = info.lastUpdateTime
        )
    }

    fun launchInstalledGame(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(GAME_PACKAGE)
            ?: return false
        return try {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val GAME_PACKAGE = "com.innersloth.spacemafia"
    }
}
