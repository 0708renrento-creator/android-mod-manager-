# Build status and release notes

Current source line: Phase 8 (0.8.0-phase8).

## Latest verified build
- Result: **success**
- Source commit: `ff3da4d0a4acc53a3a8808935165a1c4e78a3f9c`
- GitHub Actions run: [53157405763](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53157405763)
- Checks: all JVM unit tests, Debug APK assembly, and artifact upload passed.
- APK artifact: `android-mod-manager-debug-apk` (artifact ID `18408956874`)
- APK size: 17,197,362 bytes
- APK SHA-256: `69e82cbcd031c0a78ae8683cdcea88bdb9cbe1f12be98dcae2eaa1286d1c887f`
- Build ZIP SHA-256: `b8e346c4886ce73136f4323d7033bb3ce4f2b69b907185e69cc4a46e562ed334`
- Package version: `0.7.0-phase7` (Debug build)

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
- Persisted cache history avoids repeated downloads of the same source release asset.
- Automatic asset caching uses a separate WorkManager task with unmetered-network and storage-not-low constraints.
- Insert-if-absent import transaction prevents duplicate rows during concurrent imports.
- Room migration v5-to-v6 adds new tables and preference while retaining all existing files, profiles, and metadata.

## Phase 8 — Dependency resolution
- Local library lookup distinguishes missing dependencies from available-but-not-profiled dependencies.
- Recursively finds transitive dependencies with a visited-file guard to prevent dependency cycles.
- Offers profile insertion only for a single, locally present candidate whose version constraint is satisfied.
- Ambiguous, unknown-version, and unsupported range cases are not auto-selected.
- Supports exact versions, prerelease ordering, comparison sets, caret/tilde ranges, interval ranges, and x/* wildcards.
- No database migration was required.

## Validation limitations
- The latest source commit passed JVM unit tests, Debug APK assembly, and artifact upload.
- Compilation and JVM unit tests do not replace physical-device testing.
- Existing-device database migration, Android Keystore token handling, private-repository access, background scheduling, and file downloads need real-device verification.
- Compatibility diagnostics inspect declared metadata only; a clean report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
