# Build status and release notes

Current source line: Phase 8 (0.8.0-phase8).

## Latest verified build
- Result: **success**
- Source commit: `5103d052e568f701da99379729d2cc43d07d53cb`
- GitHub Actions run: [53159086033](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53159086033)
- Checks: all JVM unit tests, Debug APK assembly, and artifact upload passed.
- APK artifact: `android-mod-manager-debug-apk` (artifact ID `18409825766`)
- APK size: 17,213,746 bytes
- APK SHA-256: `fd9e1272140aaf161d60c4ca3455fec87707dcff0a5fab7497afc0ae9e463f96`
- Build ZIP size: 16,728,018 bytes
- Build ZIP SHA-256: `b4e35c6278708742cbb55ea5333207fb5f51128fef4f1aa8f6729981852ee209`
- Package version: `0.8.0-phase8` (Debug build)

## Build configuration
- Workflow: `.github/workflows/android-build.yml`
- JDK: 17
- Gradle: 8.9
- Android compile SDK: 35
- Output: `app/build/outputs/apk/debug/app-debug.apk`
- Unit tests run before APK assembly; failed tests prevent artifact upload.

## Phase 7 — Safe automatic release caching
- Per-repository automatic release asset caching, disabled by default.
- Only valid GitHub SHA-256-verified ZIP assets are eligible.
- Limits: 200 MB per asset, 3 assets / 400 MB per repository run, 1 GB GitHub-import storage cap.
- Persisted cache history avoids repeated downloads of the same source release asset.
- Automatic asset caching uses a separate WorkManager task with unmetered-network and storage-not-low constraints.
- Insert-if-absent import transaction prevents duplicate rows during concurrent imports.
- Room migration v5-to-v6 adds new tables and preference while retaining all existing files, profiles, and metadata.

## Phase 8 — Dependency resolution
- Local library lookup distinguishes missing dependencies from available-but-not-profiled dependencies.
- Recursively finds transitive dependencies with a visited-file guard to prevent dependency cycles.
- Offers profile insertion only for a single, locally present candidate whose dependency version constraint is satisfied.
- Known game-version mismatches, conflicting loader declarations, and Windows DLL candidates are excluded from suggestions.
- Ambiguous, unknown-version, and unsupported range cases are not auto-selected.
- Supports exact versions, prerelease ordering, comparison sets, caret/tilde ranges, interval ranges, and x/star wildcards.
- Adds profile dependencies only inside this manager; no game files are modified and no imported binary is executed.
- No database migration was required.

## Validation limitations
- The latest source commit passed JVM unit tests, Debug APK assembly, and artifact upload.
- Compilation and JVM unit tests do not replace physical-device testing.
- Existing-device database migration, Android Keystore token handling, private-repository access, background scheduling, and file downloads need real-device verification.
- Compatibility diagnostics inspect declared metadata only; a clean report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
