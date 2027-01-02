package jp.androidmodmanager.data

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedAssemblyMetadataInspectorTest {
    @Test
    fun readsRealAssemblyReferenceRowsAndTargetFrameworkAttribute() {
        val evidence = ManagedAssemblyMetadataInspector.inspect(buildManagedPe())

        assertTrue(evidence.metadataParsed)
        assertEquals("SuperNewRoles", evidence.assemblyName)
        assertEquals("1.2.3.4", evidence.assemblyVersion)
        assertEquals(listOf(".NETCoreApp,Version=v6.0"), evidence.targetFrameworkMonikers)
        assertEquals(
            listOf("BepInEx.Unity.IL2CPP", "HarmonyX", "System.Runtime", "BepInEx.Core"),
            evidence.referencedAssemblyNames
        )
        assertEquals(
            listOf("2.0.0.0", "2.5.0.0", "6.0.0.0", "1.0.0.0"),
            evidence.assemblyReferences.map { it.version }
        )
        val fullPublicKey = ByteArray(64) { (it + 1).toByte() }
        val expectedToken = MessageDigest.getInstance("SHA-1").digest(fullPublicKey)
            .takeLast(8).reversed()
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals(expectedToken, evidence.assemblyReferences.first().publicKeyOrToken)
        assertEquals(16, evidence.assemblyReferences.first().publicKeyOrToken?.length)
        assertEquals(null, evidence.assemblyReferences.last().publicKeyOrToken)
        assertTrue(evidence.assemblyReferences.all { it.culture == "neutral" })
        assertTrue(evidence.apiSurfaceComplete)
        assertTrue(evidence.typeReferences.any {
            it.fullName == "Sample.Api.Greeter" && it.assemblyName == "BepInEx.Unity.IL2CPP"
        })
        val greeter = evidence.typeDefinitions.first { it.fullName == "Sample.Api.Greeter" }
        assertEquals("BepInEx.Unity.IL2CPP.BasePlugin", greeter.baseTypeFullName)
        assertEquals("BepInEx.Unity.IL2CPP", greeter.baseTypeAssemblyName)
        assertFalse(greeter.isAbstract)
        assertFalse(greeter.isInterface)
        assertTrue(greeter.isPublic)
        assertTrue(greeter.methods.first { it.name == ".ctor" }.isPublic)
        assertFalse(greeter.methods.first { it.name == ".ctor" }.isStatic)
        assertEquals(listOf("Sample.Api.Greeter"), evidence.bepInPluginAttributedTypeNames)
        assertEquals(
            listOf(BepInPluginAttributeEvidence("Sample.Api.Greeter", "sample.plugin", "Sample Plugin", "1.2.3", true)),
            evidence.bepInPluginAttributes
        )
        assertEquals(setOf(".ctor", "Initialize", "Load"), greeter.methodNames.toSet())
        val load = greeter.methods.first { it.name == "Load" }
        assertTrue(load.isPublic)
        assertFalse(load.isStatic)
        assertFalse(load.isAbstract)
        assertTrue(load.isVirtual)
        assertFalse(load.isNewSlot)
        assertEquals(
            "method[cc=0;generic=0;hasThis=true;explicitThis=false;sentinel=false;return=void;parameters=]",
            load.normalizedSignature
        )
        assertEquals(
            listOf(".ctor", ".ctor", "Initialize", "MissingMethod", ".ctor"),
            evidence.memberReferences.map { it.memberName }
        )
        assertTrue(evidence.memberReferences.all {
            it.declaringType == "Sample.Api.Greeter" ||
                it.declaringType == "System.Runtime.Versioning.TargetFrameworkAttribute" ||
                it.declaringType == "BepInEx.BepInPlugin"
        })
        val voidNoArgs = "method[cc=0;generic=0;hasThis=false;explicitThis=false;sentinel=false;return=void;parameters=]"
        assertTrue(evidence.memberReferences.all { it.normalizedSignature == voidNoArgs })
        assertTrue(greeter.methods.filter { it.name != "Load" }.all {
            it.normalizedSignature == voidNoArgs && it.externallyVisible
        })
        assertTrue(greeter.methods.all { it.externallyVisible })
        assertTrue(evidence.memberReferences.all { it.signatureFingerprint?.length == 64 })
    }

    @Test
    fun readsPInvokeMethodAttributesWithoutExecutingTheAssembly() {
        val evidence = ManagedAssemblyMetadataInspector.inspect(buildManagedPe(pinvokeMethod = true))

        assertTrue(evidence.metadataParsed)
        assertEquals(1, evidence.pinvokeMethodCount)
    }

    @Test
    fun stringFallbackIsExplicitlyNotTreatedAsAssemblyMetadata() {
        val bytes = ("metadata .NETCoreApp,Version=v6.0 " +
            "BepInEx.Unity.IL2CPP HarmonyX MonoMod.RuntimeDetour")
            .toByteArray(Charsets.UTF_8)
        val evidence = ManagedAssemblyMetadataInspector.inspect(bytes)

        assertFalse(evidence.metadataParsed)
        assertEquals(listOf(".NETCoreApp,Version=v6.0"), evidence.targetFrameworkMonikers)
        assertEquals(
            listOf("BepInEx.Unity.IL2CPP", "HarmonyX", "MonoMod.RuntimeDetour"),
            evidence.referencedAssemblyNames
        )
        assertTrue(evidence.assemblyReferences.isEmpty())
        assertTrue(evidence.diagnostics.isNotEmpty())
    }

    @Test
    fun returnsEmptyEvidenceWhenNoKnownMetadataStringsExist() {
        val evidence = ManagedAssemblyMetadataInspector.inspect("ordinary data".toByteArray())
        assertTrue(evidence.targetFrameworkMonikers.isEmpty())
        assertTrue(evidence.referencedAssemblyNames.isEmpty())
        assertFalse(evidence.metadataParsed)
    }

    @Test
    fun handlesEmptyInput() {
        val evidence = ManagedAssemblyMetadataInspector.inspect(ByteArray(0))
        assertTrue(evidence.targetFrameworkMonikers.isEmpty())
        assertTrue(evidence.referencedAssemblyNames.isEmpty())
        assertFalse(evidence.metadataParsed)
    }

    @Test
    fun malformedManagedPeDoesNotCrashOrClaimParsedMetadata() {
        val bytes = ByteArray(512)
        bytes[0] = 0x4d
        bytes[1] = 0x5a
        val evidence = ManagedAssemblyMetadataInspector.inspect(bytes)
        assertFalse(evidence.metadataParsed)
        assertTrue(evidence.assemblyReferences.isEmpty())
    }

    private fun buildManagedPe(pinvokeMethod: Boolean = false): ByteArray {
        val strings = ByteArrayOutputStream().apply { write(0) }
        fun addString(value: String): Int {
            val index = strings.size()
            strings.write(value.toByteArray(StandardCharsets.UTF_8))
            strings.write(0)
            return index
        }

        val moduleName = addString("SuperNewRoles.dll")
        val typeName = addString("TargetFrameworkAttribute")
        val typeNamespace = addString("System.Runtime.Versioning")
        val constructorName = addString(".ctor")
        val assemblyName = addString("SuperNewRoles")
        val bepinexName = addString("BepInEx.Unity.IL2CPP")
        val bepInPluginTypeName = addString("BepInPlugin")
        val bepInPluginNamespace = addString("BepInEx")
        val basePluginTypeName = addString("BasePlugin")
        val bepInExUnityNamespace = addString("BepInEx.Unity.IL2CPP")
        val bepInExCoreName = addString("BepInEx.Core")
        val harmonyName = addString("HarmonyX")
        val systemRuntimeName = addString("System.Runtime")
        val greeterName = addString("Greeter")
        val sampleNamespace = addString("Sample.Api")
        val moduleTypeName = addString("<Module>")
        val greeterCtorName = addString(".ctor")
        val initializeName = addString("Initialize")
        val missingMethodName = addString("MissingMethod")
        val loadMethodName = addString("Load")

        val targetFramework = ".NETCoreApp,Version=v6.0".toByteArray(StandardCharsets.UTF_8)
        val attributeBlob = ByteArrayOutputStream().apply {
            write(1)
            write(0)
            writeCompressed(targetFramework.size)
            write(targetFramework)
            write(0)
            write(0)
        }.toByteArray()
        val blobs = ByteArrayOutputStream().apply { write(0) }
        val targetFrameworkBlobIndex = blobs.size()
        blobs.writeCompressed(attributeBlob.size)
        blobs.write(attributeBlob)
        val fullPublicKey = ByteArray(64) { (it + 1).toByte() }
        val publicKeyBlobIndex = blobs.size()
        blobs.writeCompressed(fullPublicKey.size)
        blobs.write(fullPublicKey)
        val methodSignature = byteArrayOf(0x00, 0x00, 0x01)
        val methodSignatureIndex = blobs.size()
        blobs.writeCompressed(methodSignature.size)
        blobs.write(methodSignature)
        val loadMethodSignature = byteArrayOf(0x20, 0x00, 0x01)
        val loadMethodSignatureIndex = blobs.size()
        blobs.writeCompressed(loadMethodSignature.size)
        blobs.write(loadMethodSignature)
        val pluginAttributeBlob = ByteArrayOutputStream().apply {
            writeU16(1) // CustomAttribute prolog
            writeSerString("sample.plugin")
            writeSerString("Sample Plugin")
            writeSerString("1.2.3")
            writeU16(0) // Named argument count
        }.toByteArray()
        val pluginAttributeBlobIndex = blobs.size()
        blobs.writeCompressed(pluginAttributeBlob.size)
        blobs.write(pluginAttributeBlob)

        val tables = ByteArrayOutputStream().apply {
            writeU32(0) // Reserved
            write(2)    // Major version
            write(0)    // Minor version
            write(0)    // HeapSizes: all indexes are 2 bytes
            write(1)    // Reserved byte
            var validMask = 0L
            listOf(0, 1, 2, 6, 10, 12, 32, 35).forEach { validMask = validMask or (1L shl it) }
            writeU64(validMask)
            writeU64(0) // Sorted mask
            writeU32(1) // Module
            writeU32(4) // TypeRef
            writeU32(2) // TypeDef
            writeU32(3) // MethodDef
            writeU32(5) // MemberRef
            writeU32(2) // CustomAttribute
            writeU32(1) // Assembly
            writeU32(4) // AssemblyRef

            // Module row
            writeU16(0)
            writeU16(moduleName)
            writeU16(0)
            writeU16(0)
            writeU16(0)

            // TypeRef row: System.Runtime.Versioning.TargetFrameworkAttribute
            writeU16((3 shl 2) or 2)
            writeU16(typeName)
            writeU16(typeNamespace)
            // TypeRef row: Sample.Api.Greeter from AssemblyRef row 1 (BepInEx Unity IL2CPP)
            writeU16((1 shl 2) or 2)
            writeU16(greeterName)
            writeU16(sampleNamespace)
            // TypeRef row: BepInEx.Unity.IL2CPP.BasePlugin
            writeU16((1 shl 2) or 2)
            writeU16(basePluginTypeName)
            writeU16(bepInExUnityNamespace)
            // TypeRef row: BepInEx.BepInPlugin from AssemblyRef row 4 (BepInEx.Core)
            writeU16((4 shl 2) or 2)
            writeU16(bepInPluginTypeName)
            writeU16(bepInPluginNamespace)

            // TypeDef rows: <Module> and Sample.Api.Greeter
            writeU32(0)
            writeU16(moduleTypeName)
            writeU16(0)
            writeU16(0)
            writeU16(1)
            writeU16(1)
            writeU32(0x00000001)
            writeU16(greeterName)
            writeU16(sampleNamespace)
            writeU16((3 shl 2) or 1) // Extends TypeRef row 3: BepInEx BasePlugin
            writeU16(1)
            writeU16(1)

            // MethodDef rows for Sample.Api.Greeter
            writeMethodDef(greeterCtorName, methodSignatureIndex, if (pinvokeMethod) 0x2006 else 0x0006)
            writeMethodDef(initializeName, methodSignatureIndex)
            writeMethodDef(loadMethodName, loadMethodSignatureIndex, 0x00c6) // public virtual override, not newslot

            // MemberRef rows: TFA::.ctor, Greeter::.ctor, Greeter.Initialize, Greeter.MissingMethod
            writeU16((1 shl 3) or 1)
            writeU16(constructorName)
            writeU16(methodSignatureIndex)
            repeat(3) { index ->
                writeU16((2 shl 3) or 1)
                writeU16(listOf(greeterCtorName, initializeName, missingMethodName)[index])
                writeU16(methodSignatureIndex)
            }
            // MemberRef row 5: BepInPlugin::.ctor
            writeU16((4 shl 3) or 1)
            writeU16(constructorName)
            writeU16(methodSignatureIndex)

            // CustomAttribute row: assembly-level TargetFrameworkAttribute
            writeU16((1 shl 5) or 14)
            writeU16((1 shl 3) or 3)
            writeU16(targetFrameworkBlobIndex)
            // CustomAttribute row: BepInPlugin attribute applied to TypeDef row 2 (Greeter)
            writeU16((2 shl 5) or 3)
            writeU16((5 shl 3) or 3)
            writeU16(pluginAttributeBlobIndex)

            // Assembly row: SuperNewRoles, Version=1.2.3.4
            writeU32(0x8004)
            writeU16(1)
            writeU16(2)
            writeU16(3)
            writeU16(4)
            writeU32(0)
            writeU16(0)
            writeU16(assemblyName)
            writeU16(0)

            // AssemblyRef rows: actual name, version and public-key metadata
            writeAssemblyRef(2, 0, 0, 0, bepinexName, flags = 1, keyBlobIndex = publicKeyBlobIndex)
            writeAssemblyRef(2, 5, 0, 0, harmonyName)
            writeAssemblyRef(6, 0, 0, 0, systemRuntimeName)
            writeAssemblyRef(1, 0, 0, 0, bepInExCoreName)
        }.toByteArray()

        val guidHeap = ByteArray(16)
        val metadata = buildMetadataRoot(
            listOf(
                "#~" to tables,
                "#Strings" to strings.toByteArray(),
                "#Blob" to blobs.toByteArray(),
                "#GUID" to guidHeap
            )
        )

        val image = ByteArray(0x200 + 0x4000)
        putU16(image, 0, 0x5a4d)
        putU32(image, 0x3c, 0x80)
        putU32(image, 0x80, 0x00004550)
        putU16(image, 0x84, 0x014c)
        putU16(image, 0x86, 1)
        putU16(image, 0x94, 224)

        val optional = 0x98
        putU16(image, optional, 0x10b)
        putU32(image, optional + 92, 16)
        val directory = optional + 96
        putU32(image, directory + 14 * 8, 0x2000)
        putU32(image, directory + 14 * 8 + 4, 72)

        val section = optional + 224
        putU32(image, section + 8, 0x4000)
        putU32(image, section + 12, 0x2000)
        putU32(image, section + 16, 0x4000)
        putU32(image, section + 20, 0x200)

        // IMAGE_COR20_HEADER at RVA 0x2000 / file offset 0x200.
        putU32(image, 0x200, 72)
        putU32(image, 0x208, 0x2100)
        putU32(image, 0x20c, metadata.size)
        metadata.copyInto(image, destinationOffset = 0x300)
        return image
    }

    private fun ByteArrayOutputStream.writeMethodDef(
        nameIndex: Int,
        signatureIndex: Int,
        flags: Int = 0x0006
    ) {
        writeU32(0) // RVA
        writeU16(0) // ImplFlags
        writeU16(flags) // MethodAttributes
        writeU16(nameIndex)
        writeU16(signatureIndex)
        writeU16(1) // ParamList
    }

    private fun ByteArrayOutputStream.writeAssemblyRef(
        major: Int,
        minor: Int,
        build: Int,
        revision: Int,
        nameIndex: Int,
        flags: Int = 0,
        keyBlobIndex: Int = 0
    ) {
        writeU16(major)
        writeU16(minor)
        writeU16(build)
        writeU16(revision)
        writeU32(flags)
        writeU16(keyBlobIndex)
        writeU16(nameIndex)
        writeU16(0)
        writeU16(0)
    }

    private fun buildMetadataRoot(streams: List<Pair<String, ByteArray>>): ByteArray {
        val prefix = ByteArrayOutputStream().apply {
            writeU32(0x424a5342)
            writeU16(1)
            writeU16(1)
            writeU32(0)
            val version = "v4.0.30319\u0000".toByteArray(StandardCharsets.US_ASCII)
            writeU32(version.size)
            write(version)
            while (size() % 4 != 0) write(0)
            writeU16(0)
            writeU16(streams.size)
        }.toByteArray()

        fun aligned4(value: Int) = (value + 3) and -4
        val headerBytes = streams.sumOf { (name, _) -> 8 + aligned4(name.length + 1) }
        var dataOffset = prefix.size + headerBytes
        val headers = ByteArrayOutputStream()
        streams.forEach { (name, data) ->
            headers.writeU32(dataOffset)
            headers.writeU32(data.size)
            headers.write(name.toByteArray(StandardCharsets.US_ASCII))
            headers.write(0)
            while (headers.size() % 4 != 0) headers.write(0)
            dataOffset += aligned4(data.size)
        }
        return ByteArrayOutputStream().apply {
            write(prefix)
            write(headers.toByteArray())
            streams.forEach {
                write(it.second)
                while (size() % 4 != 0) write(0)
            }
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeSerString(value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        writeCompressed(bytes.size)
        write(bytes)
    }

    private fun ByteArrayOutputStream.writeCompressed(value: Int) {
        require(value in 0..0x7f)
        write(value)
    }

    private fun ByteArrayOutputStream.writeU16(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }

    private fun ByteArrayOutputStream.writeU32(value: Int) {
        repeat(4) { shift -> write((value ushr (shift * 8)) and 0xff) }
    }

    private fun ByteArrayOutputStream.writeU64(value: Long) {
        repeat(8) { shift -> write(((value ushr (shift * 8)) and 0xff).toInt()) }
    }

    private fun putU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = value.toByte()
        target[offset + 1] = (value ushr 8).toByte()
    }

    private fun putU32(target: ByteArray, offset: Int, value: Int) {
        repeat(4) { shift ->
            target[offset + shift] = (value ushr (shift * 8)).toByte()
        }
    }
}
