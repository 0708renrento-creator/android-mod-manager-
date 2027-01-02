package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreDeploymentAnalyzerTest {
    private fun file(id: String = "package") = ImportedFile(
        id = id,
        displayName = "Example.zip",
        storedPath = "/not-used",
        mimeType = null,
        sizeBytes = 100,
        sha256 = "a".repeat(64),
        importedAt = 1,
        fileType = "ZIP"
    )

    private fun metadata(
        id: String = "package",
        gameVersion: String? = "2026.1",
        loader: String? = "BepInEx",
        managedAssembly: Boolean? = true,
        components: String = "Managed DLL: Example.dll"
    ) = ModMetadata(
        fileId = id,
        analyzedAt = 1,
        detectedFormat = "ZIP archive",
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
            files("package"),
            metadata("package"),
            setOf("package"),
            "2026.1",
            installedMods = listOf(installed)
        )
        assertFalse(report.blocksInstallation)
        assertEquals(1, report.inspectedManagedModCount)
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
            files("package"),
            packageMetadata,
            setOf("package"),
            "2026.1",
            installedMods = listOf(dependency)
        )
        assertFalse(report.issues.any { it.title == "必須依存MODの確認が必要" })
        assertFalse(report.blocksInstallation)
    }

}