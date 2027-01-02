package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreAssemblyCompatibilityAnalyzerTest {
    @Test
    fun exactAssemblyVersionIsResolved() {
        val runtime = listOf(identity("BepInEx.Unity.IL2CPP", "6.0.0.0", "core/BepInEx.Unity.IL2CPP.dll"))
        val plugins = listOf(plugin(
            "plugins/SNR/SuperNewRoles.dll",
            refs = listOf(reference("BepInEx.Unity.IL2CPP", "6.0.0.0"))
        ))

        val report = analyze(runtime, plugins)

        assertTrue(report.findings.isEmpty())
        assertEquals(1, report.referencesChecked)
    }

    @Test
    fun versionDifferenceIsReportedWithoutClaimingRuntimeFailure() {
        val runtime = listOf(identity("HarmonyX", "2.10.2.0", "core/HarmonyX.dll"))
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(reference("HarmonyX", "2.9.0.0"))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(1, report.findings.size)
        assertEquals(AssemblyDependencyFindingType.VERSION_MISMATCH, report.findings.single().type)
        assertEquals(listOf("2.10.2.0"), report.findings.single().availableVersions)
    }

    @Test
    fun dependencyNotFoundInSelectedFoldersIsReportedAsScopedEvidence() {
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(reference("ThirdParty.Helper", "1.0.0.0"))
        ))

        val report = analyze(emptyList(), plugins)

        assertEquals(AssemblyDependencyFindingType.NOT_FOUND_IN_SCANNED_FOLDERS, report.findings.single().type)
        assertTrue(report.findings.single().note.contains("欠落確定ではありません"))
    }

    @Test
    fun frameworkReferencesAreNotMistakenForMissingFusionCoreFiles() {
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(
                reference("System.Runtime", "6.0.0.0"),
                reference("System.Collections", "6.0.0.0"),
                reference("netstandard", "2.1.0.0")
            )
        ))

        val report = analyze(emptyList(), plugins)

        assertTrue(report.findings.isEmpty())
        assertEquals(0, report.referencesChecked)
    }

    @Test
    fun duplicateRuntimeAssemblyVersionsAreReported() {
        val runtime = listOf(
            identity("HarmonyX", "2.10.2.0", "core/HarmonyX.dll"),
            identity("HarmonyX", "2.11.0.0", "interop/HarmonyX.dll")
        )
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = listOf(reference("HarmonyX", "2.10.2.0"))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(AssemblyDependencyFindingType.DUPLICATE_ASSEMBLY_IDENTITY, report.findings.single().type)
        assertEquals(listOf("2.10.2.0", "2.11.0.0"), report.findings.single().availableVersions)
    }

    @Test
    fun oneInstalledPluginCanSatisfyAnotherPluginsReference() {
        val plugins = listOf(
            plugin("plugins/Main/Main.dll", refs = listOf(reference("Helper", "1.2.0.0"))),
            plugin("plugins/Helper/Helper.dll", name = "Helper", version = "1.2.0.0", refs = emptyList())
        )

        val report = analyze(emptyList(), plugins)

        assertTrue(report.findings.isEmpty())
    }

    @Test
    fun unparsedPluginDoesNotCreateFalseMissingDependencyFindings() {
        val plugins = listOf(
            FusionCorePluginAssembly(
                fileName = "Unknown.dll",
                relativePath = "plugins/Unknown.dll",
                assemblyName = null,
                assemblyVersion = null,
                references = emptyList(),
                metadataParsed = false
            )
        )

        val report = analyze(emptyList(), plugins)

        assertTrue(report.findings.isEmpty())
        assertEquals(0, report.pluginAssembliesParsed)
    }

    @Test
    fun missingReferencedTypeIsReportedWhenTargetAssemblyWasInspected() {
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(type("BepInEx.ExistingType", methods = listOf("Initialize")))
        ))
        val plugins = listOf(plugin(
            "plugins/SNR/SuperNewRoles.dll",
            refs = emptyList(),
            typeRefs = listOf(typeRef("BepInEx.MissingType", "BepInEx.Unity.IL2CPP"))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(1, report.apiFindings.size)
        assertEquals(
            FusionCoreApiFindingType.TYPE_NOT_FOUND_IN_SCANNED_ASSEMBLY,
            report.apiFindings.single().type
        )
    }

    @Test
    fun missingMethodIsReportedOnKnownDeclaringType() {
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(type("BepInEx.Logger", methods = listOf("LogInfo")))
        ))
        val plugins = listOf(plugin(
            "plugins/SNR/SuperNewRoles.dll",
            refs = emptyList(),
            members = listOf(member("BepInEx.Logger", "BepInEx.Unity.IL2CPP", "LogFatal"))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(1, report.apiFindings.size)
        assertEquals(
            FusionCoreApiFindingType.METHOD_NOT_FOUND_ON_DECLARING_TYPE,
            report.apiFindings.single().type
        )
        assertTrue(report.apiFindings.single().note.contains("継承メンバー"))
    }

    @Test
    fun methodAndTypePresentWithMatchingSignatureDoesNotProduceApiFinding() {
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(AssemblyTypeDefinitionEvidence(
                fullName = "BepInEx.Logger",
                methodNames = listOf("LogInfo"),
                fieldNames = emptyList(),
                methods = listOf(AssemblyMethodDefinitionEvidence("LogInfo", "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=void;parameters=]", true))
            ))
        ))
        val plugins = listOf(plugin(
            "plugins/SNR/SuperNewRoles.dll",
            refs = emptyList(),
            typeRefs = listOf(typeRef("BepInEx.Logger", "BepInEx.Unity.IL2CPP")),
            members = listOf(member(
                "BepInEx.Logger",
                "BepInEx.Unity.IL2CPP",
                "LogInfo",
                signature = "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=void;parameters=]"
            ))
        ))

        val report = analyze(runtime, plugins)

        assertTrue(report.apiFindings.isEmpty())
    }

    @Test
    fun methodSignatureMismatchIsReportedWhenSameNameExistsWithDifferentOverload() {
        val runtimeMethod = AssemblyMethodDefinitionEvidence(
            name = "Transform",
            normalizedSignature = "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=string;parameters=i4]",
            externallyVisible = true
        )
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(AssemblyTypeDefinitionEvidence(
                fullName = "BepInEx.Api",
                methodNames = listOf("Transform"),
                fieldNames = emptyList(),
                methods = listOf(runtimeMethod)
            ))
        ))
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = emptyList(),
            members = listOf(member(
                "BepInEx.Api",
                "BepInEx.Unity.IL2CPP",
                "Transform",
                signature = "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=string;parameters=string]"
            ))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(FusionCoreApiFindingType.METHOD_SIGNATURE_MISMATCH, report.apiFindings.single().type)
        assertTrue(report.apiFindings.single().requestedSignature!!.contains("parameters=string"))
    }

    @Test
    fun matchingOverloadIsAcceptedWhenOtherOverloadAlsoExists() {
        val runtimeMethods = listOf(
            AssemblyMethodDefinitionEvidence(
                "Transform",
                "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=string;parameters=i4]",
                true
            ),
            AssemblyMethodDefinitionEvidence(
                "Transform",
                "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=string;parameters=string]",
                true
            )
        )
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(AssemblyTypeDefinitionEvidence(
                "BepInEx.Api",
                listOf("Transform"),
                emptyList(),
                methods = runtimeMethods
            ))
        ))
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = emptyList(),
            members = listOf(member(
                "BepInEx.Api",
                "BepInEx.Unity.IL2CPP",
                "Transform",
                signature = "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=string;parameters=string]"
            ))
        ))

        val report = analyze(runtime, plugins)

        assertTrue(report.apiFindings.isEmpty())
    }

    @Test
    fun unsupportedReferenceSignatureIsReportedAsUnknown() {
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(AssemblyTypeDefinitionEvidence(
                "BepInEx.Api",
                listOf("Transform"),
                emptyList(),
                methods = listOf(AssemblyMethodDefinitionEvidence("Transform", "known", true))
            ))
        ))
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = emptyList(),
            members = listOf(member("BepInEx.Api", "BepInEx.Unity.IL2CPP", "Transform"))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(FusionCoreApiFindingType.MEMBER_SIGNATURE_UNKNOWN, report.apiFindings.single().type)
        assertTrue(report.apiFindings.single().note.contains("デコードできませんでした"))
    }

    @Test
    fun unsupportedTargetDefinitionSignatureIsReportedAsUnknown() {
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(AssemblyTypeDefinitionEvidence(
                "BepInEx.Api",
                listOf("Transform"),
                emptyList(),
                methods = listOf(AssemblyMethodDefinitionEvidence("Transform", null, true))
            ))
        ))
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = emptyList(),
            members = listOf(member(
                "BepInEx.Api",
                "BepInEx.Unity.IL2CPP",
                "Transform",
                signature = "requested-signature"
            ))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(FusionCoreApiFindingType.MEMBER_SIGNATURE_UNKNOWN, report.apiFindings.single().type)
        assertTrue(report.apiFindings.single().note.contains("オーバーロード署名"))
    }

    @Test
    fun fieldSignatureMismatchIsReported() {
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(AssemblyTypeDefinitionEvidence(
                "BepInEx.Api",
                emptyList(),
                listOf("Value"),
                fields = listOf(AssemblyFieldDefinitionEvidence("Value", "field:i4", true))
            ))
        ))
        val plugins = listOf(plugin(
            "plugins/Example/Example.dll",
            refs = emptyList(),
            members = listOf(member(
                "BepInEx.Api",
                "BepInEx.Unity.IL2CPP",
                "Value",
                kind = AssemblyMemberKind.FIELD,
                signature = "field:string"
            ))
        ))

        val report = analyze(runtime, plugins)

        assertEquals(FusionCoreApiFindingType.FIELD_SIGNATURE_MISMATCH, report.apiFindings.single().type)
    }

    @Test
    fun truncatedRuntimeApiSurfaceDoesNotProduceFalseMissingTypeFinding() {
        val runtime = listOf(
            FusionCoreAssemblyIdentity(
                name = "BepInEx.Unity.IL2CPP",
                version = "6.0.0.0",
                relativePath = "core/BepInEx.Unity.IL2CPP.dll",
                isPlugin = false,
                typeDefinitions = emptyList(),
                apiSurfaceComplete = false
            )
        )
        val plugins = listOf(plugin(
            "plugins/SNR/SuperNewRoles.dll",
            refs = emptyList(),
            typeRefs = listOf(typeRef("BepInEx.MissingType", "BepInEx.Unity.IL2CPP"))
        ))

        val report = analyze(runtime, plugins)

        assertTrue(report.apiFindings.isEmpty())
    }

    @Test
    fun dependencyFindingCollectionStopsAtLimitAndMarksReportTruncated() {
        val references = (1..2_500).map { index ->
            reference("MissingDependency" + index, "1.0.0.0")
        }
        val plugins = listOf(plugin(
            "plugins/ManyReferences/ManyReferences.dll",
            refs = references
        ))

        val report = analyze(emptyList(), plugins)

        assertEquals(2_000, report.findings.size)
        assertTrue(report.scanTruncated)
    }

    @Test
    fun apiFindingCollectionStopsAtLimitAndMarksReportTruncated() {
        val runtime = listOf(identity(
            "BepInEx.Unity.IL2CPP",
            "6.0.0.0",
            "core/BepInEx.Unity.IL2CPP.dll",
            types = listOf(type("BepInEx.Api"))
        ))
        val members = (1..2_500).map { index ->
            member("BepInEx.Api", "BepInEx.Unity.IL2CPP", "MissingMethod" + index)
        }
        val plugins = listOf(plugin(
            "plugins/ManyReferences/ManyReferences.dll",
            refs = emptyList(),
            members = members
        ))

        val report = analyze(runtime, plugins)

        assertEquals(2_000, report.apiFindings.size)
        assertTrue(report.scanTruncated)
    }

    private fun analyze(
        runtime: List<FusionCoreAssemblyIdentity>,
        plugins: List<FusionCorePluginAssembly>
    ) = FusionCoreAssemblyCompatibilityAnalyzer.analyze(
        runtimeAssemblies = runtime,
        pluginAssemblies = plugins,
        runtimeDllsSeen = runtime.size,
        pluginDllsSeen = plugins.size,
        uninspectedFiles = emptyList(),
        searchedFolders = listOf("BepInEx/core", "BepInEx/interop", "BepInEx/plugins"),
        scanTruncated = false,
        scannedAt = 1L
    )

    private fun identity(
        name: String,
        version: String,
        path: String,
        types: List<AssemblyTypeDefinitionEvidence> = emptyList()
    ) = FusionCoreAssemblyIdentity(
        name, version, path, isPlugin = false, typeDefinitions = types
    )

    private fun type(name: String, methods: List<String> = emptyList(), fields: List<String> = emptyList()) =
        AssemblyTypeDefinitionEvidence(name, methods, fields)

    private fun typeRef(name: String, assembly: String) =
        AssemblyTypeReferenceEvidence(name, assembly)

    private fun member(
        type: String,
        assembly: String,
        name: String,
        kind: AssemblyMemberKind = AssemblyMemberKind.METHOD,
        signature: String? = null
    ) = AssemblyMemberReferenceEvidence(
        type, assembly, name, kind, normalizedSignature = signature
    )

    private fun plugin(
        path: String,
        name: String = path.substringAfterLast('/').substringBeforeLast('.'),
        version: String = "1.0.0.0",
        refs: List<AssemblyReferenceEvidence>,
        typeRefs: List<AssemblyTypeReferenceEvidence> = emptyList(),
        members: List<AssemblyMemberReferenceEvidence> = emptyList(),
        types: List<AssemblyTypeDefinitionEvidence> = emptyList()
    ) = FusionCorePluginAssembly(
        fileName = path.substringAfterLast('/'),
        relativePath = path,
        assemblyName = name,
        assemblyVersion = version,
        references = refs,
        metadataParsed = true,
        typeReferences = typeRefs,
        memberReferences = members,
        typeDefinitions = types
    )

    private fun reference(name: String, version: String) =
        AssemblyReferenceEvidence(
            name = name,
            version = version,
            culture = "neutral",
            publicKeyOrToken = null,
            flags = 0L
        )
}
