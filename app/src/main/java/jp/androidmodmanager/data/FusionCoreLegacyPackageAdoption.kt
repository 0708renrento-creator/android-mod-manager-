package jp.androidmodmanager.data

import java.util.Locale

/**
 * Pure validation of whether a legacy install ownership record represents the exact
 * staged payload. Physical destination hashes are verified separately by FusionCoreIntegration.
 */
internal object FusionCoreLegacyPackageAdoption {
    fun recordMatches(
        legacyRoot: String,
        record: FusionCoreManagedInstall?,
        expectedFiles: List<PreparedFusionPluginFile>
    ): Boolean {
        if (record == null || record.rootPath != legacyRoot ||
            record.files.size != expectedFiles.size
        ) return false

        val expectedByPath = expectedFiles.associateBy {
            it.relativePath.lowercase(Locale.ROOT)
        }
        if (expectedByPath.size != expectedFiles.size) return false

        val recordedByPath = mutableMapOf<String, FusionCoreManagedFile>()
        for (recorded in record.files) {
            val prefix = "$legacyRoot/"
            if (!recorded.relativePath.startsWith(prefix)) return false
            val relative = recorded.relativePath.removePrefix(prefix)
            if (!FusionCoreInstallRegistry.isSafeRelativePath(relative)) return false
            if (recordedByPath.put(relative.lowercase(Locale.ROOT), recorded) != null) return false
        }
        if (recordedByPath.keys != expectedByPath.keys) return false

        return expectedByPath.all { (key, expected) ->
            val recorded = recordedByPath[key] ?: return@all false
            recorded.sha256.equals(expected.sha256, ignoreCase = true) &&
                recorded.sizeBytes == expected.sizeBytes
        }
    }
}
