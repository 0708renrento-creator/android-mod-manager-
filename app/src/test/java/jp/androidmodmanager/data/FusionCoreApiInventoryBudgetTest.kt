package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreApiInventoryBudgetTest {
    @Test
    fun acceptsInventoryWhileAllAggregateLimitsAreRespected() {
        val budget = FusionCoreApiInventoryBudget(
            maxTypeReferences = 4,
            maxMemberReferences = 5,
            maxTypeDefinitions = 3,
            maxMemberDefinitions = 8
        )

        assertTrue(budget.tryReserve(2, 3, listOf(type("A", methods = 2, fields = 1))))
        assertTrue(budget.tryReserve(2, 2, listOf(type("B", methods = 2, fields = 1))))

        assertEquals(4, budget.retainedTypeReferences)
        assertEquals(5, budget.retainedMemberReferences)
        assertEquals(2, budget.retainedTypeDefinitions)
        assertEquals(6, budget.retainedMemberDefinitions)
    }

    @Test
    fun rejectsWholeAssemblyWhenAnyAggregateLimitWouldBeExceeded() {
        val budget = FusionCoreApiInventoryBudget(
            maxTypeReferences = 4,
            maxMemberReferences = 5,
            maxTypeDefinitions = 3,
            maxMemberDefinitions = 5
        )
        assertTrue(budget.tryReserve(2, 2, listOf(type("A", methods = 1))))

        assertFalse(budget.tryReserve(2, 2, listOf(type("B", methods = 5))))

        // A rejected reservation consumes none of the remaining capacity.
        assertTrue(budget.tryReserve(2, 2, listOf(type("C", methods = 3))))
        assertEquals(4, budget.retainedTypeReferences)
        assertEquals(4, budget.retainedMemberReferences)
        assertEquals(2, budget.retainedTypeDefinitions)
        assertEquals(4, budget.retainedMemberDefinitions)
    }

    @Test
    fun rejectsNegativeCounts() {
        val budget = FusionCoreApiInventoryBudget()
        assertFalse(budget.tryReserve(-1, 0, emptyList()))
        assertEquals(0, budget.retainedTypeReferences)
    }

    private fun type(
        name: String,
        methods: Int = 0,
        fields: Int = 0
    ) = AssemblyTypeDefinitionEvidence(
        fullName = name,
        methodNames = emptyList(),
        fieldNames = emptyList(),
        methods = List(methods) { AssemblyMethodDefinitionEvidence("M$it", null, true) },
        fields = List(fields) { AssemblyFieldDefinitionEvidence("F$it", null, true) }
    )
}
