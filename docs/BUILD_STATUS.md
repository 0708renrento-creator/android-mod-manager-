# Build status and release notes

Current source line: Phase 10 (0.10.0-phase10).

## Latest verified build
- Result: **success**
- Source commit: \`6337e207397045e92b8f1674c94ac2d341066e6c\`
- GitHub Actions run: [53165425925](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53165425925)
- Checks: all JVM unit tests, Debug APK assembly, and artifact upload passed.
- APK artifact: \`android-mod-manager-debug-apk\` (artifact ID \`18412332053\`)
- APK size: 17,230,134 bytes
- APK SHA-256: \`45123dcf3dafd2a4f7a689dfe3ee720b8ea48869ac1d6d4c2993a19f896c6eb9\`
- Build ZIP size: 16,753,558 bytes
- Build ZIP SHA-256: \`a8eb9f49faa5877db82182d815d75de13aac8e969f781f52acc65c43e863f487\`
- Package version: \`0.10.0-phase10\` (Debug build)

## Phase 10 — Conflict diagnostics and backup reliability
- Reads explicit conflict / incompatibility declarations from recognized JSON and XML manifest fields.
- Blocks only exact identity matches against another MOD selected in the same profile; no fuzzy matching.
- Persists declarations in existing \`detectedComponents\` metadata text. No Room migration was required.
- Enforces a 2 GB aggregate backup ceiling matching restore, validates each source file's size and SHA-256, and checks backup format version before restore.
- Concurrent duplicate local imports now return the existing record instead of reporting a database uniqueness error.
- Private repository 404 responses preserve last known release details and surface a permission/release warning; public no-release responses clear stale release details.
- Added regression tests for exact conflict matching, missing selected targets, checked backup stream copying, size/hash rejection, and private/public release cache handling.

## Phase 9 — Dependency graph
- Adds a collapsible profile dependency map for direct and transitive dependencies.
- Shows profile membership, local-only files, missing dependencies, ambiguous candidates, version mismatch, unknown state, optional edges, and cycles.
- Graph generation is read-only and bounded to 500 nodes / 1,000 edges.
- No database migration was required.

## Build configuration
- Workflow: \`.github/workflows/android-build.yml\`
- JDK: 17
- Gradle: 8.9
- Android compile SDK: 35
- Output: \`app/build/outputs/apk/debug/app-debug.apk\`
- Unit tests run before APK assembly; failed tests prevent artifact upload.

## Validation limitations
- CI compilation and JVM unit tests do not replace physical-device testing.
- Existing-device database migration, Android Keystore token handling, private-repository access, background scheduling, file downloads, backup/restore through Android document providers, and runtime behavior still require device verification.
- Conflict and dependency diagnostics inspect declared metadata only. A clean report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
