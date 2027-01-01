# Build status and release notes

Current source line: Phase 9 (0.9.0-phase9).

## Latest verified build
- Result: **success**
- Source commit: `c10eca3f3499860069d7b4ea6e77bae468ee78ea`
- GitHub Actions run: [53163405700](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53163405700)
- Checks: all JVM unit tests, Debug APK assembly, and artifact upload passed.
- APK artifact: `android-mod-manager-debug-apk` (artifact ID `18411780367`)
- APK size: 17,230,130 bytes
- APK SHA-256: `f2ec0ede7d4b10327748a2754fa182da36481d6eaa2338444e1e18c0943ae397`
- Build ZIP size: 16,744,452 bytes
- Build ZIP SHA-256: `10e4656031daec5c9c0abfc85015ab3f9d9f3de7a58b44286fbd01ce9cc97b4e`
- Package version: `0.9.0-phase9` (Debug build)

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

## Phase 9 — Dependency graph
- Adds a collapsible dependency map to profile diagnostics, showing direct and transitive declared relationships.
- Marks dependencies as in-profile, locally available but not added, missing, ambiguous, version-mismatched, or unknown.
- Flags circular references without expanding them indefinitely; optional dependencies are labeled and remain optional.
- Graph generation is read-only and bounded to 500 nodes / 1,000 edges.
- Adds unit coverage for transitive edges, cycle detection, missing and optional dependencies, and ambiguous candidates.
- No Room/database migration was required; existing files, profiles, and analysis records are preserved.

## Validation limitations
- Phase 9 source commit `c10eca3f3499860069d7b4ea6e77bae468ee78ea` passed JVM unit tests, Debug APK assembly, and artifact upload.
- Compilation and JVM unit tests do not replace physical-device testing.
- Existing-device database migration, Android Keystore token handling, private-repository access, background scheduling, and file downloads need real-device verification.
- Compatibility diagnostics inspect declared metadata only; a clean report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
