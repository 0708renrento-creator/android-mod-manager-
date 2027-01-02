package jp.androidmodmanager.data

import java.util.Locale

/** Device/runtime compatibility checks for the AUMOD package target. */
internal object AumodRuntimeCompatibility {
    fun supportsDeviceAbis(deviceAbis: Collection<String>, manifestAbis: Collection<String>): Boolean {
        val supportedAbi = AumodPackageInspector.SUPPORTED_ABI
        return deviceAbis.any { it.equals(supportedAbi, ignoreCase = true) } &&
            manifestAbis.any { it.equals(supportedAbi, ignoreCase = true) }
    }
}

/**
 * Package folder names are content identities, not display-name identities.
 * A full SHA-256 avoids the 32-bit prefix collision that could merge two installs
 * into one ownership record or make one package invisible to coexistence checks.
 */
internal object FusionCorePackageIdentity {
    fun rootPath(archiveSha256: String): String {
        val normalized = archiveSha256.lowercase(Locale.ROOT)
        require(normalized.matches(Regex("[a-f0-9]{64}"))) {
            "MODパッケージのSHA-256が正しくありません"
        }
        return "mod-$normalized"
    }

    /**
     * Reproduces the pre-Phase-31 package folder name so existing installs can be
     * recognized without moving, overwriting, or silently duplicating their files.
     */
    fun legacyRootPath(displayName: String, archiveSha256: String): String {
        val normalized = archiveSha256.lowercase(Locale.ROOT)
        require(normalized.matches(Regex("[a-f0-9]{64}"))) {
            "MODパッケージのSHA-256が正しくありません"
        }
        val base = displayName.substringBeforeLast('.')
            .map { character ->
                if (character.isLetterOrDigit() || character == '.' || character == '_' || character == '-') {
                    character
                } else {
                    '_'
                }
            }
            .joinToString("")
            .take(64)
            .trim('_')
            .ifBlank { "AndroidMod" }
        return base + "-" + normalized.take(8)
    }
}
