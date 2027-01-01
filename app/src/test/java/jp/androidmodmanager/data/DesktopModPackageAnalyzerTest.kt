package jp.androidmodmanager.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopModPackageAnalyzerTest {
    @Test
    fun detectsCommonWindowsModPackageMarkers() {
        val report = DesktopModPackageAnalyzer.inspect(
            listOf(
                "BepInEx/plugins/Example/Example.dll",
                "winhttp.dll",
                "doorstop_config.ini",
                "Among Us.exe"
            )
        )

        assertTrue(report.looksLikePcPackage)
        assertTrue(report.windowsMarkers.any { it.contains("BepInEx") })
        assertTrue(report.windowsMarkers.any { it.contains("Windowsブートストラップ") })
    }

    @Test
    fun detectsAndroidAbiLibrariesWithoutAssumingCompatibility() {
        val report = DesktopModPackageAnalyzer.inspect(
            listOf("lib/arm64-v8a/libexample.so")
        )

        assertTrue(report.hasAndroidNativePayload)
        assertFalse(report.looksLikePcPackage)
        assertTrue(report.androidAbiLibraries.single().contains("arm64-v8a"))
    }

    @Test
    fun detectsSourceAndProjectFilesForPossiblePortingReview() {
        val report = DesktopModPackageAnalyzer.inspect(
            listOf("src/Plugin.cs", "Plugin.csproj", "Solution.sln")
        )

        assertTrue(report.hasSourceForPorting)
        assertTrue(report.csharpSourceFiles.contains("src/Plugin.cs"))
        assertTrue(report.projectFiles.size == 2)
    }

    @Test
    fun aPlainManagedDllNameDoesNotProveWindowsOnlyPackaging() {
        val report = DesktopModPackageAnalyzer.inspect(
            listOf("plugins/Example.dll")
        )

        assertFalse(report.looksLikePcPackage)
        assertFalse(report.hasAndroidNativePayload)
    }
}
