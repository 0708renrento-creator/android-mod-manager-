# Build status and release notes

Current source line: Phase 7 (0.7.0-phase7).

## Latest verified build before Phase 7
- Result: **success**
- Source commit: `2ab97ddd41524167d627ce1476dcb469ee0e425e` (Phase 6)
- GitHub Actions run: [53155621005](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53155621005)
- Checks: JVM unit tests, Debug APK assembly, and artifact upload all passed.
- APK SHA-256: `7dee8d52ad7edfd99b9488c19097d5ba9809ee2518bf2b252f4086bbad8247f3`
- Package version: `0.6.0-phase6` (Debug build)
- Phase 7 validation is running in GitHub Actions; this section will be updated after that run completes.

## Build configuration
- Workflow: `.github/workflows/android-build.yml`
- JDK: 17
- Gradle: 8.9
- Android compile SDK: 35
- Output: `app/build/outputs/apk/debug/app-debug.apk`
- Unit tests run before APK assembly; failed tests prevent artifact upload.

## Phase 7 changes
- Per-repository automatic release asset caching, disabled by default.
- Only valid GitHub SHA-256-verified ZIP assets are eligible.
- Limits: 200 MB per asset, 3 assets / 400 MB per repository run, 1 GB GitHub-import storage cap.
- Persisted cache history avoids repeated downloads of the same source release asset. Automatic asset caching uses a separate WorkManager task with unmetered-network and storage-not-low constraints.
- Insert-if-absent import transaction prevents duplicate rows during concurrent imports.
- Room migration v5-to-v6 adds new tables and preference while retaining all existing files, profiles, and metadata.

## Validation limitations
- Compilation and JVM unit tests do not replace physical-device testing.
- Existing-device database migration, Android Keystore token handling, private-repository access, background scheduling, and file downloads need real-device verification.
- Compatibility diagnostics inspect declared metadata only; a clean report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
