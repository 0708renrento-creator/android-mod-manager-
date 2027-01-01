# Build status and release notes

Current source line: Phase 5 (0.5.0-phase5).

## CI build
- Workflow: `.github/workflows/android-build.yml`
- JDK: 17
- Gradle: 8.9
- Android compile SDK: 35
- Required SDK packages: `platform-tools`, `platforms;android-35`, and `build-tools;35.0.0`
- Output: `app/build/outputs/apk/debug/app-debug.apk`
- GitHub Actions artifact: `android-mod-manager-debug-apk`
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
- Add JVM unit tests for unknown metadata, Windows DLL incompatibility, loader conflicts, missing/optional dependencies, and game-version mismatch.

## Validation status
- Phase 5 GitHub Actions build and unit-test result: pending.
- No physical-device UI test or actual Phase 4 database migration test has been performed.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
- Compatibility diagnostics inspect declared metadata only; a clean report is not a runtime guarantee.
