package jp.androidmodmanager.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreBepInProcessIdentityTest {
    @Test
    fun matchesSuperNewRolesAmongUsExeFilter() {
        assertTrue(FusionCoreBepInProcessIdentity.matches("Among Us.exe"))
        assertTrue(FusionCoreBepInProcessIdentity.matches("Among Us"))
        assertTrue(FusionCoreBepInProcessIdentity.matches("AMONG US.EXE"))
    }

    @Test
    fun doesNotMatchNativeLibraryBasenameOrOtherGames() {
        assertFalse(FusionCoreBepInProcessIdentity.matches("libil2cpp.so"))
        assertFalse(FusionCoreBepInProcessIdentity.matches("libil2cpp"))
        assertFalse(FusionCoreBepInProcessIdentity.matches("Other Game.exe"))
    }

    @Test
    fun logicalExecutableBasenameMatchesBepInProcessNormalization() {
        val processName = FusionCoreBepInProcessIdentity.EXECUTABLE_FILE_NAME
            .substringAfterLast('/')
            .substringBeforeLast('.')
        assertTrue(FusionCoreBepInProcessIdentity.matches(processName))
    }
}
