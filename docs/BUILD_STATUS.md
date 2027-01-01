# Build status and release notes

Current source line: Phase 6 (0.6.0-phase6).

## Latest verified build
- Result: **success**
- Source commit: `eb8523b968e3a7788c86a2c97d82e752ebb442f7`
- GitHub Actions run: [53153911763](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53153911763)
- Checks: JVM unit tests, Debug APK assembly, and artifact upload all passed.
- APK artifact: `android-mod-manager-debug-apk`
- APK size: 16,662,588 bytes
- APK SHA-256: `abcb69dc5480e92815eb80dea8d54ef6cc63bee429a9b838f0623f02b3f2a99f`
- Package version: `0.5.0-phase5` (Debug build)

## Build configuration
- Workflow: `.github/workflows/android-build.yml`
- JDK: 17
- Gradle: 8.9
- Android compile SDK: 35
- Required SDK packages: `platform-tools`, `platforms;android-35`, and `build-tools;35.0.0`
- Output: `app/build/outputs/apk/debug/app-debug.apk`
- Unit tests run before APK assembly; failed tests prevent artifact upload.

## Phase 1
- Import, store, hash, classify, search, export, and delete files.
- ZIP extraction includes path traversal protection, entry limits, and expanded-size limits.

## Phase 2
- Static metadata inspection for APK, DLL/PE, ZIP, JSON, and XML.
- No imported binary or assembly is loaded or executed.
- Unknown compatibility values remain unknown rather than guessed.

## Phase 3
- Detect installed Android Among Us package, show version, and launch the official app.
- Export managed files through Android Storage Access Framework.
- No writes to Among Us private data and no DLL injection.

## Phase 4
- Local profile management and profile membership.
- ZIP profile backup and integrity-checked restore.
- Room database v2-to-v3 migration.
- Backup restoration never writes to Among Us data or executes imported files.

## Phase 5
- Extract MOD IDs and dependency declarations from recognized, bounded JSON/XML manifests.
- Diagnose known game-version mismatch, duplicate MOD identity, conflicting loader declarations, missing required dependencies, and dependency version mismatch.
- Distinguish Compatible, Incompatible, and Unknown; optional dependencies produce warnings.
- Room database v3-to-v4 migration adds MOD ID and dependency metadata while preserving existing records.
- JVM unit tests cover missing metadata, Windows DLL incompatibility, loader conflicts, required/optional dependencies, and game-version mismatch.

## Validation limitations
- Successful compilation and JVM unit tests do not replace physical-device testing.
- Installation, real v3 database migration on an existing device, backup/restore operations on device, and app behavior across Android versions have not been physically verified.
- Compatibility diagnostics inspect declared metadata only; a clean report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.

## Phase 6 — GitHub sources and releases
- Register public and private repositories using the GitHub REST API.
- Encrypt fine-grained read-only token storage with AES/GCM and Android Keystore.
- Retrieve the latest published stable release; drafts and prereleases are excluded.
- Schedule network-constrained release checks at six-hour intervals with WorkManager.
- Download selected release assets on user request and verify GitHub SHA-256 digests when present.
- Store release origin, tag, and integrity-verification status with imported files.
- Private repository access, real token handling, release downloads, and device execution are not physically tested yet.
