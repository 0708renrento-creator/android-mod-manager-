package jp.androidmodmanager.data

import android.content.Context
import android.os.Build
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/** Reads descriptive metadata only. It never loads or executes content from imported files. */
class ModAnalyzer(private val context: Context) {
    fun analyze(source: ImportedFile): ModMetadata {
        val file = File(source.storedPath)
        require(file.isFile) { "元ファイルが見つかりません" }

        var format = source.fileType
        var manifestPath: String? = null
        var modName: String? = null
        var version: String? = null
        var author: String? = null
        var gameVersion: String? = null
        var loader: String? = null
        var modId: String? = null
        var dependenciesJson = "[]"
        var architecture: String? = null
        var managedAssembly: Boolean? = null
        val components = linkedSetOf<String>()
        val warnings = linkedSetOf<String>()

        fun absorb(values: Map<String, String>) {
            if (modName == null) modName = values["name"]
            if (version == null) version = values["version"]
            if (author == null) author = values["author"]
            if (gameVersion == null) gameVersion = values["gameVersion"]
            if (loader == null) loader = values["loader"]
            if (modId == null) modId = values["modId"]
            if (dependenciesJson == "[]") dependenciesJson = values["dependenciesJson"] ?: "[]"
            values["conflicts"]?.lineSequence()
                ?.map(String::trim)
                ?.filter(String::isNotBlank)
                ?.forEach { components += "Declared conflict: " + it.take(MAX_FIELD_LENGTH) }
        }

        var assemblyEvidenceChars = 0
        var assemblyEvidenceLimitReported = false

        fun addBoundedAssemblyEvidence(value: String) {
            if (assemblyEvidenceChars >= MAX_ASSEMBLY_EVIDENCE_CHARS) {
                if (!assemblyEvidenceLimitReported) {
                    warnings += "Assembly情報の保存量が安全上限に達したため、残りの文字列証拠を省略しました。"
                    assemblyEvidenceLimitReported = true
                }
                return
            }
            val bounded = value.take(MAX_ASSEMBLY_EVIDENCE_CHARS - assemblyEvidenceChars)
            if (bounded.isNotBlank() && components.add(bounded)) {
                assemblyEvidenceChars += bounded.length
            }
            if (bounded.length < value.length && !assemblyEvidenceLimitReported) {
                warnings += "Assembly情報の保存量が安全上限に達したため、残りの文字列証拠を省略しました。"
                assemblyEvidenceLimitReported = true
            }
        }

        fun absorbAssemblyEvidence(bytes: ByteArray) {
            val evidence = ManagedAssemblyMetadataInspector.inspect(bytes)
            if (evidence.metadataParsed) {
                addBoundedAssemblyEvidence("Assembly metadata: ECMA-335 metadata parsed")
                if (!evidence.assemblyName.isNullOrBlank()) {
                    addBoundedAssemblyEvidence(
                        "Assembly identity: " + evidence.assemblyName.take(128) +
                            ", Version=" + (evidence.assemblyVersion ?: "unknown").take(64)
                    )
                }
                evidence.targetFrameworkMonikers.take(6).forEach {
                    addBoundedAssemblyEvidence("Assembly target framework: " + it.take(160))
                }
                evidence.assemblyReferences.take(MAX_ASSEMBLY_REFERENCES_TO_SAVE).forEach { reference ->
                    val token = reference.publicKeyOrToken?.take(20)
                        ?.let { ", PublicKeyOrToken=" + it }.orEmpty()
                    addBoundedAssemblyEvidence(
                        "Assembly reference: " + reference.name.take(128) +
                            ", Version=" + reference.version.take(64) +
                            ", Culture=" + reference.culture.take(64) + token
                    )
                }
                if (evidence.assemblyReferences.size > MAX_ASSEMBLY_REFERENCES_TO_SAVE) {
                    warnings += "AssemblyRef一覧は安全上限により一部省略しました。"
                }
                evidence.diagnostics.take(12).forEach {
                    addBoundedAssemblyEvidence("Assembly metadata note: " + it.take(300))
                }
            } else {
                addBoundedAssemblyEvidence("Assembly metadata: string-only fallback")
                evidence.targetFrameworkMonikers.take(6).forEach {
                    addBoundedAssemblyEvidence("Assembly target framework string evidence: " + it.take(160))
                }
                evidence.referencedAssemblyNames.take(32).forEach {
                    addBoundedAssemblyEvidence("Assembly reference string evidence: " + it.take(128))
                }
                evidence.diagnostics.take(12).forEach {
                    warnings += it.take(300)
                }
            }
        }

        when (source.fileType) {
            "DLL" -> {
                format = "Windows PE / DLL"
                val dllBytes = readPrefix(file, MAX_PE_BYTES)
                val pe = inspectPe(dllBytes)
                if (pe.isPe && pe.managed == true) absorbAssemblyEvidence(dllBytes)
                if (source.displayName.equals("SuperNewRoles.dll", ignoreCase = true)) {
                    components += "Possible MOD identity: SuperNewRoles (filename only)"
                }
                architecture = pe.architecture
                managedAssembly = pe.managed
                if (!pe.isPe) warnings += "有効なWindows PEヘッダーを確認できませんでした。拡張子だけではDLL形式を確定できません。"
                if (pe.isPe && pe.managed == true) {
                    components += ".NET / CLR managed assembly"
                    warnings += "これは.NETアセンブリとして識別されましたが、Androidで実行できることを意味しません。"
                } else if (pe.isPe) {
                    components += "Native Windows PE binary"
                    warnings += "Windows向けネイティブDLLです。Androidでの実行互換性は確認されていません。"
                }
                if (architecture != null) components += "Architecture: $architecture"
            }
            "ZIP" -> {
                format = "ZIP archive"
                var count = 0
                var expandedBytes = 0L
                var metadataBytes = 0
                var scanLimitReached = false
                var oversizedManifest = false
                val archiveEntryNames = mutableListOf<String>()
                val capturedSourceTexts = linkedMapOf<String, String>()
                var sourceFilesCaptured = 0
                var sourceBytesCaptured = 0
                var dllCandidatesInspected = 0
                ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        count++
                        require(count <= MAX_ARCHIVE_ENTRIES) { "ZIP内の項目数が解析上限を超えています" }
                        if (entry.isDirectory) {
                            zip.closeEntry()
                            continue
                        }

                        val name = entry.name.replace('\\', '/')
                        archiveEntryNames += name
                        val baseName = name.substringAfterLast('/').lowercase(Locale.ROOT)
                        when {
                            baseName.endsWith(".dll") -> components += "DLL: $name"
                            baseName.endsWith(".so") -> components += "Native library: $name"
                            baseName.endsWith(".json") -> components += "JSON: $name"
                            baseName.endsWith(".xml") -> components += "XML: $name"
                        }

                        val needsMoreMetadata = modName == null || version == null || author == null ||
                            gameVersion == null || loader == null || modId == null ||
                            dependenciesJson == "[]" || components.none { it.startsWith("Declared conflict: ") }
                        val isManifest = needsMoreMetadata && baseName in JSON_MANIFEST_NAMES + XML_MANIFEST_NAMES
                        if (baseName == "supernewroles.dll") {
                            components += "Possible MOD identity: SuperNewRoles (package DLL filename)"
                        }
                        val isDllCandidate = baseName.endsWith(".dll") &&
                            dllCandidatesInspected < MAX_DLLS_TO_INSPECT
                        if (isDllCandidate) dllCandidatesInspected++
                        val sourceExtension = baseName.substringAfterLast('.', "")
                        val sourceBudget = (MAX_SOURCE_TOTAL_BYTES - sourceBytesCaptured).coerceAtLeast(0)
                        val sourceFileLimit = when (sourceExtension) {
                            "csproj", "props", "targets" -> MAX_PROJECT_SOURCE_BYTES
                            "sln" -> MAX_SOLUTION_SOURCE_BYTES
                            "cs" -> MAX_CSHARP_SOURCE_BYTES
                            else -> 0
                        }
                        val isSourceCandidate = sourceFileLimit > 0 &&
                            sourceFilesCaptured < MAX_SOURCE_FILES &&
                            sourceBudget > 0
                        val sourceCaptureLimit = minOf(sourceFileLimit, sourceBudget)
                        val captureLimit = when {
                            isManifest -> MAX_MANIFEST_BYTES + 1
                            isDllCandidate -> MAX_PE_BYTES
                            isSourceCandidate -> sourceCaptureLimit
                            else -> 0
                        }
                        if (isSourceCandidate) sourceFilesCaptured++
                        val captured = if (captureLimit > 0) ByteArrayOutputStream() else null
                        var entryBytes = 0L
                        val buffer = ByteArray(8 * 1024)
                        while (true) {
                            val read = zip.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            entryBytes += read
                            expandedBytes += read
                            if (expandedBytes > MAX_ZIP_SCAN_BYTES) {
                                scanLimitReached = true
                                break
                            }
                            if (captured != null && captured.size() < captureLimit) {
                                val amount = minOf(read, captureLimit - captured.size())
                                captured.write(buffer, 0, amount)
                            }
                            if (isManifest && entryBytes > MAX_MANIFEST_BYTES) {
                                oversizedManifest = true
                                break
                            }
                        }
                        if (scanLimitReached || oversizedManifest) break

                        if (isManifest && captured != null) {
                            val bytes = captured.toByteArray()
                            metadataBytes += bytes.size
                            require(metadataBytes <= MAX_TOTAL_METADATA_BYTES) { "解析対象メタデータの合計サイズが上限を超えています" }
                            val parsed = if (baseName.endsWith(".xml")) parseXml(bytes) else parseJson(bytes)
                            if (parsed.isNotEmpty()) {
                                if (manifestPath == null) manifestPath = name
                                absorb(parsed)
                            }
                        }
                        if (isDllCandidate && captured != null) {
                            val dllBytes = captured.toByteArray()
                            val pe = inspectPe(dllBytes)
                            if (pe.isPe && pe.managed == true) absorbAssemblyEvidence(dllBytes)
                            if (pe.isPe) {
                                if (architecture == null) architecture = pe.architecture
                                if (pe.managed == false) managedAssembly = false
                                else if (managedAssembly == null) managedAssembly = pe.managed
                                components += if (pe.managed == true) "Managed DLL: $name" else "Native PE DLL: $name"
                                if (pe.architecture != null) components += "DLL architecture: ${pe.architecture}"
                                warnings += "ZIP内DLLの形式を検出しましたが、Android上での実行互換性は未確認です。"
                            }
                        }
                        if (isSourceCandidate && captured != null) {
                            val sourceBytes = captured.toByteArray()
                            sourceBytesCaptured += sourceBytes.size
                            capturedSourceTexts[name] = sourceBytes.toString(Charsets.UTF_8)
                        }
                        zip.closeEntry()
                    }
                }
                val packageReport = DesktopModPackageAnalyzer.inspect(archiveEntryNames)
                val sourceReport = SourcePortabilityAnalyzer.inspect(archiveEntryNames, capturedSourceTexts)
                packageReport.windowsMarkers.forEach { components += "PC package marker: " + it }
                packageReport.androidAbiLibraries.take(12).forEach {
                    components += "Android ABI library: " + it
                }
                packageReport.csharpSourceFiles.take(12).forEach {
                    components += "C# source: " + it
                }
                packageReport.projectFiles.take(12).forEach {
                    components += "C# project: " + it
                }
                if (packageReport.looksLikePcPackage) {
                    warnings += "PC版MODの配布構成を示すファイルを検出しました。PC用ファイルをAndroidで直接実行することはできません。"
                }
                if (packageReport.hasAndroidNativePayload) {
                    warnings += "Android ABI向けネイティブライブラリを検出しましたが、Among Us Android・ローダー・ゲーム版への対応までは証明されません。"
                }
                if (packageReport.looksLikePcPackage && packageReport.hasAndroidNativePayload) {
                    warnings += "PC用とAndroid用の部品が混在している可能性があります。MOD本体と依存ライブラリを個別に確認してください。"
                }
                if (packageReport.hasSourceForPorting) {
                    warnings += "C#ソースまたはプロジェクトファイルを検出しました。ライセンスと作者の許可を確認したうえで、Android向け移植の検討材料にできます。"
                }
                sourceReport.projectTargets.forEach { components += "Source target framework: " + it }
                sourceReport.androidCodeMarkers.forEach { components += "Android source adaptation: " + it }
                sourceReport.androidAssetPaths.forEach { components += "Android asset: " + it }
                sourceReport.androidBridgePaths.forEach { components += "Android Java bridge: " + it }
                sourceReport.externalGameReferenceMarkers.forEach { components += "Game build reference: " + it }
                sourceReport.windowsCodeMarkers.forEach { components += "Windows-specific source: " + it }
                if (sourceReport.isSuperNewRolesSource) {
                    components += "Source project signature: SuperNewRoles"
                    warnings += "SuperNewRolesのソース構成を検出しました。Android専用コード・AssetBundle・Java Bridgeを確認したうえで、対象Android版Among UsのIL2CPP/BepInEx参照を使ったビルドが必要です。"
                }
                sourceReport.notes.forEach { warnings += it }
                if (sourceFilesCaptured >= MAX_SOURCE_FILES) {
                    warnings += "ソースコードの読み取りは安全上の上限（${MAX_SOURCE_FILES}ファイル）に達しました。"
                }
                if (sourceBytesCaptured >= MAX_SOURCE_TOTAL_BYTES) {
                    warnings += "ソースコードの読み取りは安全上の合計容量上限（3MB）に達しました。"
                }
                if (dllCandidatesInspected >= MAX_DLLS_TO_INSPECT) {
                    warnings += "DLLの詳細ヘッダー解析は安全上の上限（${MAX_DLLS_TO_INSPECT}件）に達しました。"
                }
                components += "Archive entries scanned: $count"
                if (scanLimitReached) warnings += "安全のため、ZIPの展開解析量を64MBで打ち切りました。"
                if (oversizedManifest) warnings += "512KBを超えるマニフェスト候補を検出したため、解析を打ち切りました。"
                if (manifestPath == null) warnings += "対応するMODマニフェストは見つかりませんでした。ファイル内の検出情報のみ表示しています。"
            }
            "AUMOD" -> {
                format = "AUMOD Android MOD package"
                try {
                    val inspection = AumodPackageInspector.inspect(file)
                    val manifest = inspection.manifest
                    manifestPath = AumodPackageInspector.MANIFEST_NAME
                    modName = manifest.name
                    version = manifest.version
                    author = manifest.author
                    gameVersion = manifest.gameVersion
                    loader = manifest.runtime + " API " + manifest.runtimeApi
                    modId = manifest.modId
                    architecture = manifest.abis.joinToString(",")
                    managedAssembly = true
                    dependenciesJson = JSONArray().apply {
                        manifest.dependencies.forEach { dependency ->
                            put(
                                JSONObject()
                                    .put("name", dependency.id)
                                    .put("version", dependency.versionRange)
                                    .put("optional", dependency.optional)
                            )
                        }
                    }.toString()
                    manifest.conflicts.forEach {
                        components += "Declared conflict: " + it
                    }
                    components += "AUMOD format: v" + AumodPackageInspector.FORMAT_VERSION + " verified"
                    components += "AUMOD runtime target: " + manifest.runtime + " / API " + manifest.runtimeApi
                    components += "AUMOD entry assembly: " + manifest.entryAssembly
                    components += "AUMOD verified payload files: " + inspection.verifiedFileCount
                    components += "AUMOD archive SHA-256: " + inspection.archiveSha256
                    manifest.files.take(32).forEach { declaration ->
                        components += "AUMOD " + declaration.role + ": " + declaration.path
                    }
                    warnings += "AUMODの形式・対象・全ペイロードのSHA-256・managed DLLヘッダーを検証しました。ただし独自ゲーム内ローダーはまだ未実装のため、この段階ではゲームへの導入・起動は行いません。"
                } catch (error: Exception) {
                    warnings += "AUMOD検証に失敗しました：" + (error.message ?: "不明なエラー")
                }
            }
            "ARCHIVE" -> {
                format = "Unsupported archive"
                warnings += "7z / RARなどの形式はまだ展開・解析に対応していません。"
            }
            "JSON" -> {
                format = "JSON metadata"
                absorb(parseJson(readLimited(FileInputStream(file), MAX_MANIFEST_BYTES)))
                manifestPath = source.displayName
            }
            "XML" -> {
                format = "XML metadata"
                absorb(parseXml(readLimited(FileInputStream(file), MAX_MANIFEST_BYTES)))
                manifestPath = source.displayName
            }
            "APK" -> {
                format = "Android APK"
                @Suppress("DEPRECATION")
                val packageInfo = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                if (packageInfo != null) {
                    modName = packageInfo.applicationInfo?.loadLabel(context.packageManager)?.toString()
                    version = packageInfo.versionName
                    author = packageInfo.packageName
                    components += "Package: ${packageInfo.packageName}"
                    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        packageInfo.longVersionCode
                    } else {
                        @Suppress("DEPRECATION")
                        packageInfo.versionCode.toLong()
                    }
                    components += "Version code: $versionCode"
                } else {
                    warnings += "APKとして解析できませんでした。ファイルが破損しているか、APKではない可能性があります。"
                }
            }
            else -> {
                val prefix = readPrefix(file, MAX_PE_BYTES)
                val pe = inspectPe(prefix)
                if (pe.isPe) {
                    format = "Windows PE binary"
                    architecture = pe.architecture
                    managedAssembly = pe.managed
                    components += if (pe.managed == true) ".NET / CLR managed assembly" else "Native PE binary"
                    warnings += "PE形式を検出しました。Androidでの実行互換性は確認されていません。"
                } else {
                    format = "Unknown file"
                    warnings += "対応するメタデータ形式を検出できませんでした。"
                }
            }
        }

        if (modName == null && version == null && author == null && gameVersion == null && loader == null && source.fileType !in setOf("DLL", "ZIP", "ARCHIVE", "APK")) {
            warnings += "MOD名・バージョンなどの情報を読み取れませんでした。"
        }
        if (gameVersion == null) warnings += "対象ゲームのバージョン情報は不明です。互換性は未確認です。"

        return ModMetadata(
            fileId = source.id,
            analyzedAt = System.currentTimeMillis(),
            detectedFormat = format,
            modName = modName,
            version = version,
            author = author,
            gameVersion = gameVersion,
            loader = loader,
            architecture = architecture,
            managedAssembly = managedAssembly,
            manifestPath = manifestPath,
            detectedComponents = components.joinToString("\n"),
            warnings = warnings.joinToString("\n"),
            modId = modId,
            dependenciesJson = dependenciesJson
        )
    }

    private fun parseJson(bytes: ByteArray): Map<String, String> {
        return try {
            val root = JSONObject(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
            val keys = linkedMapOf(
                "name" to setOf("name", "modname", "displayname", "title"),
                "version" to setOf("version", "modversion"),
                "author" to setOf("author", "authors", "creator", "maintainer"),
                "gameVersion" to setOf("gameversion", "amongusversion", "targetgameversion", "supportedgameversion"),
                "loader" to setOf("loader", "modloader", "framework")
            )
            val result = mutableMapOf<String, String>()
            keys.forEach { (output, aliases) ->
                findJsonValue(root, aliases)?.let { result[output] = it }
            }
            findJsonValue(root, setOf("id", "modid", "packageid", "guid"))
                ?.let { result["modId"] = it }
            findJsonNode(root, setOf("dependencies"))?.let { node ->
                result["dependenciesJson"] = serializeJsonDependencies(node)
            }
            findJsonNode(root, setOf("conflicts", "conflictswith", "incompatiblewith", "incompatiblemods"))
                ?.let { node ->
                    val names = serializeJsonDependencyNames(node)
                    if (names.isNotBlank()) result["conflicts"] = names
                }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun findJsonNode(value: Any?, aliases: Set<String>, depth: Int = 0): Any? {
        if (depth > 5) return null
        when (value) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key.lowercase(Locale.ROOT) in aliases) return value.opt(key)
                }
                val nested = value.keys()
                while (nested.hasNext()) {
                    val result = findJsonNode(value.opt(nested.next()), aliases, depth + 1)
                    if (result != null) return result
                }
            }
            is JSONArray -> for (index in 0 until value.length()) {
                val result = findJsonNode(value.opt(index), aliases, depth + 1)
                if (result != null) return result
            }
        }
        return null
    }

    private fun serializeJsonDependencies(value: Any?): String {
        val result = JSONArray()
        fun add(item: Any?, fallbackName: String? = null) {
            if (result.length() >= MAX_DEPENDENCIES) return
            when (item) {
                is String -> {
                    val name = item.trim().ifBlank { fallbackName.orEmpty() }
                    if (name.isNotBlank()) result.put(JSONObject().put("name", name.take(MAX_FIELD_LENGTH)))
                }
                is JSONObject -> {
                    val name = listOf("name", "id", "modId", "dependency")
                        .firstNotNullOfOrNull { key -> item.optString(key).trim().takeIf { it.isNotBlank() && it != "null" } }
                        ?: fallbackName.orEmpty()
                    if (name.isNotBlank()) {
                        val version = listOf("version", "range", "versionRange")
                            .firstNotNullOfOrNull { key -> item.optString(key).trim().takeIf { it.isNotBlank() && it != "null" } }
                            .orEmpty()
                        result.put(
                            JSONObject()
                                .put("name", name.take(MAX_FIELD_LENGTH))
                                .put("version", version.take(150))
                                .put("optional", item.optBoolean("optional", false))
                        )
                    }
                }
            }
        }
        when (value) {
            is JSONArray -> for (index in 0 until minOf(value.length(), MAX_DEPENDENCIES)) add(value.opt(index))
            is JSONObject -> {
                val looksLikeSingleDependency = listOf("name", "id", "modId", "dependency").any { value.has(it) }
                if (looksLikeSingleDependency) add(value) else {
                    val keys = value.keys()
                    while (keys.hasNext() && result.length() < MAX_DEPENDENCIES) {
                        val key = keys.next()
                        val item = value.opt(key)
                        if (item is String) {
                            result.put(JSONObject().put("name", key.take(MAX_FIELD_LENGTH)).put("version", item.take(150)))
                        } else add(item, key)
                    }
                }
            }
            is String -> add(value)
        }
        return result.toString()
    }

    private fun serializeJsonDependencyNames(value: Any?): String {
        val serialized = JSONArray(serializeJsonDependencies(value))
        return buildList {
            for (index in 0 until serialized.length()) {
                val name = serialized.optJSONObject(index)?.optString("name")?.trim().orEmpty()
                if (name.isNotBlank()) add(name.take(MAX_FIELD_LENGTH))
            }
        }.distinct().joinToString("\n")
    }

    private fun findJsonValue(value: Any?, aliases: Set<String>, depth: Int = 0): String? {
        if (depth > 5) return null
        when (value) {
            is JSONObject -> {
                val names = value.keys()
                while (names.hasNext()) {
                    val key = names.next()
                    val item = value.opt(key)
                    if (key.lowercase(Locale.ROOT) in aliases) {
                        val text = jsonValueToString(item)
                        if (!text.isNullOrBlank()) return text.take(MAX_FIELD_LENGTH)
                    }
                }
                val nested = value.keys()
                while (nested.hasNext()) {
                    val result = findJsonValue(value.opt(nested.next()), aliases, depth + 1)
                    if (!result.isNullOrBlank()) return result
                }
            }
            is JSONArray -> for (index in 0 until value.length()) {
                val result = findJsonValue(value.opt(index), aliases, depth + 1)
                if (!result.isNullOrBlank()) return result
            }
        }
        return null
    }

    private fun jsonValueToString(value: Any?): String? = when (value) {
        null, JSONObject.NULL -> null
        is JSONArray -> (0 until value.length()).mapNotNull { value.optString(it).takeIf(String::isNotBlank) }.joinToString(", ")
        is JSONObject -> null
        else -> value.toString().trim()
    }

    private fun parseXml(bytes: ByteArray): Map<String, String> {
        val aliases = mapOf(
            "name" to setOf("name", "modname", "displayname", "title"),
            "version" to setOf("version", "modversion"),
            "author" to setOf("author", "authors", "creator", "maintainer"),
            "gameVersion" to setOf("gameversion", "amongusversion", "targetgameversion", "supportedgameversion"),
            "loader" to setOf("loader", "modloader", "framework"),
            "modId" to setOf("id", "modid", "packageid", "guid")
        )
        val found = mutableMapOf<String, String>()
        val dependencies = JSONArray()
        val conflicts = linkedSetOf<String>()
        return try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var event = parser.eventType
            while (
                event != XmlPullParser.END_DOCUMENT &&
                (found.size < aliases.size || dependencies.length() < MAX_DEPENDENCIES || conflicts.size < MAX_CONFLICTS)
            ) {
                if (event == XmlPullParser.START_TAG) {
                    val tag = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                    if (tag in CONFLICT_XML_TAGS && conflicts.size < MAX_CONFLICTS) {
                        val nameAttribute = parser.getAttributeValue(null, "name")
                            ?: parser.getAttributeValue(null, "id")
                            ?: parser.getAttributeValue(null, "modId")
                        val conflictName = (nameAttribute ?: parser.nextText()).trim()
                        if (conflictName.isNotBlank()) conflicts += conflictName.take(MAX_FIELD_LENGTH)
                    } else if (tag == "dependency" && dependencies.length() < MAX_DEPENDENCIES) {
                        val nameAttribute = parser.getAttributeValue(null, "name")
                            ?: parser.getAttributeValue(null, "id")
                            ?: parser.getAttributeValue(null, "modId")
                        val version = (parser.getAttributeValue(null, "version")
                            ?: parser.getAttributeValue(null, "range")
                            ?: parser.getAttributeValue(null, "versionRange")).orEmpty()
                        val optional = parser.getAttributeValue(null, "optional")?.toBooleanStrictOrNull() ?: false
                        val name = (nameAttribute ?: parser.nextText()).trim()
                        if (name.isNotBlank()) {
                            dependencies.put(
                                JSONObject().put("name", name.take(MAX_FIELD_LENGTH))
                                    .put("version", version.take(150)).put("optional", optional)
                            )
                        }
                    } else {
                        val target = aliases.entries.firstOrNull { tag in it.value }?.key
                        if (target != null && target !in found) {
                            val value = parser.nextText().trim()
                            if (value.isNotBlank()) found[target] = value.take(MAX_FIELD_LENGTH)
                        }
                    }
                }
                event = parser.next()
            }
            if (dependencies.length() > 0) found["dependenciesJson"] = dependencies.toString()
            if (conflicts.isNotEmpty()) found["conflicts"] = conflicts.joinToString("\n")
            found
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun readPrefix(file: File, limit: Int): ByteArray = FileInputStream(file).use { readLimited(it, limit) }

    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray {
        input.use { source ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            var total = 0
            while (total < limit) {
                val read = source.read(buffer, 0, minOf(buffer.size, limit - total))
                if (read < 0) break
                if (read == 0) continue
                output.write(buffer, 0, read)
                total += read
            }
            return output.toByteArray()
        }
    }

    private fun inspectPe(bytes: ByteArray): PeAssemblyInspection =
        ManagedAssemblyInspector.inspect(bytes)

    companion object {
        private const val MAX_PE_BYTES = 2 * 1024 * 1024
        private const val MAX_ASSEMBLY_EVIDENCE_CHARS = 32 * 1024
        private const val MAX_ASSEMBLY_REFERENCES_TO_SAVE = 64
        private const val MAX_DLLS_TO_INSPECT = 16
        private const val MAX_SOURCE_FILES = 120
        private const val MAX_CSHARP_SOURCE_BYTES = 96 * 1024
        private const val MAX_PROJECT_SOURCE_BYTES = 192 * 1024
        private const val MAX_SOLUTION_SOURCE_BYTES = 64 * 1024
        private const val MAX_SOURCE_TOTAL_BYTES = 3 * 1024 * 1024
        private const val MAX_MANIFEST_BYTES = 512 * 1024
        private const val MAX_TOTAL_METADATA_BYTES = 2 * 1024 * 1024
        private const val MAX_ZIP_SCAN_BYTES = 64L * 1024L * 1024L
        private const val MAX_ARCHIVE_ENTRIES = 5000
        private const val MAX_FIELD_LENGTH = 500
        private const val MAX_DEPENDENCIES = 500
        private const val MAX_CONFLICTS = 500
        private val CONFLICT_XML_TAGS = setOf("conflict", "incompatible", "incompatiblewith")
        private val JSON_MANIFEST_NAMES = setOf("mod.json", "manifest.json", "modinfo.json", "about.json", "metadata.json", "plugin.json", "package.json")
        private val XML_MANIFEST_NAMES = setOf("mod.xml", "manifest.xml", "metadata.xml")
    }
}
