package jp.androidmodmanager.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePortabilityAnalyzerTest {
    @Test
    fun identifiesSnrAndroidPortingImplementationAndBuildInputs() {
        val paths = listOf(
            "SuperNewRoles/SuperNewRoles.csproj",
            "SuperNewRoles/main.cs",
            "SuperNewRoles/Modules/AndroidRightStickAim.cs",
            "SuperNewRoles/Resources/snrsprites_android.bundle",
            "SuperNewRoles/Android/PresetFilePickerBridge/src/com/supernewroles/preset/PresetFilePickerBridge.java",
            "SuperNewRoles.Tests/AssemblySafetyTests.cs"
        )
        val texts = mapOf(
            "SuperNewRoles/SuperNewRoles.csproj" to """
                <TargetFramework>net6.0</TargetFramework>
                <LibReference Include="$(Build)/core/*.dll" />
                <LibReference Include="$(Build)/interop/*.dll" />
            """.trimIndent(),
            "SuperNewRoles/main.cs" to """
                namespace SuperNewRoles;
                if (ModHelpers.IsAndroid())
                    PatchAll(Harmony);
                var platform = RuntimePlatform.Android;
            """.trimIndent(),
            "SuperNewRoles/Modules/AndroidRightStickAim.cs" to """
                if (Input.touchCount > 0) {
                    var phase = TouchPhase.Began;
                }
                var data = Application.persistentDataPath;
            """.trimIndent(),
            "SuperNewRoles/Modules/PresetFilePicker.cs" to """
                AndroidJavaReflectionInvoker.InvokeStatic();
                AndroidJNI.FindClass("android/app/Activity");
            """.trimIndent(),
            "SuperNewRoles.Tests/AssemblySafetyTests.cs" to """
                the same plugin DLL must pass Starlight's Android safety validation
            """.trimIndent()
        )

        val report = SourcePortabilityAnalyzer.inspect(paths, texts)

        assertTrue(report.isSuperNewRolesSource)
        assertTrue(report.projectTargets.any { it.contains("net6.0") })
        assertTrue(report.androidCodeMarkers.any { it.contains("ModHelpers") })
        assertTrue(report.androidCodeMarkers.any { it.contains("TouchPhase") })
        assertTrue(report.androidAssetPaths.any { it.endsWith("_android.bundle") })
        assertTrue(report.androidBridgePaths.any { it.endsWith(".java") })
        assertTrue(report.externalGameReferenceMarkers.any { it.contains("$(Build)") })
        assertTrue(report.notes.any { it.contains("Android") })
        assertTrue(report.notes.any { it.contains("Starlight") && it.contains("実行時依存") })
    }

    @Test
    fun compiledPcPackageWithoutSourceCannotBeMarkedAsPortable() {
        val report = SourcePortabilityAnalyzer.inspect(
            listOf("BepInEx/plugins/Example/Example.dll", "winhttp.dll"),
            emptyMap()
        )

        assertFalse(report.isSuperNewRolesSource)
        assertTrue(report.sourceFileCount == 0)
        assertTrue(report.windowsCodeMarkers.isEmpty())
        assertTrue(report.notes.any { it.contains("コンパイル済みPC DLL") })
    }

    @Test
    fun doesNotMisidentifyGenericAndroidAwareProjectAsSnr() {
        val report = SourcePortabilityAnalyzer.inspect(
            listOf("Example/Example.csproj", "Example/TouchInput.cs"),
            mapOf(
                "Example/Example.csproj" to "<TargetFramework>net6.0</TargetFramework>",
                "Example/TouchInput.cs" to "if (RuntimePlatform.Android) Input.touchCount;"
            )
        )

        assertFalse(report.isSuperNewRolesSource)
        assertTrue(report.androidCodeMarkers.isNotEmpty())
        assertTrue(report.notes.any { it.contains("Android向けコード候補") })
    }
}
