package jp.androidmodmanager.data

/**
 * The exact process identity passed to BepInExFusion for Among Us on Android.
 *
 * BepInEx removes the ".exe" suffix from BepInProcess filters before comparing them
 * with Paths.ProcessName. FusionCore's native bootstrap therefore needs a logical
 * executable filename rather than the path to libil2cpp.so.
 */
internal object FusionCoreBepInProcessIdentity {
    const val EXECUTABLE_FILE_NAME = "Among Us.exe"
    const val PROCESS_NAME = "Among Us"

    fun matches(filter: String): Boolean {
        val normalized = filter.replace(".exe", "", ignoreCase = true)
        return normalized.equals(PROCESS_NAME, ignoreCase = true)
    }
}
