# Among Us MOD Manager (Android) — Phase 6

Android 8.0 (API 26) or later. Kotlin, Jetpack Compose, Room, and Android Storage Access Framework.

## Implemented

### File management (Phase 1)
- Import one or multiple files through Android's system picker.
- Store imported files in app-private storage without broad storage permissions.
- SHA-256 hashing and duplicate detection.
- Classify ZIP, APK, DLL, JSON, XML, 7z/RAR and generic files.
- ZIP extraction with path traversal protection, entry limits, and a 512 MB expanded-size limit.
- Search, list, and delete imported files and extracted folders.

### MOD metadata analysis (Phase 2)
- Inspect Windows PE headers in DLLs and identify x86, x86_64, ARM, or ARM64 machine types when possible.
- Detect the .NET CLR metadata directory in PE files without loading the assembly.
- Inspect ZIP entry names and read small, recognized JSON/XML manifest candidates without extracting or executing them.
- Read basic APK package name, app label, and version metadata.
- Parse common name, version, author, target game version, and loader fields from JSON/XML.
- Persist analysis results in Room and migrate database v1 to v2.
- Show unknown compatibility values explicitly instead of assuming a mod works.

### Game information and export (Phase 3)
- Detect the installed Android Among Us package, show its version, and open the game.
- Export imported files through Android's system document picker.
- Explicitly distinguish PC DLL files from Android-compatible runtime components.

### Profiles and backups (Phase 4)

- Create and delete local MOD profiles.
- Select a default profile inside this manager; this does not patch or activate mods in the game.
- Attach or detach imported files from each profile.
- Create profile backup ZIP files through Android's system save picker.
- Restore a manager backup ZIP after validating its manifest, file paths, declared sizes, and SHA-256 hashes.
- Reuse already imported files by hash when restoring; newly restored files are stored privately.
- Database migration v2 to v3 preserves existing file and analysis records.

## Build

Requires JDK 17, Android SDK 35, and Gradle 8.9.

```bash
gradle --no-daemon :app:assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions builds and uploads this APK as `android-mod-manager-debug-apk` on push to `main`, pull request, or manual workflow dispatch.

### Compatibility diagnostics (Phase 5)
- Extract MOD identity and dependency declarations from recognized, bounded JSON/XML manifests.
- Diagnose a selected profile for duplicate MOD identities, conflicting loader declarations, missing required dependencies, dependency version mismatches, and known game-version mismatches.
- Report three outcomes: Compatible (no inspected conflicts), Incompatible (a known blocking conflict), and Unknown (insufficient evidence).
- Treat optional missing dependencies as warnings.
- Migrate Room database v3 to v4 while preserving existing records.
- Run automated JVM unit tests before APK assembly in GitHub Actions.

### GitHub source and release management (Phase 6)
- Register public and private GitHub repositories.
- Store a user-provided fine-grained read-only token encrypted with Android Keystore.
- Read the latest published stable release; drafts and prereleases are excluded.
- Check registered sources at approximately six-hour intervals while a network connection is available.
- Download release assets only after a user action; verify the SHA-256 digest when GitHub publishes one.
- Clearly mark assets without a published digest as unverified; calculate and store their local SHA-256 without claiming source verification.
- Keep downloaded release assets in app-private storage and record their source repository and release tag.

## Important safety and platform limits

This app manages files and reads descriptive metadata only. It does not execute imported binaries, install imported APKs, patch Among Us, bypass anti-cheat, or inject code into another process. A Windows DLL is not an Android plugin; detecting a .NET assembly or CPU architecture does not prove runtime compatibility. Android restricts access to another app's private data.

7z/RAR extraction, real mod-loader integration, compatibility certification, automatic dependency downloads, automatic release-asset caching, and safe game-side activation are not implemented. Unknown files are never auto-executed. A Compatible result means no conflict was found in the inspected declarations; it does not guarantee runtime compatibility. A successful CI build confirms compilation and unit tests only; physical-device installation, migration on a real Phase 4 database, token storage, private-repository access, and runtime testing are still required.

## Backup limits

Only backups created by this app are accepted. Restore limits: 10,000 items, 2 MB manifest, and 2 GB total extracted file data.
