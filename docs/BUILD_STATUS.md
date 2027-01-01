# Build status and release notes

Current source line: Phase 11 (0.11.0-phase11).

## Latest verified build
- Result: pending
- Source commit: pending
- GitHub Actions run: pending
- Checks: JVM unit tests, Debug APK assembly, artifact upload.
- Package version: \`0.11.0-phase11\` (Debug build)

## Phase 11 — Android launcher handoff and safer MOD classification
- Detects the installed Starlight Android launcher and its version; opens it or its official Play listing.
- Keeps standard Among Us launch separate and explains that local app profiles do not apply files to the game.
- Windows-native PE/DLL files remain Incompatible; managed .NET DLL candidates are Unknown until the Android build and launcher approval are verified.
- Arbitrary local files are not copied into Starlight: no documented public external file-import handoff was found, and public Starlight builds do not load unapproved mods.
- Adds regression tests for managed .NET DLLs remaining Unknown and native DLLs remaining Incompatible inside ZIPs.
- No Room database migration.

## Previous verified build — Phase 10
- Result: **success**
- Source commit: \`6337e207397045e92b8f1674c94ac2d341066e6c\`
- GitHub Actions run: [53165425925](https://github.com/0708renrento-creator/android-mod-manager-/actions/runs/53165425925)
- Checks: all JVM unit tests, Debug APK assembly, artifact upload.
- APK artifact ID: \`18412332053\`
- APK SHA-256: \`45123dcf3dafd2a4f7a689dfe3ee720b8ea48869ac1d6d4c2993a19f896c6eb9\`
- Build ZIP SHA-256: \`a8eb9f49faa5877db82182d815d75de13aac8e969f781f52acc65c43e863f487\`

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
- Compatibility diagnostics inspect only declared metadata and recognizable binary headers; a clean or Unknown report is not a runtime guarantee.
- The app does not install or execute imported APK/DLL files, modify Among Us private storage, or inject code.
