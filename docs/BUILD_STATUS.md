# Build status and release notes

Current source line: Phase 4 (0.4.0-phase4).

## CI build
- Workflow: `.github/workflows/android-build.yml`
- JDK: 17
- Gradle: 8.9
- Android compile SDK: 35
- Required SDK packages: `platform-tools`, `platforms;android-35`, and `build-tools;35.0.0`
- Output: `app/build/outputs/apk/debug/app-debug.apk`
- GitHub Actions artifact: `android-mod-manager-debug-apk`

A green CI build confirms that the Android project compiles. It does not replace installation and runtime testing on physical Android devices.

## Phase 1
- Import, store, hash, classify, search, export, and delete files.
- ZIP extraction includes path traversal protection, entry limits, and expanded-size limits.

## Phase 2
- Static metadata inspection for APK, DLL/PE, ZIP, JSON, and XML.
- No imported binary or assembly is loaded or executed.
- Unknown compatibility values remain unknown rather than being guessed.

## Phase 3
- Detect installed Android Among Us package, show version, and launch the official app.
- Export managed files through Android Storage Access Framework.
- No writes to Among Us private data and no DLL injection.

## Phase 4
- Local profile management and profile membership.
- ZIP profile backup and integrity-checked restore.
- Room database v2-to-v3 migration.
- Backup restoration never writes to Among Us data or executes imported files.

## Validation status
- The supplied Phase 4 APK's SHA-256 matches the recorded value:
  `4bf96eb6d81cebc06c438cd5b85f800dd48e785bbf35c8bd9b5320a4d31bcce5`.
- APK archive structure is readable and contains DEX files and native libraries for the listed Android ABIs.
- Physical-device install, UI interaction, restore/rollback behavior, and Android-version compatibility are not yet verified.
