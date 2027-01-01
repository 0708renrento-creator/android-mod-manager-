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


# Phase 3 additions
- Detect installed Among Us Android package `com.innersloth.spacemafia` using targeted package visibility.
- Show installed version and offer a launch button.
- Add SAF-based export to a user-selected document destination.
- Display platform-specific warnings for Windows DLL, APK, ZIP, JSON, and XML files.
- No access to or modification of the game app's private storage.


# Phase 4 additions
- Added Room entities for local MOD profiles and profile-file relationships.
- Added database v2-to-v3 migration without clearing imported files or analysis metadata.
- Added profile creation, selection, app-local default profile, and file membership management.
- Added profile ZIP backup and integrity-checked restore.
- Restore verifies the backup format, declared item list, safe archive paths, file sizes, and SHA-256 before registering restored files.
- Existing imports are reused by SHA-256; only missing files are copied into the app's private storage.
