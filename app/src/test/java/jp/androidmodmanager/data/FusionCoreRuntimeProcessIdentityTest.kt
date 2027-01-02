package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreRuntimeProcessIdentityTest {
    @Test
    fun buildsExpectedPrivateRuntimeProcessName() {
        assertEquals(
            "jp.androidmodmanager.phase38:fusion_runtime",
            FusionCoreRuntimeProcessIdentity.processName("jp.androidmodmanager.phase38")
        )
    }

    @Test
    fun detectsOnlyTheExactRuntimeProcess() {
        assertTrue(
            FusionCoreRuntimeProcessIdentity.isRunning(
                "jp.androidmodmanager.phase38",
                listOf(
                    "jp.androidmodmanager.phase38",
                    "jp.androidmodmanager.phase38:fusion_runtime"
                )
            )
        )
        assertFalse(
            FusionCoreRuntimeProcessIdentity.isRunning(
                "jp.androidmodmanager.phase38",
                listOf(
                    "jp.androidmodmanager.phase38",
                    "jp.androidmodmanager.phase38:other"
                )
            )
        )
    }
}
