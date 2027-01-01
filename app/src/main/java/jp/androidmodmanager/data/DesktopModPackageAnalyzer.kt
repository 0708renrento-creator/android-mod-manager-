package jp.androidmodmanager.data

import java.util.Locale

/**
 * Conservative path-only inspection for desktop MOD archives.
 * It never extracts, loads, or executes archive entries.
 */
data class DesktopModPackageReport(
    val windowsMarkers: List<String>,
    val androidAbiLibraries: List<String>,
    val csharpSourceFiles: List<String>,
    val projectFiles: List<String>
) {
    val looksLikePcPackage: Boolean
        get() = windowsMarkers.isNotEmpty()

    val hasAndroidNativePayload: Boolean
        get() = androidAbiLibraries.isNotEmpty()

    val hasSourceForPorting: Boolean
        get() = csharpSourceFiles.isNotEmpty() || projectFiles.isNotEmpty()
}

object DesktopModPackageAnalyzer {
    fun inspect(entries: Iterable<String>): DesktopModPackageReport {
        val windowsMarkers = linkedSetOf<String>()
        val androidLibraries = linkedSetOf<String>()
        val sourceFiles = linkedSetOf<String>()
        val projectFiles = linkedSetOf<String>()

        entries.forEach { rawPath ->
            val path = rawPath.replace('\\', '/')
                .trim('/')
                .lowercase(Locale.ROOT)
            if (path.isBlank()) return@forEach

            val baseName = path.substringAfterLast('/')

            when {
                baseName == "winhttp.dll" ->
                    windowsMarkers += "Windowsブートストラップ: " + baseName
                baseName == "doorstop_config.ini" ->
                    windowsMarkers += "UnityDoorstop設定ファイル"
                path.startsWith("bepinex/plugins/") || path.contains("/bepinex/plugins/") ->
                    windowsMarkers += "BepInEx/Pluginsディレクトリ構成"
                path.startsWith("runtimes/win") || path.contains("/runtimes/win") ->
                    windowsMarkers += "Windows向け.NETランタイム部品"
                baseName.endsWith(".exe") ->
                    windowsMarkers += "Windows実行ファイル: " + baseName
            }

            val isNativeLibrary = baseName.endsWith(".so")
            if (isNativeLibrary) {
                when {
                    path.contains("/lib/arm64-v8a/") || path.startsWith("lib/arm64-v8a/") ->
                        androidLibraries += "arm64-v8a: " + rawPath.take(240)
                    path.contains("/lib/armeabi-v7a/") || path.startsWith("lib/armeabi-v7a/") ->
                        androidLibraries += "armeabi-v7a: " + rawPath.take(240)
                    path.contains("/lib/x86_64/") || path.startsWith("lib/x86_64/") ->
                        androidLibraries += "x86_64: " + rawPath.take(240)
                    path.contains("/lib/x86/") || path.startsWith("lib/x86/") ->
                        androidLibraries += "x86: " + rawPath.take(240)
                }
            }

            if (baseName.endsWith(".cs")) sourceFiles += rawPath.take(240)
            if (
                baseName.endsWith(".csproj") ||
                baseName.endsWith(".sln") ||
                baseName.endsWith(".props") ||
                baseName.endsWith(".targets")
            ) {
                projectFiles += rawPath.take(240)
            }
        }

        return DesktopModPackageReport(
            windowsMarkers = windowsMarkers.toList().take(MAX_MARKERS),
            androidAbiLibraries = androidLibraries.toList().take(MAX_MARKERS),
            csharpSourceFiles = sourceFiles.toList().take(MAX_MARKERS),
            projectFiles = projectFiles.toList().take(MAX_MARKERS)
        )
    }

    private const val MAX_MARKERS = 40
}
