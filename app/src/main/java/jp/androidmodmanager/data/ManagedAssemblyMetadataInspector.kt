package jp.androidmodmanager.data

/**
 * Extracts conservative runtime clues from a bounded prefix of a managed PE.
 * This is a string-evidence scanner, not a full ECMA-335 metadata reader.
 */
data class ManagedAssemblyMetadataEvidence(
    val targetFrameworkMonikers: List<String>,
    val referencedAssemblyNames: List<String>
)

object ManagedAssemblyMetadataInspector {
    private val targetFrameworkPattern = Regex(
        """(?i)\.NET(?:CoreApp|Standard|Framework),Version=v\d+(?:\.\d+){1,3}"""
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

    fun inspect(bytes: ByteArray): ManagedAssemblyMetadataEvidence {
        if (bytes.isEmpty()) return ManagedAssemblyMetadataEvidence(emptyList(), emptyList())
        val searchable = bytes.toString(Charsets.ISO_8859_1)
        val frameworks = targetFrameworkPattern.findAll(searchable)
            .map { it.value }
            .distinct()
            .take(MAX_FRAMEWORKS)
            .toList()
        val references = knownAssemblyNames.filter { searchable.contains(it, ignoreCase = true) }
        return ManagedAssemblyMetadataEvidence(frameworks, references)
    }

    private const val MAX_FRAMEWORKS = 6
}
