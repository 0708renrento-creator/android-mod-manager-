# Build status and release notes

Current source line: Phase 10 (0.10.0-phase10).

## Latest verified build
- Result: pending
- Source commit: pending
- GitHub Actions run: pending
- Checks: JVM unit tests, Debug APK assembly, artifact upload.
- Package version: \`0.10.0-phase10\` (Debug build)

## Phase 10 — Conflict diagnostics and backup reliability
- Reads explicit conflict / incompatibility declarations from recognized JSON and XML manifest fields.
- Blocks only exact identity matches against another MOD selected in the same profile; no fuzzy matching.
- Persists declarations in existing \`detectedComponents\` metadata text. No Room migration.
- Enforces a 2 GB aggregate backup ceiling matching restore, validates each source file's size and SHA-256, and checks backup format version before restore.
- Concurrent duplicate local imports now return the existing record instead of reporting a database uniqueness error.
- Private repository 404 responses preserve last known release details and surface a permission/release warning; public no-release responses clear stale release details.

## Previous verified build — Phase 9
- Result: **success**
- Source commit: \`c10eca3f3499860069d7b4ea6e77bae468ee78ea\`
- GitHub Actions run: [53163405700](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53163405700)
- Checks: JVM unit tests, Debug APK assembly, artifact upload.
- APK artifact ID: \`18411780367\`
- APK SHA-256: \`f2ec0ede7d4b10327748a2754fa182da36481d6eaa2338444e1e18c0943ae397\`
- Build ZIP SHA-256: \`10e4656031daec5c9c0abfc85015ab3f9d9f3de7a58b44286fbd01ce9cc97b4e\`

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
- Compatibility diagnostics inspect declared metadata only; a clean report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
