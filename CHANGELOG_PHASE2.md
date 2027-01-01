# Phase 2 changelog

## Added
- PE/DLL static metadata inspection (architecture and CLR directory indicator).
- ZIP package listing and bounded manifest discovery.
- JSON/XML common MOD metadata extraction.
- APK package metadata inspection.
- Room metadata persistence and v1-to-v2 migration.
- UI for analysis status and metadata.

## Safety and limits
- No imported binary is executed.
- ZIP manifest reads are bounded by entry count, per-entry size, and total bytes.
- Unknown compatibility remains explicitly unknown.
- This release does not apply or load mods into Among Us.
