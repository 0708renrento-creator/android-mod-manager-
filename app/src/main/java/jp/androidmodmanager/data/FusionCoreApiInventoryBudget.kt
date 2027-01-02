package jp.androidmodmanager.data

/**
 * Bounds the API object graph retained across the whole FusionCore scan.
 * Individual DLL parsers already have per-file limits; this protects the aggregate
 * inventory when hundreds of small DLLs each sit near those limits.
 */
internal class FusionCoreApiInventoryBudget(
    private val maxTypeReferences: Int = 10_000,
    private val maxMemberReferences: Int = 20_000,
    private val maxTypeDefinitions: Int = 15_000,
    private val maxMemberDefinitions: Int = 50_000
) {
    var retainedTypeReferences: Int = 0
        private set
    var retainedMemberReferences: Int = 0
        private set
    var retainedTypeDefinitions: Int = 0
        private set
    var retainedMemberDefinitions: Int = 0
        private set

    fun tryReserve(evidence: ManagedAssemblyMetadataEvidence): Boolean =
        tryReserve(
            typeReferences = evidence.typeReferences.size,
            memberReferences = evidence.memberReferences.size,
            typeDefinitions = evidence.typeDefinitions
        )

    fun tryReserve(
        typeReferences: Int,
        memberReferences: Int,
        typeDefinitions: List<AssemblyTypeDefinitionEvidence>
    ): Boolean {
        if (typeReferences < 0 || memberReferences < 0) return false
        val typeCount = typeDefinitions.size
        val memberCount = typeDefinitions.sumOf { it.methods.size + it.fields.size }
        if (typeCount < 0 || memberCount < 0) return false

        if (retainedTypeReferences.toLong() + typeReferences > maxTypeReferences.toLong() ||
            retainedMemberReferences.toLong() + memberReferences > maxMemberReferences.toLong() ||
            retainedTypeDefinitions.toLong() + typeCount > maxTypeDefinitions.toLong() ||
            retainedMemberDefinitions.toLong() + memberCount > maxMemberDefinitions.toLong()
        ) {
            return false
        }

        retainedTypeReferences += typeReferences
        retainedMemberReferences += memberReferences
        retainedTypeDefinitions += typeCount
        retainedMemberDefinitions += memberCount
        return true
    }
}
