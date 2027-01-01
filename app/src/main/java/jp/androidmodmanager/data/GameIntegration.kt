package jp.androidmodmanager.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

data class GameInstallStatus(
    val installed: Boolean,
    val versionName: String? = null,
    val versionCode: Long? = null,
    val lastUpdated: Long? = null
)

data class ModLauncherStatus(
    val installed: Boolean,
    val versionName: String? = null,
    val versionCode: Long? = null
)

class GameIntegration(private val context: Context) {
    fun checkInstalled(): GameInstallStatus {
        val info = installedPackageInfo(GAME_PACKAGE)
            ?: return GameInstallStatus(installed = false)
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

    fun checkStarlightInstalled(): ModLauncherStatus {
        val info = installedPackageInfo(STARLIGHT_PACKAGE)
            ?: return ModLauncherStatus(installed = false)
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return ModLauncherStatus(
            installed = true,
            versionName = info.versionName,
            versionCode = code
        )
    }

    /** Opens the unmodified official game. This does not activate manager profiles. */
    fun launchInstalledGame(): Boolean = launchPackage(GAME_PACKAGE)

    /** Opens the public Starlight launcher; the user chooses an available approved mod there. */
    fun launchStarlight(): Boolean = launchPackage(STARLIGHT_PACKAGE)

    fun openStarlightStorePage(): Boolean = openExternalUrl(STARLIGHT_STORE_URL)

    /** Opens the official SNR Android installation guide. */
    fun openSnrAndroidGuide(): Boolean = openExternalUrl(SNR_ANDROID_GUIDE_URL)

    private fun openExternalUrl(url: String): Boolean = try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }

    private fun launchPackage(packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun installedPackageInfo(packageName: String): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }

    companion object {
        const val GAME_PACKAGE = "com.innersloth.spacemafia"
        const val STARLIGHT_PACKAGE = "dev.allofus.starlight"
        const val STARLIGHT_STORE_URL =
            "https://play.google.com/store/apps/details?id=dev.allofus.starlight"
        const val SNR_ANDROID_GUIDE_URL =
            "https://wiki.supernewroles.com/Android%E7%89%88%E3%81%AE%E3%82%A4%E3%83%B3%E3%82%B9%E3%83%88%E3%83%BC%E3%83%AB%E6%96%B9%E6%B3%95"
    }
}
