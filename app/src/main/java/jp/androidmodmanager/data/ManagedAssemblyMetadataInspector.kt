package jp.androidmodmanager.data

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

data class AssemblyReferenceEvidence(
    val name: String,
    val version: String,
    val culture: String,
    val publicKeyOrToken: String?,
    val flags: Long
)

data class AssemblyTypeReferenceEvidence(
    val fullName: String,
    val assemblyName: String?
)

enum class AssemblyMemberKind { METHOD, FIELD }

data class AssemblyMemberReferenceEvidence(
    val declaringType: String,
    val assemblyName: String?,
    val memberName: String,
    val kind: AssemblyMemberKind,
    val normalizedSignature: String? = null,
    val signatureFingerprint: String? = null
)

data class AssemblyMethodDefinitionEvidence(
    val name: String,
    val normalizedSignature: String?,
    val externallyVisible: Boolean,
    val isPublic: Boolean = false,
    val isStatic: Boolean = false,
    val isAbstract: Boolean = false,
    val isVirtual: Boolean = false,
    val isNewSlot: Boolean = false
)

data class AssemblyFieldDefinitionEvidence(
    val name: String,
    val normalizedSignature: String?,
    val externallyVisible: Boolean
)

data class AssemblyTypeDefinitionEvidence(
    val fullName: String,
    val methodNames: List<String>,
    val fieldNames: List<String>,
    val methods: List<AssemblyMethodDefinitionEvidence> = emptyList(),
    val fields: List<AssemblyFieldDefinitionEvidence> = emptyList(),
    val baseTypeFullName: String? = null,
    val baseTypeAssemblyName: String? = null,
    val isAbstract: Boolean = false,
    val isInterface: Boolean = false,
    val baseTypeIsUnknown: Boolean = false,
    val isPublic: Boolean = false
)

data class BepInPluginAttributeEvidence(
    val typeFullName: String,
    val guid: String?,
    val name: String?,
    val version: String?,
    val argumentsDecoded: Boolean
)

data class BepInProcessAttributeEvidence(
    val typeFullName: String,
    val processName: String?,
    val argumentsDecoded: Boolean
)

data class ManagedAssemblyMetadataEvidence(
    val targetFrameworkMonikers: List<String>,
    val referencedAssemblyNames: List<String>,
    val assemblyReferences: List<AssemblyReferenceEvidence> = emptyList(),
    val assemblyName: String? = null,
    val assemblyVersion: String? = null,
    val metadataParsed: Boolean = false,
    val diagnostics: List<String> = emptyList(),
    val typeReferences: List<AssemblyTypeReferenceEvidence> = emptyList(),
    val memberReferences: List<AssemblyMemberReferenceEvidence> = emptyList(),
    val typeDefinitions: List<AssemblyTypeDefinitionEvidence> = emptyList(),
    val apiSurfaceComplete: Boolean = false,
    val pinvokeMethodCount: Int? = null,
    val bepInPluginAttributedTypeNames: List<String> = emptyList(),
    val bepInPluginAttributes: List<BepInPluginAttributeEvidence> = emptyList(),
    val bepInProcessAttributes: List<BepInProcessAttributeEvidence> = emptyList()
)

/**
 * Reads ECMA-335 assembly metadata without loading or executing the inspected DLL.
 *
 * Phase 21 reads the PE section map, CLR metadata root, #~/#- tables, #Strings and
 * #Blob heaps. Assembly references are taken from the AssemblyRef table, not inferred
 * from arbitrary byte strings. TargetFrameworkAttribute is resolved through the
 * CustomAttribute / MemberRef / TypeRef tables.
 *
 * If the file is not a complete managed PE in the bounded input window, a conservative
 * string-only fallback is retained and explicitly marked as unverified evidence.
 */
object ManagedAssemblyMetadataInspector {
    private val targetFrameworkPattern = Regex(
        """(?i)^\.NET(?:CoreApp|Standard|Framework),Version=v\d+(?:\.\d+){1,3}(?:,.*)?$"""
    )

    private val knownAssemblyNames = listOf(
        "BepInEx.Core",
        "BepInEx.Unity.IL2CPP",
        "BepInEx.Unity.Common",
        "0Harmony",
        "HarmonyX",
        "Il2CppInterop.Runtime",
        "Il2CppInterop.HarmonySupport",
        "MonoMod.RuntimeDetour",
        "MonoMod.Utils"
    )

    private data class StreamInfo(val offset: Int, val size: Int)
    private data class CodedIndex(val tagBits: Int, val tables: IntArray)
    private data class Section(
        val virtualAddress: Long,
        val virtualSize: Long,
        val rawPointer: Long,
        val rawSize: Long
    )

    private val codedIndexes = mapOf(
        "ResolutionScope" to CodedIndex(2, intArrayOf(0, 26, 35, 1)),
        "TypeDefOrRef" to CodedIndex(2, intArrayOf(2, 1, 27)),
        "MemberRefParent" to CodedIndex(3, intArrayOf(2, 1, 26, 6, 27)),
        "HasConstant" to CodedIndex(2, intArrayOf(4, 8, 23)),
        "HasCustomAttribute" to CodedIndex(
            5,
            intArrayOf(6, 4, 1, 2, 8, 9, 10, 0, 14, 23, 20, 17, 26, 27, 32, 35, 38, 39, 40, 42, 44, 43)
        ),
        "CustomAttributeType" to CodedIndex(3, intArrayOf(6, 10)),
        "HasFieldMarshal" to CodedIndex(1, intArrayOf(4, 8)),
        "HasDeclSecurity" to CodedIndex(2, intArrayOf(2, 6, 32)),
        "HasSemantics" to CodedIndex(1, intArrayOf(20, 23)),
        "MethodDefOrRef" to CodedIndex(1, intArrayOf(6, 10)),
        "MemberForwarded" to CodedIndex(1, intArrayOf(4, 6))
    )

    // ECMA-335 tables 0..35. These schemas are needed to locate AssemblyRef in
    // the variable-length metadata table stream.
    private val tableSchemas: List<List<String>> = listOf(
        listOf("u2", "str", "guid", "guid", "guid"),                         // 0 Module
        listOf("coded:ResolutionScope", "str", "str"),                      // 1 TypeRef
        listOf("u4", "str", "str", "coded:TypeDefOrRef", "table:4", "table:6"), // 2 TypeDef
        listOf("table:4"),                                                    // 3 FieldPtr
        listOf("u2", "str", "blob"),                                         // 4 Field
        listOf("table:6"),                                                    // 5 MethodPtr
        listOf("u4", "u2", "u2", "str", "blob", "table:8"),                   // 6 MethodDef
        listOf("table:8"),                                                    // 7 ParamPtr
        listOf("u2", "u2", "str"),                                           // 8 Param
        listOf("table:2", "coded:TypeDefOrRef"),                             // 9 InterfaceImpl
        listOf("coded:MemberRefParent", "str", "blob"),                      // 10 MemberRef
        listOf("u2", "coded:HasConstant", "blob"),                           // 11 Constant
        listOf("coded:HasCustomAttribute", "coded:CustomAttributeType", "blob"), // 12 CustomAttribute
        listOf("coded:HasFieldMarshal", "blob"),                             // 13 FieldMarshal
        listOf("u2", "coded:HasDeclSecurity", "blob"),                       // 14 DeclSecurity
        listOf("u2", "u4", "table:2"),                                       // 15 ClassLayout
        listOf("u4", "table:4"),                                              // 16 FieldLayout
        listOf("blob"),                                                       // 17 StandAloneSig
        listOf("table:2", "table:20"),                                       // 18 EventMap
        listOf("table:20"),                                                   // 19 EventPtr
        listOf("u2", "str", "coded:TypeDefOrRef"),                           // 20 Event
        listOf("table:2", "table:23"),                                       // 21 PropertyMap
        listOf("table:23"),                                                   // 22 PropertyPtr
        listOf("u2", "str", "blob"),                                         // 23 Property
        listOf("u2", "table:6", "coded:HasSemantics"),                       // 24 MethodSemantics
        listOf("table:2", "coded:MethodDefOrRef", "coded:MethodDefOrRef"),   // 25 MethodImpl
        listOf("str"),                                                        // 26 ModuleRef
        listOf("blob"),                                                       // 27 TypeSpec
        listOf("u2", "coded:MemberForwarded", "str", "table:26"),            // 28 ImplMap
        listOf("u4", "table:4"),                                              // 29 FieldRVA
        listOf("u4", "u4"),                                                   // 30 ENCLog
        listOf("u4"),                                                         // 31 ENCMap
        listOf("u4", "u2", "u2", "u2", "u2", "u4", "blob", "str", "str"),    // 32 Assembly
        listOf("u4"),                                                         // 33 AssemblyProcessor
        listOf("u4", "u4", "u4"),                                             // 34 AssemblyOS
        listOf("u2", "u2", "u2", "u2", "u4", "blob", "str", "str", "blob")   // 35 AssemblyRef
    )

    fun inspect(bytes: ByteArray): ManagedAssemblyMetadataEvidence {
        if (bytes.isEmpty()) return emptyEvidence("入力が空です。")

        val parsed = runCatching { parseManagedPe(bytes) }.getOrNull()
        if (parsed != null) return parsed

        val searchable = String(bytes, StandardCharsets.ISO_8859_1)
        val frameworks = Regex(
            """(?i)\.NET(?:CoreApp|Standard|Framework),Version=v\d+(?:\.\d+){1,3}"""
        ).findAll(searchable).map { it.value }.distinct().take(MAX_FRAMEWORKS).toList()
        val references = knownAssemblyNames.filter { searchable.contains(it, ignoreCase = true) }
        val diagnostics = if (u16(bytes, 0) == 0x5A4D) {
            listOf("PE/CLRメタデータを最後まで解析できませんでした。検出した文字列は未検証の手掛かりです。")
        } else {
            listOf("完全なmanaged PEメタデータではありません。検出した文字列は未検証の手掛かりです。")
        }
        return ManagedAssemblyMetadataEvidence(
            targetFrameworkMonikers = frameworks,
            referencedAssemblyNames = references,
            metadataParsed = false,
            diagnostics = diagnostics
        )
    }

    private fun parseManagedPe(bytes: ByteArray): ManagedAssemblyMetadataEvidence? {
        if (u16(bytes, 0) != 0x5A4D) return null
        val peOffset = u32(bytes, 0x3c)?.toIntChecked() ?: return null
        if (u32(bytes, peOffset) != 0x00004550L) return null

        val sectionCount = u16(bytes, peOffset + 6) ?: return null
        val optionalSize = u16(bytes, peOffset + 20) ?: return null
        if (sectionCount !in 1..96) return null
        val optionalOffset = peOffset + 24
        val magic = u16(bytes, optionalOffset) ?: return null
        val directoryBase = when (magic) {
            0x10b -> 96
            0x20b -> 112
            else -> return null
        }
        val directoryCountOffset = if (magic == 0x10b) 92 else 108
        val directoryCount = u32(bytes, optionalOffset + directoryCountOffset) ?: return null
        if (directoryCount <= 14 || optionalSize < directoryBase + 15 * 8) return null

        val cliRva = u32(bytes, optionalOffset + directoryBase + 14 * 8) ?: return null
        if (cliRva == 0L) return null
        val sectionTable = optionalOffset + optionalSize
        val sections = ArrayList<Section>(sectionCount)
        repeat(sectionCount) { index ->
            val offset = sectionTable + index * 40
            val virtualSize = u32(bytes, offset + 8) ?: return null
            val virtualAddress = u32(bytes, offset + 12) ?: return null
            val rawSize = u32(bytes, offset + 16) ?: return null
            val rawPointer = u32(bytes, offset + 20) ?: return null
            sections += Section(virtualAddress, virtualSize, rawPointer, rawSize)
        }

        fun rvaToOffset(rva: Long): Int? {
            if (rva < 0) return null
            for (section in sections) {
                val extent = maxOf(section.virtualSize, section.rawSize)
                if (rva >= section.virtualAddress && rva - section.virtualAddress < extent) {
                    val delta = rva - section.virtualAddress
                    if (delta >= section.rawSize) return null
                    val fileOffset = section.rawPointer + delta
                    if (fileOffset > Int.MAX_VALUE) return null
                    val result = fileOffset.toInt()
                    if (result < 0 || result >= bytes.size) return null
                    return result
                }
            }
            return null
        }

        val cliDirectorySize = u32(bytes, optionalOffset + directoryBase + (14 * 8) + 4) ?: return null
        if (cliDirectorySize < 72L) return null
        val cliOffset = rvaToOffset(cliRva) ?: return null
        val cliHeaderSize = u32(bytes, cliOffset) ?: return null
        if (cliHeaderSize < 72L || cliHeaderSize > cliDirectorySize) return null
        val metadataRva = u32(bytes, cliOffset + 8) ?: return null
        val metadataSize = u32(bytes, cliOffset + 12)?.toIntChecked() ?: return null
        if (metadataRva == 0L || metadataSize !in 32..MAX_METADATA_BYTES) return null
        val metadataOffset = rvaToOffset(metadataRva) ?: return null
        if (!rangeFits(bytes, metadataOffset, metadataSize)) return null
        if (u32(bytes, metadataOffset) != 0x424a5342L) return null

        val streams = readStreams(bytes, metadataOffset, metadataSize) ?: return null
        val tables = streams["#~"] ?: streams["#-"] ?: return null
        val strings = streams["#Strings"] ?: return null
        val blobs = streams["#Blob"] ?: return null
        val tableLayout = readTableLayout(bytes, metadataOffset, tables) ?: return null

        val targetFrameworkTypes = findTargetFrameworkTypeRefs(
            bytes, strings, tableLayout
        )
        val targetFrameworkConstructors = findTargetFrameworkConstructors(
            bytes, strings, tableLayout, targetFrameworkTypes
        )
        val targetFrameworks = readTargetFrameworkAttributes(
            bytes, blobs, tableLayout, targetFrameworkConstructors
        )

        val assemblyInfo = readAssemblyIdentity(bytes, strings, blobs, tableLayout)
        val references = readAssemblyReferences(bytes, strings, blobs, tableLayout)
        val rawTypeReferences = readTypeReferences(
            bytes, strings, tableLayout, references, assemblyInfo.first
        )
        val rawTypeDefinitions = readTypeDefinitions(
            bytes, strings, blobs, tableLayout, rawTypeReferences, assemblyInfo.first
        )
        val bepInPluginTypeReferenceRows = rawTypeReferences.mapIndexedNotNull { index, type ->
            if (type.fullName == "BepInEx.BepInPlugin" &&
                type.assemblyName.equals("BepInEx.Core", ignoreCase = true)
            ) index + 1 else null
        }.toSet()
        val bepInPluginConstructorRows = findAttributeConstructorRows(
            bytes, strings, tableLayout, bepInPluginTypeReferenceRows
        )
        val bepInPluginAttributes = readBepInPluginAttributes(
            bytes, blobs, tableLayout, bepInPluginConstructorRows, rawTypeDefinitions
        )
        val bepInPluginAttributedTypeNames = bepInPluginAttributes
            .map { it.typeFullName }
            .distinct()
        val bepInProcessTypeReferenceRows = rawTypeReferences.mapIndexedNotNull { index, type ->
            if (type.fullName == "BepInEx.BepInProcess" &&
                type.assemblyName.equals("BepInEx.Core", ignoreCase = true)
            ) index + 1 else null
        }.toSet()
        val bepInProcessConstructorRows = findAttributeConstructorRows(
            bytes, strings, tableLayout, bepInProcessTypeReferenceRows
        )
        val bepInProcessAttributes = readBepInProcessAttributes(
            bytes, blobs, tableLayout, bepInProcessConstructorRows, rawTypeDefinitions
        )
        val memberReferences = readMemberReferences(
            bytes, strings, blobs, tableLayout, rawTypeReferences, rawTypeDefinitions, assemblyInfo.first
        )
        val pinvokeMethodCount = countPInvokeMethodDefinitions(bytes, tableLayout)
        val typeReferences = rawTypeReferences.filter { it.fullName.isNotBlank() }
        val typeDefinitions = rawTypeDefinitions.filter { it.fullName.isNotBlank() }
        val apiSurfaceComplete = tableLayout.rowCounts[1] <= MAX_TYPE_REFERENCES &&
            tableLayout.rowCounts[2] in 1..MAX_TYPE_DEFINITIONS &&
            tableLayout.rowCounts[6] <= MAX_TOTAL_METHOD_DEFINITIONS &&
            tableLayout.rowCounts[4] <= MAX_TOTAL_FIELD_DEFINITIONS &&
            tableLayout.rowCounts[10] <= MAX_MEMBER_REFERENCES &&
            tableLayout.rowCounts[12] <= MAX_CUSTOM_ATTRIBUTE_ROWS &&
            tableLayout.rowCounts[35] <= MAX_ASSEMBLY_REFERENCES &&
            rawTypeReferences.size == tableLayout.rowCounts[1] &&
            rawTypeReferences.all { it.fullName.isNotBlank() } &&
            rawTypeDefinitions.size == tableLayout.rowCounts[2] &&
            typeDefinitions.size == rawTypeDefinitions.size &&
            memberReferences.size == tableLayout.rowCounts[10] &&
            rawTypeDefinitions.sumOf { it.methods.size } == tableLayout.rowCounts[6] &&
            rawTypeDefinitions.sumOf { it.fields.size } == tableLayout.rowCounts[4] &&
            pinvokeMethodCount != null &&
            tableLayout.rowCounts[39] == 0 && tableLayout.rowCounts[41] == 0

        return ManagedAssemblyMetadataEvidence(
            targetFrameworkMonikers = targetFrameworks.distinct().take(MAX_FRAMEWORKS),
            referencedAssemblyNames = references.map { it.name }.distinct(),
            assemblyReferences = references.take(MAX_ASSEMBLY_REFERENCES),
            assemblyName = assemblyInfo.first,
            assemblyVersion = assemblyInfo.second,
            metadataParsed = true,
            diagnostics = buildList {
                if (targetFrameworks.isEmpty()) add("TargetFrameworkAttributeは見つかりませんでした。")
                if (rawTypeReferences.count { it.fullName.isBlank() } > 0) add("TypeRefテーブルの一部を解析できませんでした。")
                if (tableLayout.rowCounts[10] > memberReferences.size) add("MemberRefテーブルの一部または未対応形式を省略しました。")
                if (tableLayout.rowCounts[12] > MAX_CUSTOM_ATTRIBUTE_ROWS) add("CustomAttributeテーブルが安全な上限を超えたため、プラグイン属性の不在判定を省略します。")
                if (rawTypeDefinitions.count { it.fullName.isBlank() } > 0) add("TypeDefテーブルの一部を解析できませんでした。")
                if (!apiSurfaceComplete) add("API定義一覧が安全な解析上限を超えたか、不完全なため、不在判定を省略します。")
                if (pinvokeMethodCount == null) add("P/Invokeメソッドの属性を完全に確認できませんでした。")
            },
            typeReferences = typeReferences.take(MAX_TYPE_REFERENCES),
            memberReferences = memberReferences.take(MAX_MEMBER_REFERENCES),
            typeDefinitions = typeDefinitions.take(MAX_TYPE_DEFINITIONS),
            apiSurfaceComplete = apiSurfaceComplete,
            pinvokeMethodCount = pinvokeMethodCount,
            bepInPluginAttributedTypeNames = bepInPluginAttributedTypeNames,
            bepInPluginAttributes = bepInPluginAttributes,
            bepInProcessAttributes = bepInProcessAttributes
        )
    }

    private fun readStreams(
        bytes: ByteArray,
        root: Int,
        metadataSize: Int
    ): Map<String, StreamInfo>? {
        val versionLength = u32(bytes, root + 12)?.toIntChecked() ?: return null
        if (versionLength !in 1..256) return null
        val versionEnd = root + 16 + versionLength
        if (versionEnd < root || !rangeFits(bytes, root + 16, versionLength)) return null
        var cursor = align4(versionEnd)
        if (!rangeFits(bytes, cursor, 4)) return null
        val streamCount = u16(bytes, cursor + 2) ?: return null
        if (streamCount !in 1..32) return null
        cursor += 4

        val result = linkedMapOf<String, StreamInfo>()
        repeat(streamCount) {
            if (cursor.toLong() + 8 > root.toLong() + metadataSize) return null
            val relativeOffset = u32(bytes, cursor)?.toIntChecked() ?: return null
            val size = u32(bytes, cursor + 4)?.toIntChecked() ?: return null
            if (relativeOffset < 0 || size < 0 || relativeOffset.toLong() + size > metadataSize) return null
            cursor += 8
            val nameStart = cursor
            var nameEnd = nameStart
            val nameLimit = minOf(bytes.size, nameStart + 32)
            while (nameEnd < nameLimit && nameEnd.toLong() < root.toLong() + metadataSize &&
                bytes[nameEnd].toInt() != 0
            ) nameEnd++
            if (nameEnd == nameLimit || nameEnd.toLong() >= root.toLong() + metadataSize) return null
            val name = String(bytes, nameStart, nameEnd - nameStart, StandardCharsets.US_ASCII)
            cursor = align4(nameEnd + 1)
            if (cursor > root + metadataSize || !rangeFits(bytes, cursor, 0)) return null
            if (name.isNotBlank()) result[name] = StreamInfo(root + relativeOffset, size)
        }
        return result
    }

    private data class TableLayout(
        val stream: StreamInfo,
        val rowCounts: IntArray,
        val rowStarts: IntArray,
        val rowSizes: IntArray,
        val heapSizes: Int
    )

    private fun readTableLayout(
        bytes: ByteArray,
        root: Int,
        stream: StreamInfo
    ): TableLayout? {
        val start = stream.offset
        val end = start.toLong() + stream.size
        if (stream.size < 24 || end > bytes.size) return null
        val heapSizes = bytes[start + 6].toInt() and 0xff
        val validMask = u64(bytes, start + 8) ?: return null
        val counts = IntArray(64)
        var cursor = start + 24
        for (table in 0 until 64) {
            if (((validMask ushr table) and 1L) != 0L) {
                if (cursor.toLong() + 4 > end) return null
                val count = u32(bytes, cursor)?.toIntChecked() ?: return null
                if (count > MAX_TABLE_ROWS) return null
                counts[table] = count
                cursor += 4
            }
        }

        val starts = IntArray(64) { -1 }
        val sizes = IntArray(64)
        var dataCursor = cursor.toLong()
        for (table in 0..35) {
            val count = counts[table]
            if (count == 0) continue
            val schema = tableSchemas.getOrNull(table) ?: return null
            val rowSize = rowSize(schema, counts, heapSizes, table) ?: return null
            val bytesForTable = rowSize.toLong() * count
            if (rowSize <= 0 || dataCursor + bytesForTable > end) return null
            starts[table] = dataCursor.toInt()
            sizes[table] = rowSize
            dataCursor += bytesForTable
        }
        return TableLayout(stream, counts, starts, sizes, heapSizes)
    }

    private fun rowSize(schema: List<String>, counts: IntArray, heapSizes: Int, tableId: Int): Int? {
        var total = 0
        for (column in schema) {
            val size = when {
                column == "u2" -> 2
                column == "u4" -> 4
                column == "str" -> heapIndexSize(heapSizes, 0)
                column == "guid" -> heapIndexSize(heapSizes, 1)
                column == "blob" -> heapIndexSize(heapSizes, 2)
                column.startsWith("table:") -> {
                    val schemaTable = column.substringAfter(':').toIntOrNull() ?: return null
                    val actualTable = when {
                        tableId == 2 && schemaTable == 4 && counts[3] > 0 -> 3
                        tableId == 2 && schemaTable == 6 && counts[5] > 0 -> 5
                        else -> schemaTable
                    }
                    tableIndexSize(counts.getOrElse(actualTable) { 0 })
                }
                column.startsWith("coded:") -> codedIndexSize(
                    column.substringAfter(':'), counts
                ) ?: return null
                else -> return null
            }
            total += size
        }
        return total
    }

    private fun heapIndexSize(heapSizes: Int, bit: Int): Int =
        if ((heapSizes and (1 shl bit)) != 0) 4 else 2

    private fun tableIndexSize(rows: Int): Int = if (rows < 65536) 2 else 4

    private fun codedIndexSize(name: String, counts: IntArray): Int? {
        val coded = codedIndexes[name] ?: return null
        val maxRows = coded.tables.maxOfOrNull { counts.getOrElse(it) { 0 } } ?: 0
        val limit = 1 shl (16 - coded.tagBits)
        return if (maxRows < limit) 2 else 4
    }

    private fun findTargetFrameworkTypeRefs(
        bytes: ByteArray,
        strings: StreamInfo,
        layout: TableLayout
    ): Set<Int> {
        val table = 1
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptySet()
        val resolutionWidth = codedIndexSize("ResolutionScope", layout.rowCounts) ?: return emptySet()
        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        val rowSize = layout.rowSizes[table]
        return buildSet {
            repeat(count) { index ->
                val row = start + index * rowSize
                val nameIndex = readIndex(bytes, row + resolutionWidth, stringWidth) ?: return@repeat
                val namespaceIndex = readIndex(bytes, row + resolutionWidth + stringWidth, stringWidth) ?: return@repeat
                val name = readHeapString(bytes, strings, nameIndex)
                val namespace = readHeapString(bytes, strings, namespaceIndex)
                if (name == "TargetFrameworkAttribute" && namespace == "System.Runtime.Versioning") {
                    add(index + 1)
                }
            }
        }
    }

    private fun findTargetFrameworkConstructors(
        bytes: ByteArray,
        strings: StreamInfo,
        layout: TableLayout,
        targetTypeRefs: Set<Int>
    ): Set<Int> {
        if (targetTypeRefs.isEmpty()) return emptySet()
        val table = 10
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptySet()
        val parentWidth = codedIndexSize("MemberRefParent", layout.rowCounts) ?: return emptySet()
        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        val rowSize = layout.rowSizes[table]
        return buildSet {
            repeat(count) { index ->
                val row = start + index * rowSize
                val parent = readIndex(bytes, row, parentWidth) ?: return@repeat
                val tag = parent and 0x7
                val parentRow = parent ushr 3
                val nameIndex = readIndex(bytes, row + parentWidth, stringWidth) ?: return@repeat
                val name = readHeapString(bytes, strings, nameIndex)
                if (tag == 1 && parentRow in targetTypeRefs && name == ".ctor") add(index + 1)
            }
        }
    }

    private fun readTargetFrameworkAttributes(
        bytes: ByteArray,
        blobs: StreamInfo,
        layout: TableLayout,
        constructorRows: Set<Int>
    ): List<String> {
        if (constructorRows.isEmpty()) return emptyList()
        val table = 12
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptyList()
        val parentWidth = codedIndexSize("HasCustomAttribute", layout.rowCounts) ?: return emptyList()
        val typeWidth = codedIndexSize("CustomAttributeType", layout.rowCounts) ?: return emptyList()
        val blobWidth = heapIndexSize(layout.heapSizes, 2)
        val rowSize = layout.rowSizes[table]
        return buildList {
            repeat(count) { index ->
                val row = start + index * rowSize
                val parent = readIndex(bytes, row, parentWidth) ?: return@repeat
                val type = readIndex(bytes, row + parentWidth, typeWidth) ?: return@repeat
                val blobIndex = readIndex(bytes, row + parentWidth + typeWidth, blobWidth) ?: return@repeat
                val parentIsAssembly = (parent and 0x1f) == 14 && (parent ushr 5) == 1
                val constructorIsTargetFramework = (type and 0x7) == 3 &&
                    (type ushr 3) in constructorRows
                if (!parentIsAssembly || !constructorIsTargetFramework) return@repeat
                val value = readHeapBlob(bytes, blobs, blobIndex) ?: return@repeat
                val moniker = decodeTargetFrameworkAttribute(value) ?: return@repeat
                if (targetFrameworkPattern.matches(moniker)) add(moniker)
            }
        }.distinct()
    }

    private fun findAttributeConstructorRows(
        bytes: ByteArray,
        strings: StreamInfo,
        layout: TableLayout,
        targetTypeReferenceRows: Set<Int>
    ): Set<Int> {
        if (targetTypeReferenceRows.isEmpty()) return emptySet()
        val table = 10 // MemberRef
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptySet()
        val parentWidth = codedIndexSize("MemberRefParent", layout.rowCounts) ?: return emptySet()
        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        val rowSize = layout.rowSizes[table]
        return buildSet {
            repeat(minOf(count, MAX_MEMBER_REFERENCES)) { index ->
                val row = start + index * rowSize
                val parent = readIndex(bytes, row, parentWidth) ?: return@repeat
                val nameIndex = readIndex(bytes, row + parentWidth, stringWidth) ?: return@repeat
                val parentIsTargetType = (parent and 0x7) == 1 &&
                    (parent ushr 3) in targetTypeReferenceRows
                val name = readHeapString(bytes, strings, nameIndex)
                if (parentIsTargetType && name == ".ctor") add(index + 1)
            }
        }
    }

    private fun readBepInPluginAttributes(
        bytes: ByteArray,
        blobs: StreamInfo,
        layout: TableLayout,
        constructorMemberReferenceRows: Set<Int>,
        typeDefinitions: List<AssemblyTypeDefinitionEvidence>
    ): List<BepInPluginAttributeEvidence> {
        if (constructorMemberReferenceRows.isEmpty()) return emptyList()
        val table = 12 // CustomAttribute
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptyList()
        val parentWidth = codedIndexSize("HasCustomAttribute", layout.rowCounts) ?: return emptyList()
        val constructorWidth = codedIndexSize("CustomAttributeType", layout.rowCounts) ?: return emptyList()
        val blobWidth = heapIndexSize(layout.heapSizes, 2)
        val rowSize = layout.rowSizes[table]
        return buildList {
            repeat(minOf(count, MAX_CUSTOM_ATTRIBUTE_ROWS)) { index ->
                val row = start + index * rowSize
                val parent = readIndex(bytes, row, parentWidth) ?: return@repeat
                val constructor = readIndex(bytes, row + parentWidth, constructorWidth) ?: return@repeat
                val parentIsTypeDefinition = (parent and 0x1f) == 3
                val parentRow = parent ushr 5
                val constructorIsMemberReference = (constructor and 0x7) == 3
                val constructorRow = constructor ushr 3
                if (!parentIsTypeDefinition || parentRow <= 0 ||
                    !constructorIsMemberReference || constructorRow !in constructorMemberReferenceRows
                ) return@repeat

                val typeName = typeDefinitions.getOrNull(parentRow - 1)?.fullName
                    ?.takeIf(String::isNotBlank) ?: return@repeat
                val valueIndex = readIndex(
                    bytes,
                    row + parentWidth + constructorWidth,
                    blobWidth
                ) ?: return@repeat
                val attributeBlob = readHeapBlob(bytes, blobs, valueIndex)
                val args = attributeBlob?.let(::decodeBepInPluginAttributeArguments)
                add(
                    BepInPluginAttributeEvidence(
                        typeFullName = typeName,
                        guid = args?.getOrNull(0),
                        name = args?.getOrNull(1),
                        version = args?.getOrNull(2),
                        argumentsDecoded = args != null
                    )
                )
            }
        }
    }

    private fun readBepInProcessAttributes(
        bytes: ByteArray,
        blobs: StreamInfo,
        layout: TableLayout,
        constructorMemberReferenceRows: Set<Int>,
        typeDefinitions: List<AssemblyTypeDefinitionEvidence>
    ): List<BepInProcessAttributeEvidence> {
        if (constructorMemberReferenceRows.isEmpty()) return emptyList()
        val table = 12 // CustomAttribute
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptyList()
        val parentWidth = codedIndexSize("HasCustomAttribute", layout.rowCounts) ?: return emptyList()
        val constructorWidth = codedIndexSize("CustomAttributeType", layout.rowCounts) ?: return emptyList()
        val blobWidth = heapIndexSize(layout.heapSizes, 2)
        val rowSize = layout.rowSizes[table]
        return buildList {
            repeat(minOf(count, MAX_CUSTOM_ATTRIBUTE_ROWS)) { index ->
                val row = start + index * rowSize
                val parent = readIndex(bytes, row, parentWidth) ?: return@repeat
                val constructor = readIndex(bytes, row + parentWidth, constructorWidth) ?: return@repeat
                val parentIsTypeDefinition = (parent and 0x1f) == 3
                val parentRow = parent ushr 5
                val constructorIsMemberReference = (constructor and 0x7) == 3
                val constructorRow = constructor ushr 3
                if (!parentIsTypeDefinition || parentRow <= 0 ||
                    !constructorIsMemberReference || constructorRow !in constructorMemberReferenceRows
                ) return@repeat

                val typeName = typeDefinitions.getOrNull(parentRow - 1)?.fullName
                    ?.takeIf(String::isNotBlank) ?: return@repeat
                val valueIndex = readIndex(
                    bytes,
                    row + parentWidth + constructorWidth,
                    blobWidth
                ) ?: return@repeat
                val args = readHeapBlob(bytes, blobs, valueIndex)
                    ?.let(::decodeBepInProcessAttributeArguments)
                add(
                    BepInProcessAttributeEvidence(
                        typeFullName = typeName,
                        processName = args?.first,
                        argumentsDecoded = args != null
                    )
                )
            }
        }
    }

    /**
     * BepInProcess has one serialized string constructor argument and a named-argument count.
     * Truncated blobs and unsupported named values stay Unknown.
     */
    private fun decodeBepInProcessAttributeArguments(blob: ByteArray): Pair<String?, Boolean>? {
        if (blob.size < 2 || u16(blob, 0) != 1) return null
        var cursor = 2
        if (cursor >= blob.size) return null
        val processName: String? = if ((blob[cursor].toInt() and 0xff) == 0xff) {
            cursor++
            null
        } else {
            val decoded = readCompressedUInt(blob, cursor) ?: return null
            val length = decoded.first
            cursor = decoded.second
            if (length !in 0..MAX_PLUGIN_ATTRIBUTE_STRING_BYTES ||
                cursor.toLong() + length > blob.size.toLong()
            ) return null
            String(blob, cursor, length, StandardCharsets.UTF_8).also {
                cursor += length
            }
        }
        val namedArguments = u16(blob, cursor) ?: return null
        cursor += 2
        if (namedArguments != 0 || cursor != blob.size) return null
        return processName to true
    }

    /**
     * BepInPlugin's constructor is (string GUID, string Name, string Version).
     * CustomAttribute blobs use a 0x0001 prolog, three SerString arguments and a
     * 16-bit named-argument count. Unsupported or truncated encodings stay Unknown.
     */
    private fun decodeBepInPluginAttributeArguments(blob: ByteArray): List<String?>? {
        if (blob.size < 2 || u16(blob, 0) != 1) return null
        var cursor = 2

        fun readSerString(): Pair<Boolean, String?> {
            if (cursor >= blob.size) return false to null
            if ((blob[cursor].toInt() and 0xff) == 0xff) {
                cursor++
                return true to null
            }
            val decoded = readCompressedUInt(blob, cursor) ?: return false to null
            val length = decoded.first
            cursor = decoded.second
            if (length !in 0..MAX_PLUGIN_ATTRIBUTE_STRING_BYTES ||
                cursor.toLong() + length > blob.size.toLong()
            ) return false to null
            val value = String(blob, cursor, length, StandardCharsets.UTF_8)
            cursor += length
            return true to value
        }

        val guid = readSerString()
        if (!guid.first) return null
        val name = readSerString()
        if (!name.first) return null
        val version = readSerString()
        if (!version.first) return null
        val namedArguments = u16(blob, cursor) ?: return null
        cursor += 2
        // BepInPlugin currently defines no writable public named properties.
        // Unknown named values are not interpreted as a verified manifest.
        if (namedArguments != 0 || cursor != blob.size) return null
        return listOf(guid.second, name.second, version.second)
    }

    private data class RawTypeReference(
        val name: String,
        val namespace: String,
        val resolutionScope: Int
    )

    private data class ResolvedTypeReference(
        val fullName: String,
        val assemblyName: String?
    )

    private fun readTypeReferences(
        bytes: ByteArray,
        strings: StreamInfo,
        layout: TableLayout,
        assemblyReferences: List<AssemblyReferenceEvidence>,
        ownAssemblyName: String?
    ): List<AssemblyTypeReferenceEvidence> {
        val table = 1
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptyList()
        val scopeWidth = codedIndexSize("ResolutionScope", layout.rowCounts) ?: return emptyList()
        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        val rowSize = layout.rowSizes[table]
        val rows = ArrayList<RawTypeReference>(minOf(count, MAX_TYPE_REFERENCES))
        repeat(minOf(count, MAX_TYPE_REFERENCES)) { index ->
            val row = start + index * rowSize
            val scope = readIndex(bytes, row, scopeWidth) ?: return@repeat
            val nameIndex = readIndex(bytes, row + scopeWidth, stringWidth) ?: return@repeat
            val namespaceIndex = readIndex(bytes, row + scopeWidth + stringWidth, stringWidth) ?: return@repeat
            val name = readHeapString(bytes, strings, nameIndex).take(MAX_NAME_LENGTH)
            if (name.isNotBlank()) {
                rows += RawTypeReference(
                    name = name.take(MAX_NAME_LENGTH),
                    namespace = readHeapString(bytes, strings, namespaceIndex).take(MAX_NAME_LENGTH),
                    resolutionScope = scope
                )
            } else {
                rows += RawTypeReference("", "", scope)
            }
        }

        val resolved = arrayOfNulls<ResolvedTypeReference>(rows.size)
        val resolving = BooleanArray(rows.size)
        fun resolve(index: Int, depth: Int = 0): ResolvedTypeReference? {
            if (index !in rows.indices || depth > MAX_NESTED_TYPE_DEPTH) return null
            resolved[index]?.let { return it }
            if (resolving[index]) return null
            val row = rows[index]
            if (row.name.isBlank()) return null
            resolving[index] = true
            val tag = row.resolutionScope and 0x3
            val scopeRow = row.resolutionScope ushr 2
            val value = when (tag) {
                2 -> {
                    val assemblyName = assemblyReferences.getOrNull(scopeRow - 1)?.name
                    val fullName = if (row.namespace.isBlank()) row.name else "${row.namespace}.${row.name}"
                    ResolvedTypeReference(fullName, assemblyName)
                }
                3 -> {
                    val parent = resolve(scopeRow - 1, depth + 1)
                    parent?.let {
                        ResolvedTypeReference("${it.fullName}+${row.name}", it.assemblyName)
                    }
                }
                0, 1 -> {
                    val fullName = if (row.namespace.isBlank()) row.name else "${row.namespace}.${row.name}"
                    ResolvedTypeReference(fullName, ownAssemblyName)
                }
                else -> null
            }
            resolving[index] = false
            resolved[index] = value
            return value
        }

        return rows.indices.map { index ->
            val value = resolve(index)
            if (value == null) AssemblyTypeReferenceEvidence("", null)
            else AssemblyTypeReferenceEvidence(value.fullName, value.assemblyName)
        }
    }

    private fun readTypeDefinitions(
        bytes: ByteArray,
        strings: StreamInfo,
        blobs: StreamInfo,
        layout: TableLayout,
        typeReferences: List<AssemblyTypeReferenceEvidence>,
        ownAssemblyName: String?
    ): List<AssemblyTypeDefinitionEvidence> {
        val table = 2
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptyList()

        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        val extendsWidth = codedIndexSize("TypeDefOrRef", layout.rowCounts) ?: return emptyList()
        val fieldTable = if (layout.rowCounts[3] > 0) 3 else 4
        val methodTable = if (layout.rowCounts[5] > 0) 5 else 6
        val fieldIndexWidth = tableIndexSize(layout.rowCounts[fieldTable])
        val methodIndexWidth = tableIndexSize(layout.rowCounts[methodTable])
        val rowSize = layout.rowSizes[table]
        val fieldCount = layout.rowCounts[fieldTable]
        val methodCount = layout.rowCounts[methodTable]
        val fieldPointerWidth = tableIndexSize(layout.rowCounts[4])
        val methodPointerWidth = tableIndexSize(layout.rowCounts[6])

        data class RawType(
            val fullName: String,
            val firstField: Int,
            val firstMethod: Int,
            val extendsCodedIndex: Int,
            val baseTypeIsUnknown: Boolean,
            val isAbstract: Boolean,
            val isPublic: Boolean,
            val isInterface: Boolean
        )
        val rawTypes = mutableListOf<RawType>()
        repeat(minOf(count, MAX_TYPE_DEFINITIONS)) { index ->
            val row = start + index * rowSize
            val flags = readIndex(bytes, row, 4) ?: 0
            val nameIndex = readIndex(bytes, row + 4, stringWidth)
            val namespaceIndex = readIndex(bytes, row + 4 + stringWidth, stringWidth)
            val extendsOffset = row + 4 + stringWidth * 2
            val extends = readIndex(bytes, extendsOffset, extendsWidth) ?: 0
            val fieldListOffset = extendsOffset + extendsWidth
            val firstField = readIndex(bytes, fieldListOffset, fieldIndexWidth)
            val firstMethod = readIndex(bytes, fieldListOffset + fieldIndexWidth, methodIndexWidth)
            val name = nameIndex?.let { readHeapString(bytes, strings, it) }.orEmpty()
            val namespace = namespaceIndex?.let { readHeapString(bytes, strings, it) }.orEmpty()
            rawTypes += RawType(
                fullName = if (name.isBlank()) "" else if (namespace.isBlank()) name else namespace + "." + name,
                firstField = firstField ?: 0,
                firstMethod = firstMethod ?: 0,
                extendsCodedIndex = extends,
                baseTypeIsUnknown = extends != 0 && (extends and 0x3) !in setOf(0, 1),
                isAbstract = (flags and 0x80) != 0,
                isInterface = (flags and 0x20) != 0,
                isPublic = (flags and 0x7) in setOf(1, 2)
            )
        }

        val typeDefinitionNames = rawTypes.map { it.fullName }

        fun memberRows(first: Int, endExclusive: Int, targetCount: Int): IntRange {
            if (first <= 0 || endExclusive <= first || first > targetCount + 1) return IntRange.EMPTY
            val last = minOf(endExclusive - 1, targetCount)
            return if (last < first) IntRange.EMPTY else first..last
        }

        fun resolvePointer(pointerTable: Int, pointerWidth: Int, index: Int): Int? {
            if (layout.rowCounts[pointerTable] == 0) return index
            val pointerStart = layout.rowStarts[pointerTable]
            if (pointerStart < 0 || index <= 0 || index > layout.rowCounts[pointerTable]) return null
            return readIndex(bytes, pointerStart + (index - 1) * layout.rowSizes[pointerTable], pointerWidth)
        }

        fun readField(fieldIndex: Int): AssemblyFieldDefinitionEvidence? {
            val actual = resolvePointer(3, fieldPointerWidth, fieldIndex) ?: return null
            if (actual <= 0 || actual > layout.rowCounts[4]) return null
            val fieldStart = layout.rowStarts[4]
            if (fieldStart < 0) return null
            val fieldRow = fieldStart + (actual - 1) * layout.rowSizes[4]
            val flags = readIndex(bytes, fieldRow, 2) ?: return null
            val nameIndex = readIndex(bytes, fieldRow + 2, stringWidth) ?: return null
            val signatureIndex = readIndex(bytes, fieldRow + 2 + stringWidth, heapIndexSize(layout.heapSizes, 2))
                ?: return null
            val name = readHeapString(bytes, strings, nameIndex).take(MAX_NAME_LENGTH)
            if (name.isBlank()) return null
            val rawSignature = readHeapBlob(bytes, blobs, signatureIndex) ?: return null
            return AssemblyFieldDefinitionEvidence(
                name = name,
                normalizedSignature = normalizeMemberSignature(
                    rawSignature, AssemblyMemberKind.FIELD, typeReferences, typeDefinitionNames, ownAssemblyName
                ),
                externallyVisible = (flags and 0x7) in setOf(4, 5, 6)
            )
        }

        fun readMethod(methodIndex: Int): AssemblyMethodDefinitionEvidence? {
            val actual = resolvePointer(5, methodPointerWidth, methodIndex) ?: return null
            if (actual <= 0 || actual > layout.rowCounts[6]) return null
            val methodStart = layout.rowStarts[6]
            if (methodStart < 0) return null
            val methodRow = methodStart + (actual - 1) * layout.rowSizes[6]
            val flags = readIndex(bytes, methodRow + 6, 2) ?: return null
            val nameIndex = readIndex(bytes, methodRow + 8, stringWidth) ?: return null
            val signatureIndex = readIndex(bytes, methodRow + 8 + stringWidth, heapIndexSize(layout.heapSizes, 2))
                ?: return null
            val name = readHeapString(bytes, strings, nameIndex).take(MAX_NAME_LENGTH)
            if (name.isBlank()) return null
            val rawSignature = readHeapBlob(bytes, blobs, signatureIndex) ?: return null
            return AssemblyMethodDefinitionEvidence(
                name = name,
                normalizedSignature = normalizeMemberSignature(
                    rawSignature, AssemblyMemberKind.METHOD, typeReferences, typeDefinitionNames, ownAssemblyName
                ),
                externallyVisible = (flags and 0x7) in setOf(4, 5, 6),
                isPublic = (flags and 0x7) == 6,
                isStatic = (flags and 0x10) != 0,
                isAbstract = (flags and 0x0400) != 0,
                isVirtual = (flags and 0x0040) != 0,
                isNewSlot = (flags and 0x0100) != 0
            )
        }

        return buildList {
            rawTypes.forEachIndexed { index, type ->
                val next = rawTypes.getOrNull(index + 1)
                val fieldEnd = next?.firstField ?: (fieldCount + 1)
                val methodEnd = next?.firstMethod ?: (methodCount + 1)
                val fields = memberRows(type.firstField, fieldEnd, fieldCount).mapNotNull(::readField)
                val methods = memberRows(type.firstMethod, methodEnd, methodCount).mapNotNull(::readMethod)
                val baseRow = type.extendsCodedIndex ushr 2
                val base = when (type.extendsCodedIndex and 0x3) {
                    0 -> rawTypes.getOrNull(baseRow - 1)?.fullName?.takeIf(String::isNotBlank)
                        ?.let { it to ownAssemblyName }
                    1 -> typeReferences.getOrNull(baseRow - 1)?.takeIf { it.fullName.isNotBlank() }
                        ?.let { it.fullName to it.assemblyName }
                    else -> null // TypeSpec and unsupported coded-index kinds remain unknown.
                }
                add(
                    AssemblyTypeDefinitionEvidence(
                        fullName = type.fullName,
                        methodNames = methods.map { it.name }.distinct(),
                        fieldNames = fields.map { it.name }.distinct(),
                        methods = methods,
                        fields = fields,
                        baseTypeFullName = base?.first,
                        baseTypeAssemblyName = base?.second,
                        isAbstract = type.isAbstract,
                        isInterface = type.isInterface,
                        baseTypeIsUnknown = type.extendsCodedIndex != 0 && base == null,
                        isPublic = type.isPublic
                    )
                )
            }
        }
    }

    private fun countPInvokeMethodDefinitions(
        bytes: ByteArray,
        layout: TableLayout
    ): Int? {
        val count = layout.rowCounts[6]
        if (count > MAX_TOTAL_METHOD_DEFINITIONS) return null
        if (count == 0) return 0
        val start = layout.rowStarts[6]
        if (start < 0) return null
        var pinvokeCount = 0
        repeat(count) { index ->
            val methodRow = start + index * layout.rowSizes[6]
            val flags = readIndex(bytes, methodRow + 6, 2) ?: return null
            if ((flags and METHOD_ATTRIBUTE_PINVOKE_IMPL) != 0) pinvokeCount++
        }
        return pinvokeCount
    }

    private fun readMemberReferences(
        bytes: ByteArray,
        strings: StreamInfo,
        blobs: StreamInfo,
        layout: TableLayout,
        typeReferences: List<AssemblyTypeReferenceEvidence>,
        typeDefinitions: List<AssemblyTypeDefinitionEvidence>,
        ownAssemblyName: String?
    ): List<AssemblyMemberReferenceEvidence> {
        val table = 10
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptyList()
        val parentWidth = codedIndexSize("MemberRefParent", layout.rowCounts) ?: return emptyList()
        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        val blobWidth = heapIndexSize(layout.heapSizes, 2)
        val rowSize = layout.rowSizes[table]
        val typeDefinitionNames = typeDefinitions.map { it.fullName }
        return buildList {
            repeat(minOf(count, MAX_MEMBER_REFERENCES)) { index ->
                val row = start + index * rowSize
                val parent = readIndex(bytes, row, parentWidth) ?: return@repeat
                val nameIndex = readIndex(bytes, row + parentWidth, stringWidth) ?: return@repeat
                val signatureIndex = readIndex(bytes, row + parentWidth + stringWidth, blobWidth) ?: return@repeat
                val name = readHeapString(bytes, strings, nameIndex).take(MAX_NAME_LENGTH)
                if (name.isBlank()) return@repeat
                val rawSignature = readHeapBlob(bytes, blobs, signatureIndex) ?: return@repeat
                if (rawSignature.isEmpty()) return@repeat
                val tag = parent and 0x7
                val parentRow = parent ushr 3
                val owner = when (tag) {
                    1 -> typeReferences.getOrNull(parentRow - 1)?.let {
                        it.fullName to it.assemblyName
                    }
                    0 -> typeDefinitions.getOrNull(parentRow - 1)?.let {
                        it.fullName to ownAssemblyName
                    }
                    else -> null
                } ?: return@repeat
                if (owner.first.isBlank()) return@repeat
                val kind = if ((rawSignature[0].toInt() and 0xff) == FIELD_SIGNATURE_CALLING_CONVENTION) {
                    AssemblyMemberKind.FIELD
                } else {
                    AssemblyMemberKind.METHOD
                }
                add(
                    AssemblyMemberReferenceEvidence(
                        declaringType = owner.first,
                        assemblyName = owner.second,
                        memberName = name,
                        kind = kind,
                        normalizedSignature = normalizeMemberSignature(
                            rawSignature, kind, typeReferences, typeDefinitionNames, ownAssemblyName
                        ),
                        signatureFingerprint = MessageDigest.getInstance("SHA-256").digest(rawSignature)
                            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
                    )
                )
            }
        }
    }

    /**
     * Produces a token-independent representation for common ECMA-335 method and
     * field signatures. Unknown or malformed element types return null so the analyzer
     * never treats a partial decode as an exact match.
     */
    private fun normalizeMemberSignature(
        signature: ByteArray,
        kind: AssemblyMemberKind,
        typeReferences: List<AssemblyTypeReferenceEvidence>,
        typeDefinitionNames: List<String>,
        ownAssemblyName: String?
    ): String? {
        var cursor = 0

        fun readCompressed(): Int? {
            val decoded = readCompressedUInt(signature, cursor) ?: return null
            cursor = decoded.second
            return decoded.first
        }

        fun resolveTypeToken(encoded: Int): String? {
            val row = encoded ushr 2
            if (row <= 0) return null
            return when (encoded and 0x3) {
                0 -> typeDefinitionNames.getOrNull(row - 1)?.takeIf(String::isNotBlank)
                    ?.let { "A:" + ownAssemblyName.orEmpty() + "!" + it }
                1 -> typeReferences.getOrNull(row - 1)?.takeIf { it.fullName.isNotBlank() }
                    ?.let { "A:" + it.assemblyName.orEmpty() + "!" + it.fullName }
                else -> null
            }
        }

        fun readSignedCompressed(): Int? {
            val start = cursor
            val raw = readCompressed() ?: return null
            val byteCount = cursor - start
            val valueBits = when (byteCount) {
                1 -> 6
                2 -> 13
                4 -> 28
                else -> return null
            }
            return if ((raw and 1) != 0) (raw ushr 1) - (1 shl valueBits) else (raw ushr 1)
        }

        fun readType(depth: Int = 0): String? {
            if (depth > MAX_SIGNATURE_DEPTH || cursor >= signature.size) return null
            val modifiers = mutableListOf<String>()
            while (cursor < signature.size) {
                val element = signature[cursor].toInt() and 0xff
                if (element == 0x1f || element == 0x20) {
                    cursor++
                    val token = readCompressed() ?: return null
                    val resolved = resolveTypeToken(token) ?: return null
                    modifiers += (if (element == 0x1f) "modreq" else "modopt") + "(" + resolved + ")"
                } else if (element == 0x45) {
                    cursor++
                    modifiers += "pinned"
                } else {
                    break
                }
            }
            if (cursor >= signature.size) return null
            val element = signature[cursor++].toInt() and 0xff
            val value = when (element) {
                0x01 -> "void"
                0x02 -> "bool"
                0x03 -> "char"
                0x04 -> "i1"
                0x05 -> "u1"
                0x06 -> "i2"
                0x07 -> "u2"
                0x08 -> "i4"
                0x09 -> "u4"
                0x0a -> "i8"
                0x0b -> "u8"
                0x0c -> "r4"
                0x0d -> "r8"
                0x0e -> "string"
                0x16 -> "typedref"
                0x18 -> "native-i"
                0x19 -> "native-u"
                0x1c -> "object"
                0x0f, 0x10 -> {
                    val nested = readType(depth + 1) ?: return null
                    (if (element == 0x0f) "ptr" else "byref") + "<" + nested + ">"
                }
                0x11, 0x12 -> {
                    val token = readCompressed() ?: return null
                    val resolved = resolveTypeToken(token) ?: return null
                    (if (element == 0x11) "valuetype" else "class") + "<" + resolved + ">"
                }
                0x13, 0x1e -> {
                    val index = readCompressed() ?: return null
                    (if (element == 0x13) "!" else "!!") + index
                }
                0x1d -> {
                    val nested = readType(depth + 1) ?: return null
                    "szarray<" + nested + ">"
                }
                0x14 -> {
                    val nested = readType(depth + 1) ?: return null
                    val rank = readCompressed() ?: return null
                    if (rank !in 1..32) return null
                    val sizeCount = readCompressed() ?: return null
                    if (sizeCount > rank) return null
                    val sizes = (0 until sizeCount).map { readCompressed() ?: return null }
                    val lowerCount = readCompressed() ?: return null
                    if (lowerCount > rank) return null
                    val lowerBounds = (0 until lowerCount).map { readSignedCompressed() ?: return null }
                    "array<" + nested + ";rank=" + rank + ";sizes=" + sizes.joinToString(",") +
                        ";lower=" + lowerBounds.joinToString(",") + ">"
                }
                0x15 -> {
                    if (cursor >= signature.size) return null
                    val classOrValue = signature[cursor++].toInt() and 0xff
                    if (classOrValue != 0x11 && classOrValue != 0x12) return null
                    val token = readCompressed() ?: return null
                    val resolved = resolveTypeToken(token) ?: return null
                    val argumentCount = readCompressed() ?: return null
                    if (argumentCount !in 1..MAX_GENERIC_ARGUMENTS) return null
                    val arguments = (0 until argumentCount).map {
                        readType(depth + 1) ?: return null
                    }
                    "generic<" + (if (classOrValue == 0x11) "valuetype" else "class") + ":" +
                        resolved + ";" + arguments.joinToString(",") + ">"
                }
                else -> return null // Function pointers / runtime-internal / unsupported elements.
            }
            return if (modifiers.isEmpty()) value else modifiers.joinToString("+") + "+" + value
        }

        if (kind == AssemblyMemberKind.FIELD) {
            if (signature.isEmpty() || (signature[0].toInt() and 0xff) != FIELD_SIGNATURE_CALLING_CONVENTION) {
                return null
            }
            cursor = 1
            val fieldType = readType() ?: return null
            if (cursor != signature.size) return null
            return "field:" + fieldType
        }

        if (signature.isEmpty()) return null
        val header = signature[cursor++].toInt() and 0xff
        val callingConvention = header and 0x0f
        if (callingConvention == FIELD_SIGNATURE_CALLING_CONVENTION || callingConvention > 0x05) return null
        val genericArity = if ((header and 0x10) != 0) readCompressed() ?: return null else 0
        val parameterCount = readCompressed() ?: return null
        if (genericArity > MAX_GENERIC_ARGUMENTS || parameterCount > MAX_SIGNATURE_PARAMETERS) return null
        val returnType = readType() ?: return null
        val parameters = mutableListOf<String>()
        var sentinelSeen = false
        repeat(parameterCount) {
            if (cursor < signature.size && (signature[cursor].toInt() and 0xff) == 0x41) {
                if (sentinelSeen) return null
                sentinelSeen = true
                cursor++
            }
            parameters += readType() ?: return null
        }
        if (cursor != signature.size) return null
        return "method[cc=" + callingConvention + ";generic=" + genericArity +
            ";hasThis=" + ((header and 0x20) != 0) +
            ";explicitThis=" + ((header and 0x40) != 0) +
            ";sentinel=" + sentinelSeen + ";return=" + returnType +
            ";parameters=" + parameters.joinToString(",") + "]"
    }

    private fun normalizeMetadataName(value: String): String =
        value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    private fun readAssemblyIdentity(
        bytes: ByteArray,
        strings: StreamInfo,
        blobs: StreamInfo,
        layout: TableLayout
    ): Pair<String?, String?> {
        val table = 32
        val start = layout.rowStarts[table]
        if (start < 0 || layout.rowCounts[table] == 0) return null to null
        val blobWidth = heapIndexSize(layout.heapSizes, 2)
        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        var cursor = start + 4
        val major = readIndex(bytes, cursor, 2) ?: return null to null
        cursor += 2
        val minor = readIndex(bytes, cursor, 2) ?: return null to null
        cursor += 2
        val build = readIndex(bytes, cursor, 2) ?: return null to null
        cursor += 2
        val revision = readIndex(bytes, cursor, 2) ?: return null to null
        cursor += 2
        cursor += 4
        cursor += blobWidth
        val nameIndex = readIndex(bytes, cursor, stringWidth) ?: return null to null
        return readHeapString(bytes, strings, nameIndex).take(MAX_NAME_LENGTH).takeIf(String::isNotBlank) to
            "$major.$minor.$build.$revision"
    }

    private fun readAssemblyReferences(
        bytes: ByteArray,
        strings: StreamInfo,
        blobs: StreamInfo,
        layout: TableLayout
    ): List<AssemblyReferenceEvidence> {
        val table = 35
        val start = layout.rowStarts[table]
        val count = layout.rowCounts[table]
        if (start < 0 || count == 0) return emptyList()
        val blobWidth = heapIndexSize(layout.heapSizes, 2)
        val stringWidth = heapIndexSize(layout.heapSizes, 0)
        val rowSize = layout.rowSizes[table]
        return buildList {
            repeat(minOf(count, MAX_ASSEMBLY_REFERENCES + 1)) { index ->
                val row = start + index * rowSize
                val major = readIndex(bytes, row, 2) ?: return@repeat
                val minor = readIndex(bytes, row + 2, 2) ?: return@repeat
                val build = readIndex(bytes, row + 4, 2) ?: return@repeat
                val revision = readIndex(bytes, row + 6, 2) ?: return@repeat
                val flags = readIndexLong(bytes, row + 8, 4) ?: return@repeat
                val keyIndex = readIndex(bytes, row + 12, blobWidth) ?: return@repeat
                val nameOffset = row + 12 + blobWidth
                val nameIndex = readIndex(bytes, nameOffset, stringWidth) ?: return@repeat
                val cultureIndex = readIndex(bytes, nameOffset + stringWidth, stringWidth) ?: return@repeat
                val keyOrToken = readHeapBlob(bytes, blobs, keyIndex)
                    ?.let { toPublicKeyToken(it, flags) }
                val name = readHeapString(bytes, strings, nameIndex)
                if (name.isNotBlank()) {
                    add(
                        AssemblyReferenceEvidence(
                            name = name.take(MAX_NAME_LENGTH),
                            version = "$major.$minor.$build.$revision",
                            culture = readHeapString(bytes, strings, cultureIndex).take(MAX_NAME_LENGTH).ifBlank { "neutral" },
                            publicKeyOrToken = keyOrToken,
                            flags = flags
                        )
                    )
                }
            }
        }
    }

    /**
     * Normalizes a public-key blob to the fixed-size .NET public-key token.
     * AssemblyRef rows with the PublicKey flag contain the full key and use the
     * last eight bytes of its SHA-1 hash, reversed. Other rows contain the token.
     * Invalid or non-standard blobs are omitted instead of being persisted verbatim.
     */
    private fun toPublicKeyToken(blob: ByteArray, flags: Long): String? {
        if (blob.isEmpty()) return null
        val token = if ((flags and ASSEMBLY_REF_PUBLIC_KEY_FLAG) != 0L) {
            MessageDigest.getInstance("SHA-1").digest(blob).takeLast(PUBLIC_KEY_TOKEN_BYTES).reversed()
        } else {
            if (blob.size != PUBLIC_KEY_TOKEN_BYTES) return null
            blob.toList()
        }
        if (token.size != PUBLIC_KEY_TOKEN_BYTES) return null
        return token.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }

    private fun decodeTargetFrameworkAttribute(blob: ByteArray): String? {
        if (blob.size < 4 || u16(blob, 0) != 1) return null
        val first = blob[2].toInt() and 0xff
        if (first == 0xff) return null
        val decoded = readCompressedUInt(blob, 2) ?: return null
        val length = decoded.first
        val contentStart = decoded.second
        if (length !in 1..1024 || contentStart.toLong() + length > blob.size) return null
        return String(blob, contentStart, length, StandardCharsets.UTF_8)
    }

    private fun readHeapString(bytes: ByteArray, stream: StreamInfo, index: Int): String {
        if (index <= 0 || index >= stream.size) return ""
        val start = stream.offset + index
        val endLimit = minOf(stream.offset + stream.size, start + MAX_STRING_BYTES)
        var end = start
        while (end < endLimit && bytes[end].toInt() != 0) end++
        if (end == endLimit) return ""
        return String(bytes, start, end - start, StandardCharsets.UTF_8)
    }

    private fun readHeapBlob(bytes: ByteArray, stream: StreamInfo, index: Int): ByteArray? {
        if (index < 0 || index >= stream.size) return null
        if (index == 0) return ByteArray(0)
        val start = stream.offset + index
        val decoded = readCompressedUInt(bytes, start) ?: return null
        val length = decoded.first
        val content = decoded.second
        if (length > MAX_BLOB_BYTES || content.toLong() + length > stream.offset.toLong() + stream.size) return null
        return bytes.copyOfRange(content, content + length)
    }

    private fun readCompressedUInt(bytes: ByteArray, offset: Int): Pair<Int, Int>? {
        if (offset < 0 || offset >= bytes.size) return null
        val first = bytes[offset].toInt() and 0xff
        return when {
            (first and 0x80) == 0 -> first to (offset + 1)
            (first and 0xc0) == 0x80 -> {
                if (!rangeFits(bytes, offset, 2)) null
                else (((first and 0x3f) shl 8) or (bytes[offset + 1].toInt() and 0xff)) to (offset + 2)
            }
            (first and 0xe0) == 0xc0 -> {
                if (!rangeFits(bytes, offset, 4)) null
                else (
                    ((first and 0x1f) shl 24) or
                        ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                        ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                        (bytes[offset + 3].toInt() and 0xff)
                    ) to (offset + 4)
            }
            else -> null
        }
    }

    private fun readIndex(bytes: ByteArray, offset: Int, width: Int): Int? =
        readIndexLong(bytes, offset, width)?.takeIf { it <= Int.MAX_VALUE }?.toInt()

    private fun readIndexLong(bytes: ByteArray, offset: Int, width: Int): Long? = when (width) {
        2 -> u16(bytes, offset)?.toLong()
        4 -> u32(bytes, offset)
        else -> null
    }

    private fun align4(value: Int): Int {
        if (value > Int.MAX_VALUE - 3) return Int.MAX_VALUE
        return (value + 3) and -4
    }

    private fun rangeFits(bytes: ByteArray, offset: Int, length: Int): Boolean =
        offset >= 0 && length >= 0 && offset.toLong() + length <= bytes.size

    private fun emptyEvidence(diagnostic: String) = ManagedAssemblyMetadataEvidence(
        targetFrameworkMonikers = emptyList(),
        referencedAssemblyNames = emptyList(),
        metadataParsed = false,
        diagnostics = listOf(diagnostic)
    )

    private fun Long.toIntChecked(): Int? =
        if (this in 0..Int.MAX_VALUE.toLong()) toInt() else null

    private fun u16(bytes: ByteArray, offset: Int): Int? {
        if (!rangeFits(bytes, offset, 2)) return null
        return (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8)
    }

    private fun u32(bytes: ByteArray, offset: Int): Long? {
        if (!rangeFits(bytes, offset, 4)) return null
        return (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)
    }

    private fun u64(bytes: ByteArray, offset: Int): Long? {
        val low = u32(bytes, offset) ?: return null
        val high = u32(bytes, offset + 4) ?: return null
        return low or (high shl 32)
    }

    private const val MAX_METADATA_BYTES = 2 * 1024 * 1024
    private const val MAX_TABLE_ROWS = 100_000
    private const val MAX_ASSEMBLY_REFERENCES = 256
    private const val MAX_TYPE_REFERENCES = 2_000
    private const val MAX_CUSTOM_ATTRIBUTE_ROWS = 20_000
    private const val MAX_MEMBER_REFERENCES = 4_000
    private const val MAX_TYPE_DEFINITIONS = 5_000
    private const val MAX_TOTAL_METHOD_DEFINITIONS = 40_000
    private const val MAX_TOTAL_FIELD_DEFINITIONS = 40_000
    private const val MAX_NESTED_TYPE_DEPTH = 8
    private const val FIELD_SIGNATURE_CALLING_CONVENTION = 0x06
    private const val METHOD_ATTRIBUTE_PINVOKE_IMPL = 0x2000
    private const val MAX_FRAMEWORKS = 6
    private const val MAX_STRING_BYTES = 4096
    private const val MAX_BLOB_BYTES = 4096
    private const val ASSEMBLY_REF_PUBLIC_KEY_FLAG = 0x0001L
    private const val PUBLIC_KEY_TOKEN_BYTES = 8
    private const val MAX_NAME_LENGTH = 256
    private const val MAX_PLUGIN_ATTRIBUTE_STRING_BYTES = 512
    private const val MAX_SIGNATURE_DEPTH = 12
    private const val MAX_SIGNATURE_PARAMETERS = 256
    private const val MAX_GENERIC_ARGUMENTS = 64
}
