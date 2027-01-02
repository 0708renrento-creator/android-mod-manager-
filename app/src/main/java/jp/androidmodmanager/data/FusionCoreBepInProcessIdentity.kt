package jp.androidmodmanager.data

/**
 * The process identity passed to BepInExFusion for Among Us on Android.
 *
 * BepInExFusion calls ProcessName.Replace(".exe", "") before comparing a plugin's
 * BepInProcess filter with Paths.ProcessName.
 */
internal object FusionCoreBepInProcessIdentity {
    const val EXECUTABLE_FILE_NAME = "Among Us.exe"
    const val PROCESS_NAME = "Among Us"

    fun matches(filter: String): Boolean {
        // Match BepInExFusion's exact, case-sensitive suffix replacement.
        val normalized = filter.replace(".exe", "")
        return normalized.equals(PROCESS_NAME, ignoreCase = true)
    }
}
