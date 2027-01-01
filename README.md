# Among Us MOD Manager (Android) — Phase 3

Android 8.0 (API 26) or later. Kotlin, Jetpack Compose, Room, and Android Storage Access Framework.

## Implemented

### File management (Phase 1)
- Import one or multiple files through Android's system picker.
- Store imported files in app-private storage without broad storage permissions.
- SHA-256 hashing and duplicate detection.
- Classify ZIP, APK, DLL, JSON, XML, 7z/RAR and generic files.
- ZIP extraction with path traversal protection, entry limits, and a 512 MB expanded-size limit.
- Search, list, and delete imported files and extracted folders.

### MOD metadata analysis (Phase 2)
- Inspect Windows PE headers in DLLs and identify x86, x86_64, ARM, or ARM64 machine types when possible.
- Detect the .NET CLR metadata directory in PE files without loading the assembly.
- Inspect ZIP entry names and read small, recognized JSON/XML manifest candidates without extracting or executing them.
- Read basic APK package name, app label, and version metadata.
- Parse common name, version, author, target game version, and loader fields from JSON/XML.
- Persist analysis results in Room; the schema migrates from database v1 to v2.
- Show unknown compatibility values explicitly instead of assuming a mod works
- Detect the installed Android Among Us package, show its version, and open the game
- Export imported files through Android's system document picker.

## Build

Requires JDK 17, Android SDK 35, and Gradle 8.9.

```bash
gradle --no-daemon :app:assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions builds and uploads this APK as `android-mod-manager-debug-apk` on push to `main`, pull request, or manual workflow dispatch.

## Phase 3 limits

- Game integration is limited to installed-package detection, version display, and launching the official Android app.
- PC DLL files are identified as Windows/PC files and are not applied to the Android game.
- Android app-private data is not accessed or modified. File export uses a user-selected destination.

## Important limits

This app manages and reads file metadata only. It does not install imported APKs, execute DLLs, patch Among Us, bypass anti-cheat, or inject code. A Windows DLL is not an Android plugin; detecting a .NET assembly or ARM architecture does not prove runtime compatibility. Android restricts access to another app's private data. Any future game integration requires separate technical and policy verification.

7z/RAR extraction, actual mod-loader integration, compatibility certification, profile switching, and backup/restore remain future work. Unknown files are never auto-executed.


## Phase 4 — Profiles and backups
- Create and delete local MOD profiles.
- Select a default profile inside this manager; this does not patch or activate mods in the game.
- Attach or detach imported files from each profile.
- Create profile backup ZIP files through Android's system save picker.
- Restore a manager backup ZIP after validating its manifest, file paths, declared sizes, and SHA-256 hashes.
- Reuse already imported files by hash when restoring; newly restored files are stored privately.
- Database migration v2 to v3 preserves the existing file and analysis records.

Backup restore limits: 10,000 items, 2 MB manifest, 2 GB total extracted file data. Only backups created by this app are accepted.
