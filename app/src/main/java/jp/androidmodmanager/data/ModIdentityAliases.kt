package jp.androidmodmanager.data

import java.util.Locale

/** Both the stable mod identifier and human-readable name can appear in dependency manifests. */
internal fun ModMetadata.identityAliases(): Set<String> = buildSet {
    modId?.takeIf(String::isNotBlank)?.let { add(normalizeModIdentity(it)) }
    modName?.takeIf(String::isNotBlank)?.let { add(normalizeModIdentity(it)) }
}.filterTo(linkedSetOf()) { it.isNotBlank() }

internal fun normalizeModIdentity(value: String): String =
    value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
