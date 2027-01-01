# Build status and release notes

Current source line: Phase 2 (0.2.0-phase2).

## CI build
- Workflow: `.github/workflows/android-build.yml`
- JDK: 17
- Gradle: 8.9
- Android compile SDK: 35
- Required SDK packages: `platform-tools`, `platforms;android-35`, and `build-tools;35.0.0`
- Output: `app/build/outputs/apk/debug/app-debug.apk`
- GitHub Actions artifact: `android-mod-manager-debug-apk`

## Scope
The current app imports and organizes files, computes SHA-256 hashes, safely extracts ZIP archives, and reads static metadata from APK, DLL/PE, JSON, and XML files. It does not execute imported binaries, install APKs, patch Among Us, or inject code into another process.

A green CI build confirms that the Android project compiles. It does not replace installation and runtime testing on physical Android devices.


## Phase 3
- Added installed Android Among Us package check, version display, and launch action.
- Added SAF export for managed files.
- Added explicit compatibility notices for PC DLL vs Android game.
- The app does not write to another app's private storage or execute/import code into the game.


## Phase 4
- Local profile management and profile membership.
- ZIP profile backup and integrity-checked restore.
- Room database v2-to-v3 migration.
- Backup restoration never writes to Among Us data or executes imported files.
