package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreDeploymentAnalyzerTest {
    private fun file(
        id: String = "package",
        displayName: String = "Example.zip",
        fileType: String = "ZIP"
    ) = ImportedFile(
        id = id,
        displayName = displayName,
        storedPath = "/not-used",
        mimeType = null,
        sizeBytes = 100,
        sha256 = "a".repeat(64),
        importedAt = 1,
        fileType = fileType
    )

    private fun metadata(
        id: String = "package",
        gameVersion: String? = "2026.1",
        loader: String? = "BepInEx",
        managedAssembly: Boolean? = true,
        components: String = "Managed DLL: Example.dll",
        detectedFormat: String = "ZIP archive"
    ) = ModMetadata(
        fileId = id,
        analyzedAt = 1,
        detectedFormat = detectedFormat,
        modName = "Example",
        version = "1.0.0",
        author = "Test",
        gameVersion = gameVersion,
        loader = loader,
        architecture = null,
        managedAssembly = managedAssembly,
        manifestPath = "manifest.json",
        detectedComponents = components,
        warnings = "",
        modId = "example",
        dependenciesJson = "[]"
    )

    @Test
    fun validatedAumodCanPassPreflightButIsNeverDeclaredRuntimeCompatible() {
        val report = FusionCoreDeploymentAnalyzer.assess(
            file(displayName = "Example.aumod", fileType = "AUMOD"),
            metadata(
                loader = "BepInEx Fusion",
                detectedFormat = "AUMOD Android MOD package",
                components = "AUMOD format: v1 verified\nAUMOD entry assembly: payload/Example.dll"
            ),
            "2026.1"
        )

        assertFalse(report.blocksInstallation)
        assertEquals(CompatibilityState.UNKNOWN, report.state)
        assertTrue(report.issues.any { it.title == "実機での動作・承認状態は未確認" })
    }

    @Test
    fun aumodDeclaredForDifferentLoaderIsBlocked() {
        val report = FusionCoreDeploymentAnalyzer.assess(
            file(displayName = "Example.aumod", fileType = "AUMOD"),
            metadata(
                loader = "MelonLoader",
                detectedFormat = "AUMOD Android MOD package"
            ),
            "2026.1"
        )

        assertTrue(report.blocksInstallation)
        assertTrue(report.issues.any { it.title == "別ローダー向けMOD" })
    }

    @Test
    fun blocksExplicitGameVersionMismatch() {
        val report = FusionCoreDeploymentAnalyzer.assess(file(), metadata(gameVersion = "2025.9"), "2026.1")
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
        assertTrue(report.blocksInstallation)
        assertTrue(report.issues.any { it.title == "Among Usのゲーム版が不一致" })
    }

    @Test
    fun blocksNativeWindowsDll() {
        val report = FusionCoreDeploymentAnalyzer.assess(
            file(),
            metadata(components = "Native PE DLL: winplugin.dll"),
            "2026.1"
        )
        assertEquals(CompatibilityState.INCOMPATIBLE, report.state)
    }

    @Test
    fun blocksUnsupportedNativeLibrary() {
        val report = FusionCoreDeploymentAnalyzer.assess(
            file(),
            metadata(components = "Managed DLL: Example.dll\nNative library: lib/arm64-v8a/libhelper.so"),
            "2026.1"
        )
        assertTrue(report.blocksInstallation)
        assertTrue(report.issues.any { it.title == "ネイティブ.soは現在の導入対象外" })
    }

    @Test
    fun blocksWindowsBootstrapMarkers() {
        val report = FusionCoreDeploymentAnalyzer.assess(
            file(),
            metadata(components = "Managed DLL: Example.dll\nPC package marker: Windowsブートストラップ: winhttp.dll"),
            "2026.1"
        )
        assertTrue(report.blocksInstallation)
    }

    @Test
    fun unknownWhenGameVersionCannotBeChecked() {
        val report = FusionCoreDeploymentAnalyzer.assess(file(), metadata(), null)
        assertEquals(CompatibilityState.UNKNOWN, report.state)
        assertFalse(report.blocksInstallation)
    }

    @Test
    fun unknownWhenManifestDoesNotDeclareGameVersion() {
        val report = FusionCoreDeploymentAnalyzer.assess(file(), metadata(gameVersion = null), "2026.1")
        assertEquals(CompatibilityState.UNKNOWN, report.state)
    }

    @Test
    fun managedHeaderNeverProvesRuntimeCompatibility() {
        val report = FusionCoreDeploymentAnalyzer.assess(file(), metadata(), "2026.1")
        assertEquals(CompatibilityState.UNKNOWN, report.state)
        assertTrue(report.issues.any { it.title == "実機での動作・承認状態は未確認" })
    }

    @Test
    fun reportsAndroidMarkersWithoutTreatingThemAsProof() {
        val report = FusionCoreDeploymentAnalyzer.assess(
            file(),
            metadata(components = "Managed DLL: Example.dll\nAndroid source adaptation: RuntimePlatform.Android"),
            "2026.1"
        )
        assertEquals(CompatibilityState.UNKNOWN, report.state)
        assertTrue(report.issues.any { it.title == "Android向けの手掛かりを検出" })
    }

    @Test
    fun reportsUnverifiedRequiredDependencies() {
        val dependent = FusionCoreDeploymentAnalyzer.assess(
            file(),
            metadata().copy(dependenciesJson = """[{"name":"CoreLib","version":">=1.0.0"}]"""),
            "2026.1"
        )
        assertTrue(dependent.issues.any { it.title == "必須依存MODの確認が必要" })
    }

    @Test
    fun blocksMismatchedFileAndMetadataIdentity() {
        val report = FusionCoreDeploymentAnalyzer.assess(file("one"), metadata("two"), "2026.1")
        assertTrue(report.blocksInstallation)
    }

    @Test
    fun differentManagedModCanCoexistAndIsCounted() {
        val installed = FusionCoreModSnapshot(
            modId = "another.mod",
            modName = "Another Mod",
            version = "1.0.0",
            gameVersion = "2026.1",
            loader = "BepInEx"
        )
        val report = FusionCoreDeploymentAnalyzer.assess(
            file("package"),
            metadata("package"),
            "2026.1",
            installedMods = listOf(installed)
        )
        assertFalse(report.blocksInstallation)
        assertEquals(1, report.inspectedManagedModCount)
    }

    @Test
    fun reportsSNRDirectFusionCoreCompatibilityAsUnknownNotCompatible() {
        val report = FusionCoreDeploymentAnalyzer.assess(
            file(displayName = "SuperNewRoles-v3.3.1.0_Steam.zip"),
            metadata(
                components = "Managed DLL: SuperNewRoles.dll\n" +
                    "Possible MOD identity: SuperNewRoles (package DLL filename)\n" +
                    "Assembly target framework: .NETCoreApp,Version=v6.0\n" +
                    "Assembly reference: BepInEx.Unity.IL2CPP"
            ),
            "2026.1"
        )
        assertFalse(report.blocksInstallation)
        assertEquals(CompatibilityState.UNKNOWN, report.state)
        assertTrue(report.issues.any { it.title == "SNRのStarlightなし・FusionCore直接起動は未検証" })
        assertTrue(report.issues.any { it.title == "DLL内部の実行環境情報を検出" })
    }

    @Test
    fun knownInstalledRequiredDependencyIsNotReportedAsMissing() {
        val packageMetadata = metadata("package").copy(
            dependenciesJson = """[{"name":"CoreLib","version":">=1.0.0"}]"""
        )
        val dependency = FusionCoreModSnapshot(
            modId = "corelib",
            modName = "CoreLib",
            version = "1.2.0",
            gameVersion = "2026.1",
            loader = "BepInEx"
        )
        val report = FusionCoreDeploymentAnalyzer.assess(
            file("package"),
            packageMetadata,
            "2026.1",
            installedMods = listOf(dependency)
        )
        assertFalse(report.issues.any { it.title == "必須依存MODの確認が必要" })
        assertFalse(report.blocksInstallation)
    }

}