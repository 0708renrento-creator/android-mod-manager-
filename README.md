# Among Us MOD Manager (Android) — Phase 41

Android 8.0 (API 26) or later. Kotlin, Jetpack Compose, Room, and Android Storage Access Framework.

## Phase 41 — Crash-safe FusionCore preparation
- Builds Unity game assets in a separate staging directory, verifies each copied file by size and CRC, and rechecks CRCs before reusing a cache; then swaps the complete cache into place. An interrupted swap is recovered on the next launch without wiping the previous valid cache.
- Extracts the embedded BepInEx and .NET archives into a staging area, verifies ZIP entry sizes and CRCs, atomically replaces each file, and writes a completion manifest only after all entries succeed. Failed/incomplete extraction is retried rather than treated as installed.
- Preserves existing BepInEx configuration files and leaves MOD plugin folders untouched; it does not clean user plugin/config directories.
- Generates embedded runtime expansion-size metadata from the exact pinned archives during the build. Launch preflight now includes game Assets, BepInEx expansion, .NET expansion, and safety headroom.
- Adds regression tests for interrupted asset swaps, missing extracted files, path traversal, manifest collisions, user config/plugin preservation, and symlink-safe staging cleanup.
- No Room schema, import registry, profile, backup format, or MOD ownership migration.


## Implemented

### Phase 1 — File management
- Import one or multiple files through Android's system picker.
- Store imported files in app-private storage without broad storage permissions.
- SHA-256 hashing and duplicate detection.
- Classify ZIP, APK, DLL, JSON, XML, 7z/RAR and generic files.
- ZIP extraction with path traversal protection, entry limits, and a 512 MB expanded-size limit.
- Search, list, and delete imported files and extracted folders.

### Phase 2 — MOD metadata analysis
- Inspect Windows PE headers in DLLs and identify x86, x86_64, ARM, or ARM64 machine types when possible.
- Detect the .NET CLR metadata directory in PE files without loading the assembly.
- Inspect ZIP entry names and read small, recognized JSON/XML manifest candidates without extracting or executing them.
- Read basic APK package name, app label, and version metadata.
- Parse common name, version, author, target game version, and loader fields from JSON/XML.
- Persist analysis results in Room and migrate database v1 to v2.
- Show unknown compatibility values explicitly instead of assuming a mod works.

### Phase 3 — Game information and export
- Detect the installed Android Among Us package, show its version, and open the game.
- Export imported files through Android's system document picker.
- Explicitly distinguish PC DLL files from Android-compatible runtime components.

### Phase 4 — Profiles and backups
- Create and delete local MOD profiles.
- Select a default profile inside this manager; this does not patch or activate mods in the game.
- Attach or detach imported files from each profile.
- Create profile backup ZIP files through Android's system save picker.
- Restore a manager backup ZIP after validating its manifest, file paths, declared sizes, and SHA-256 hashes.
- Reuse already imported files by hash when restoring; newly restored files are stored privately.
- Database migration v2 to v3 preserves existing file and analysis records.

### Phase 5 — Compatibility diagnostics
- Extract MOD identity and dependency declarations from recognized, bounded JSON/XML manifests.
- Diagnose a selected profile for duplicate MOD identities, conflicting loader declarations, missing required dependencies, dependency version mismatches, and known game-version mismatches.
- Report Compatible, Incompatible, and Unknown outcomes; optional missing dependencies are warnings.
- Run automated JVM unit tests before APK assembly in GitHub Actions.

### Phase 6 — GitHub source and release management
- Register public and private GitHub repositories.
- Store a user-provided fine-grained read-only token encrypted with Android Keystore.
- Read the latest published stable release; drafts and prereleases are excluded.
- Check registered sources at approximately six-hour intervals while a network connection is available.
- Download release assets on user request and verify the SHA-256 digest when GitHub publishes one.
- Clearly mark assets without a published digest as unverified; calculate and store their local SHA-256 without claiming source verification.
- Keep downloaded release assets in app-private storage and record their source repository and release tag.

### Phase 7 — Safe automatic release caching
- Automatic caching is **OFF by default** and controlled separately for each repository.
- Only ZIP assets with a valid GitHub-published SHA-256 digest are eligible for automatic caching.
- Each automatic asset is limited to 200 MB; one processing run per repository is limited to 3 assets / 400 MB; GitHub-origin stored files are capped at 1 GB.
- Asset IDs, release tags, hashes, and verification state are recorded so the same asset is not repeatedly downloaded.
- A failed download is not marked complete, so a later scheduled run can retry it.
- Concurrent duplicate-hash imports use an insert-if-absent transaction to avoid duplicate database rows.
- Room database migration v5 to v6 adds the per-repository preference and release-asset download history without clearing existing data.
- Automatic caching runs only on unmetered networks when Android reports storage is not low. Lightweight update checks remain available on connected networks. Caching never executes or installs downloaded files and never applies them to Among Us.

## Build

Requires JDK 17, Android SDK 35, and Gradle 8.9.

```bash
gradle --no-daemon :app:assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`. GitHub Actions runs JVM unit tests, assembles a debug APK, and uploads the APK artifact on push to `main`, pull request, or manual workflow dispatch.

### Phase 8 — Dependency resolution
- Distinguish a missing required dependency from one already imported into the local library but not yet included in the selected profile.
- Recursively inspect available local dependency declarations, including transitive dependencies, with cycle protection.
- Offer a one-action profile-add option only when exactly one local candidate satisfies the declared version constraint.
- Never silently choose between ambiguous candidates; unknown or unsupported version syntax remains Unknown.
- Support exact semantic versions, prerelease ordering, comparator sets, caret/tilde ranges, interval ranges, and x/* wildcards.
- No database schema change is required; existing files, profiles, and analysis records are preserved.

### Phase 9 — Dependency graph
- Show profile modules and their declared direct / transitive dependency relationships in a collapsible, mobile-friendly map.
- Mark dependencies as already in the profile, available locally but not added, missing, ambiguous, version-mismatched, or unknown.
- Highlight circular dependency references without recursively expanding them forever.
- Optional dependencies remain visibly marked as optional; they are not promoted to required dependencies.
- Graph generation is bounded (up to 500 nodes and 1,000 edges) and read-only. No database migration is required.

### Phase 10 — Conflict diagnostics and backup reliability
- Read explicit \`conflicts\`, \`conflictsWith\`, \`incompatibleWith\`, and \`incompatibleMods\` declarations from recognized JSON manifests; read \`conflict\`, \`incompatible\`, and \`incompatibleWith\` XML elements.
- A conflict is reported only when its normalized identity exactly matches another analyzed MOD selected in the same profile. It is not a fuzzy or partial-name match.
- Conflict declarations are stored in the existing analysis text field; no Room schema migration is required.
- Profile backups are limited to the same 2 GB aggregate size that restore accepts, and each archived file is checked against its stored size and SHA-256.
- Restore now rejects unknown backup format versions before importing data.
- Concurrent imports of identical files now resolve to the already-imported record instead of surfacing a duplicate-key error.
- A private GitHub repository's 404 latest-release response preserves its last successful release snapshot and shows a permissions/release warning; public repositories with no stable release still clear stale release details.

### Phase 11 — Android launcher handoff and safer MOD classification
- Detect the installed Starlight Android launcher and display its version.
- Open Starlight when installed, or open its Google Play listing when missing.
- Keep the normal Among Us launch action separate and label it clearly; local profiles are not applied to the game.
- Distinguish confirmed Windows-native PE/DLL files (Incompatible) from managed .NET DLL candidates (Unknown until Android-specific compatibility and approval are verified).
- The manager does not transfer arbitrary imported files into Starlight. No documented public file-import handoff was found, and Starlight public builds do not load unapproved mods.
- No Room schema migration; existing profiles and imported files are preserved.

## Important safety and platform limits

This app can now build and start a pinned FusionCore-derived ARM64 runtime inside its own isolated `:fusion_runtime` process. When a user explicitly installs a managed plugin into the FusionCore/BepInEx plugins directory and starts the game through the embedded runtime, that plugin DLL may execute as game code. Only install code from sources you trust. A Windows-native DLL is not an Android plugin, and a managed .NET DLL may still be incompatible with the exact Android Among Us build, IL2CPP bindings, BepInEx Fusion version, or game version. The app does not convert arbitrary PC DLLs, modify the Among Us APK, bypass anti-cheat, or gain access to another app's private data.

The embedded runtime build is a new launch path, not proof that every plugin works. AUMOD v1 packages can now be validated and deployed into the embedded FusionCore/BepInEx plugins directory, but the manager-to-loader AUMOD runtime contract handshake is not implemented. Phase 32 correlates a manager-initiated Bootstrap Activity request with the BepInEx log modification time and Chainloader completion marker; this is log evidence, not a protocol-level handshake or proof of gameplay. 7z/RAR extraction and automatic transfer of arbitrary files into Starlight are not implemented. Starlight's public catalogue path and the external FusionCore launcher remain separate options. A Compatible result is only a static diagnostic, not a guarantee of gameplay compatibility. CI success confirms compilation and unit tests; physical-device bootstrap, IL2CPP initialization, CoreCLR startup, BepInEx Chainloader completion, plugin load, and in-game behavior still require testing.

## Backup limits

Only backups created by this app are accepted. Restore limits: 10,000 items, 2 MB manifest, and 2 GB total extracted file data.


### Phase 12 — PC MOD package inspection and Android-porting clues
- Inspect ZIP entry paths for common Windows mod package indicators such as BepInEx/Plugins, UnityDoorstop configuration, Windows bootstrapper files, Windows executables, and Windows runtime folders.
- Inspect up to 16 DLL headers per archive within the existing bounded ZIP scan, and preserve a Windows-native DLL finding even when other managed DLLs are also present.
- Detect Android ABI native-library paths (arm64-v8a, armeabi-v7a, x86_64, and x86) without treating their presence as proof that the mod runs on Among Us Android.
- Detect C# source and project files so a developer can review whether an Android port is realistically possible.
- Report all findings as read-only evidence; no archive entry is executed, extracted automatically, transformed, or injected into the game.
- No Room schema migration; existing imported files, profiles, backups, and analysis records are preserved.

### What "PC MOD analysis" does and does not mean
The app can identify the package layout and useful porting clues, but it cannot automatically convert an arbitrary compiled PC DLL into a working Android MOD. The source code, project files, target framework, Android-specific Among Us assemblies, native libraries, game version, redistribution permission, and launcher approval may all be relevant. Starlight's public Android builds restrict unapproved MODs; use only compatible and appropriately approved releases. The app still does not send arbitrary files into Starlight or activate uploaded files directly.


### Phase 13 — Source-level Android port analysis and SNR workflow
- Read a bounded sample of C# source, project, props, targets, and solution files inside imported ZIP archives; source text is never executed or stored as a new database field.
- Detect actual Android source branches and APIs such as `ModHelpers.IsAndroid()`, `RuntimePlatform.Android`, `AndroidJava` / `AndroidJNI`, touch input, `Application.persistentDataPath`, and Android-suffixed AssetBundles.
- Detect Windows-specific code paths and project target frameworks, plus external Among Us / BepInEx reference inputs such as `$(AmongUs)` and `$(Build)`.
- Recognize the SuperNewRoles source layout and report its Android-specific code, Java bridge, Android AssetBundle, .NET target, and external game-reference requirements.
- Provide a direct link to the official SNR Android installation instructions from the Starlight card.
- Source analysis is bounded to 120 files and 3 MB per ZIP; the existing 64 MB total archive scan and 2 GB import protections remain in force.
- No Room schema migration; all existing files, profiles, backups, and analysis records remain intact.

### SNR source comparison result
The SNR repository has actual Android-only source and assets: touch/right-stick handling, Android Unity/Java bridge code, Android-specific AssetBundles, and Android-sensitive Harmony initialization. Its main plugin project targets .NET 6 and consumes game/BepInEx references through external `$(AmongUs)` / `$(Build)` folders. The Windows-only SNRLauncher is a separate Tauri/Rust desktop installer and is not an Android launcher. A Windows release DLL cannot be made into an Android MOD by renaming it or changing its PE architecture field; the source must be built against the matching Android Among Us IL2CPP/BepInEx references, with Android platform code/assets intact.

For SNR itself, an official Android-compatible release is already distributed through Starlight Explore. The app's guide button opens the official installation instructions. For other PC MODs, the source analyzer identifies porting work but does not claim that arbitrary code can be automatically converted, and it does not bypass Starlight's public approval process.


### Phase 14 — FusionCore Android plugin deployment
- Detect the installed FusionCore launcher separately from Starlight and provide a launcher / official releases handoff.
- Let the user select the shared-storage `FusionCore` directory with Android's Storage Access Framework and persist only that folder permission.
- Copy a separately imported and inspected managed .NET `.dll` into FusionCore's documented `FusionCore/com.innersloth.spacemafia/BepInEx/plugins` layout.
- Create only the expected game / BepInEx / plugins subdirectories under the user-selected FusionCore root; never request broad all-files access.
- Verify the imported source size and SHA-256, reject non-managed DLLs and files larger than 128 MiB, and verify the destination SHA-256 after writing.
- Never silently overwrite a different DLL with the same name. An identical file is recognized as already installed.
- Require explicit user confirmation before copying a DLL because it will execute inside the game when loaded by FusionCore.
- Keep Starlight and FusionCore as distinct launch paths. Starlight-managed catalogue installs are not copied into FusionCore.
- No Room schema migration; existing imports, analyses, profiles, backups, and GitHub configuration remain intact.

### Phase 14 compatibility and runtime limitations
A CLR / managed PE header does not prove Android compatibility. A plugin must be built for Android Among Us, the installed game version, FusionCore's BepInEx Fusion fork, and its current .NET / MonoMod stack. The manager does not convert Windows plugins, compile arbitrary C# source, bypass launcher approval, modify the game APK, or guarantee that a copied plugin launches. FusionCore's upstream status and device-specific crash reports must be reviewed before relying on a third-party plugin. Physical-device testing is required before a build can be called runtime-verified.


### Phase 14 debug-install note
The GitHub Actions debug APK uses the application ID `jp.androidmodmanager.phase14` so it can be installed alongside the Phase 13 debug app. The original application ID remains `jp.androidmodmanager` for a future consistently signed release build. The side-by-side Phase 14 app starts with a separate data store; it does not automatically migrate Phase 13 imports, profiles, GitHub settings, or tokens. Use the existing profile backup / restore flow to move profile-associated files, and keep the Phase 13 app installed until any data you need has been transferred.


### Phase 15 — managed plugin ZIP deployment and compatibility fixes
- Deploy a ZIP package containing managed .NET plugin DLLs and relative asset/config files into a dedicated subfolder under `FusionCore/com.innersloth.spacemafia/BepInEx/plugins`.
- Preserve the archive's relative file layout so plugin resources remain beside the managed assemblies. BepInEx's plugin and assembly resolution walks nested directories.
- Validate every DLL's PE/CLR header before deployment. Reject Windows native DLLs, PC bootstrap files, native `.so` libraries, unsafe paths, case-insensitive duplicate paths, and oversized archives before copying anything.
- Stage ZIP contents in an app cache workspace, calculate SHA-256 for every file, verify every copied file, and remove the newly-created package directory if a copy fails.
- Refuse to overwrite an existing package folder whose contents do not match the archive.
- Check that the stored FusionCore Storage Access Framework permission is still persisted and writable; a revoked permission no longer appears as a configured destination.
- Refresh Among Us, Starlight, and FusionCore detection whenever the app resumes.
- Fix dependency matching so both stable mod IDs and display names are used in compatibility diagnostics and dependency graphs.
- Harden normal ZIP extraction against duplicate / case-only duplicate paths, dot segments, absolute paths, and drive-qualified paths.
- No Room schema migration. Existing app storage format and profile backup format remain unchanged.
- Debug builds use the distinct `jp.androidmodmanager.phase15` application ID so Phase 14 remains installed even when ephemeral CI debug signing keys differ.

### Phase 15 limitations
The package installer accepts managed PE DLLs and copies companion data files, but it does not convert Windows DLLs, compile source projects, install native `.so` dependencies, or verify a plugin's referenced game APIs / target framework. A CLR header is only a format check, not a runtime-compatibility guarantee. Runtime testing on the target Android device and exact Among Us version is still required.


## Phase 16 — Installed MOD inventory and safe uninstall

- Reads the actual FusionCore/BepInEx/plugins directory and lists managed and externally installed plugin DLLs/package folders.
- Records only files newly created by this manager in a versioned app-private ownership index; identical pre-existing files are never claimed as manager-owned.
- Rechecks SHA-256 for every recorded file before uninstall. If any existing target changed, the whole uninstall is stopped before the first deletion.
- Uninstalls only manager-owned files. Extra files added by the user are preserved; non-empty package folders remain in place.
- Cleans up empty package subdirectories and refreshes the installed list after import/install/uninstall and app resume.
- Adds unit tests for registry serialization, duplicate merge behavior, conflicting hashes, path traversal and fail-closed parsing.
- No Room schema changes. This build uses a separate `.phase16` application ID so earlier app installs and their private data remain untouched.

The installed list is a file inventory, not runtime proof that a plugin loaded successfully. Device/game-version validation is still required. Files manually placed in FusionCore remain visible but are intentionally not deletable through the manager.

## Phase 17 — FusionCore deployment preflight

- Analyze a ZIP and display a FusionCore-specific, scrollable pre-install report before any files are copied.
- Block explicit Among Us version mismatches, Windows-native PE DLLs, unsupported native libraries, Windows bootstrap components, and known other-loader packages.
- Show missing/unknown target game version, loader declarations, required dependencies, and Android source markers as actionable warnings rather than silently assuming compatibility.
- Re-run the same static preflight inside the installer immediately before archive staging; the original ZIP SHA-256 is checked again after analysis.
- A managed PE/CLR header or Android source marker never produces a runtime-compatible guarantee. Unknown packages require a conscious user confirmation; packages with explicit blocking evidence cannot be installed.
- No Room schema migration. Existing imports, profiles, backups, GitHub settings, and MOD ownership records are preserved.
- Debug builds use the distinct jp.androidmodmanager.phase17 application ID so earlier phase installations remain side-by-side.


## Phase 18 — Multiple MOD coexistence

- Allows multiple separately packaged managed MODs to remain installed together in their own plugin subfolders; a second MOD is not rejected merely because another MOD is already installed.
- Saves a bounded MOD metadata snapshot (MOD ID/name, version, target game version, loader, dependency declarations, explicit conflicts, and DLL names) alongside each manager-owned install record.
- Checks both directions of explicit conflict declarations, duplicate MOD IDs, loader-family mismatch, known dependency-version mismatch, repeated DLL filenames, and old game-version declarations before deployment.
- Explicit known conflicts and incompatible dependency/loader combinations block the new install. Repeated DLL names and uncertain/missing metadata are warnings; they do not automatically block coexistence.
- Preserves old version-1 MOD ownership records and their file hashes. Old or manually installed MODs without metadata are reported as uninspected rather than silently treated as conflict-free.
- Repeats the coexistence check inside the installer immediately before copying files. The same archive is excluded from conflict matching during a no-op reinstall.
- No Room schema migration. The private ownership registry upgrades from format v1 to v2 while retaining existing paths and hashes.
- Debug builds use the distinct jp.androidmodmanager.phase18 application ID to keep earlier phase installs side-by-side.

This is metadata-based screening, not a guarantee that every plugin will load. Some BepInEx plugin GUIDs are compiled into assembly attributes and may not appear in ordinary JSON/XML manifests; those need runtime log or assembly-metadata inspection. Manual plugins without records cannot be fully checked.


## Phase 19 — FusionCore runtime log diagnostics

- Reads the latest BepInEx Fusion `LogOutput.log` or rotated `LogOutput.N.log` in the official per-game `FusionCore/com.innersloth.spacemafia/BepInEx` directory.
- Reads the latest FusionCore Java / exit crash report from the selected shared FusionCore root.
- Limits the read to the final 2 MiB of the BepInEx log and 96 KiB of the crash report; no log or user file is modified.
- Reports the Chainloader completion state, discovered plugin count, plugin load attempts, and visible errors / dependency failures.
- Shows the diagnostic card in MOD management with an explicit instruction to launch Among Us from FusionCore, return to the manager, and inspect logs.
- Treats unreadable external MOD inventory as Unknown instead of claiming there are zero unmanaged plugins.
- No Room schema migration. Debug builds use the separate `.phase19` application ID, preserving earlier phase app data.

A successful Chainloader log is not proof that every MOD feature works in-game. Actual gameplay testing on the target Android device and installed Among Us / FusionCore versions remains necessary. The runtime report only summarizes the available log evidence.


## Phase 20 — SNR / FusionCore runtime evidence

- Inspects a bounded prefix of managed DLLs for visible .NET target-framework monikers and known BepInEx / HarmonyX / Il2CppInterop / MonoMod assembly-reference strings. These are evidence strings only; they do not resolve assembly versions or prove compatibility.
- Recognizes likely SuperNewRoles packages by source signature or DLL filename and reports the current evidence separately from a confirmed runtime result.
- For SNR, explains that the official Android installation route is documented through Starlight. The checked SNR source targets .NET 6.0 and contains a Starlight Android safety-validation test comment; FusionCore's BepInEx Unity IL2CPP project targets .NET 10.0.
- Does not automatically block SNR based only on a framework difference. A .NET 6.0 target alone does not prove incompatibility with a newer runtime; exact BepInEx / IL2CPP interop / HarmonyX / MonoMod API references and an actual FusionCore load test still need validation.
- No Room schema migration. Debug builds use a separate phase20 application ID and preserve earlier phase app-private data.


## Phase 21 — Exact managed assembly references

- Replaces string-only dependency guesses with bounded ECMA-335 metadata parsing for valid managed PE files.
- Maps PE section RVAs to file offsets and reads the CLR metadata root and the `#~` / `#-`, `#Strings`, and `#Blob` streams without loading or executing the DLL.
- Reads the Assembly identity and AssemblyRef table entries, including reference name, four-part version, culture, flags, and public-key/token blob when present.
- Converts full AssemblyRef public-key blobs into fixed-size SHA-1 public-key tokens; malformed token blobs are omitted instead of being expanded into large persisted strings.
- Resolves the assembly-level `System.Runtime.Versioning.TargetFrameworkAttribute` through TypeRef, MemberRef, and CustomAttribute metadata.
- Keeps a bounded string-only fallback for incomplete or non-managed input, but labels it as unverified string evidence instead of an actual assembly reference.
- Enforces bounds on metadata stream sizes, table row counts, heap reads, strings, blobs, and the number of displayed references.
- Adds a synthetic managed-PE regression fixture to test real AssemblyRef versions and TargetFrameworkAttribute extraction, plus malformed-input and fallback tests.
- No Room schema migration. Existing imported files, profiles, backups, install registry, ownership records, and previous app installations are preserved.
- Debug builds use the distinct `.phase21` application ID so the new test build can be installed alongside earlier phase apps.

**Phase 21 limitation:** exact AssemblyRef metadata is now visible, but this phase does not yet compare every method/type reference against the particular FusionCore runtime assemblies on the device. A reported version match alone cannot prove API compatibility or gameplay operation; the report remains UNKNOWN until runtime evidence is available.


## Phase 22 — FusionCore runtime assembly dependency inspection

- Adds a read-only scan of `BepInEx/core`, `BepInEx/interop`, and `BepInEx/plugins` under the user-selected FusionCore folder.
- Reads bounded PE / ECMA-335 Assembly identities and AssemblyRef entries; no DLL is loaded, executed, copied, or modified by this diagnostic.
- Compares plugin references with actual assembly names and four-part versions observed in the scanned runtime and plugin folders.
- Reports references not found in the scanned folders, version differences, and duplicate assembly names with multiple versions as separate findings.
- Filters common .NET framework references from the missing-folder list to avoid presenting normal framework assemblies as absent just because they are not stored in BepInEx/core or interop.
- Makes the scan read-only and bounded: at most 400 DLLs, 8 MB read per DLL, 128 MB total data, 8,000 filesystem nodes, and 16 directory levels.
- Adds a mobile-friendly diagnostic card to MOD management with scanned counts, findings, skipped files, and scan time.
- Fixes profile duplicate detection to prioritize stable MOD IDs; display names are only a fallback when an ID is absent, so separate MOD IDs with the same display name are not blocked.
- Missing references are labelled as not found in the scanned folders, not as a confirmed missing dependency. Version differences do not automatically block installation.
- No Room schema migration. Existing imports, profiles, backups, GitHub settings, FusionCore install registry, and old phase apps are preserved.
- Debug builds use the separate `.phase22` application ID.

**Phase 22 limitation:** the scanner compares assembly identity and referenced versions, but it does not resolve every type/method signature against the target assemblies. A version match does not prove API compatibility or successful runtime loading. Continue to use the BepInEx log diagnostic and in-game testing for final confirmation.


## Phase 23 — Type and member API presence diagnostics

- Extends the read-only ECMA-335 parser to extract TypeRef, TypeDef, MethodDef and MemberRef metadata from managed PE files.
- Resolves TypeRef assembly scopes, including AssemblyRef and nested TypeRef scopes, and records the assembly identity associated with each referenced type.
- Reads the declared method and field names for locally defined types with bounded table and member counts.
- Compares plugin type references against TypeDef entries observed in FusionCore `BepInEx/core`, `BepInEx/interop` and installed plugin DLLs.
- Compares MemberRef method / field names against the methods / fields declared on the referenced type and reports type-not-found, method-not-found and field-not-found candidates separately from AssemblyRef version findings.
- Shows API candidates in the existing FusionCore diagnostics card. The diagnostic is read-only and does not load, execute, patch or rewrite any DLL.
- Adds synthetic managed-PE tests for TypeRef / TypeDef / MethodDef / MemberRef extraction and analyzer tests for missing types, missing methods and present methods.
- Handles both optimized `#~` and unoptimized `#-` metadata layouts, including TypeDef field/method pointer tables.
- Tracks whether the API surface was completely inspected; when metadata tables exceed safe bounds, it suppresses absence findings and shows the file as uninspected instead of guessing.
- No Room schema migration. Existing imported files, profiles, backups, ownership records, FusionCore settings and previous phase app data remain unchanged.
- Debug builds use the separate `.phase23` application ID.

**Phase 23 limitation:** this is a name-presence diagnostic, not a complete CLR binder or binary-compatibility proof. It does not yet compare overload signatures, method visibility, generic constraints, calling conventions, inherited/interface members, extension methods, type forwarders or runtime loader policy. A missing-name finding is therefore a review candidate, not an automatic install block or proof that a plugin cannot run.


## Phase 24 — Managed CLR member signature compatibility

- Extends bounded ECMA-335 metadata inspection to retain each MethodDef and Field row's normalized signature and cross-assembly visibility.
- Decodes the common method signature forms used by ordinary plugin calls: calling convention, generic arity, instance/static marker, return type, parameter count and parameter types; decodes field signatures and common primitive, class/value type, generic parameter, generic-instantiation, pointer, by-reference, SZ-array and ranked-array elements.
- Resolves TypeDef and TypeRef coded tokens into assembly-qualified type identities so metadata row numbers from separate DLLs are not compared directly.
- Compares MemberRef method / field signatures against the definitions found in FusionCore core, interop and plugin assemblies. Same-name overloads are checked individually, so another overload with a different argument type no longer counts as a match.
- Reports same-name signature mismatches and members whose matching signature is not externally visible as separate API candidates. Findings remain diagnostics; they are not automatic installation blocks.
- Treats function pointers, TypeSpec-based generic owners, unsupported elements, malformed signatures and incomplete inventories as unknown rather than a mismatch. The scanner tightens its completeness check so skipped TypeRef / TypeDef / MemberRef / method / field rows suppress absence claims.
- Adds parser tests proving method signature extraction and analyzer regression tests for method overload mismatch, matching overload selection, unsupported reference signatures and field type mismatch.
- No Room schema migration and no changes to install registry formats. Debug builds use the separate `jp.androidmodmanager.phase24` application ID to preserve Phase 23 and older installations.

**Phase 24 limitation:** the decoder is intentionally a bounded subset of ECMA-335, not a complete CLR binder. It does not yet resolve inherited members, explicit interface implementations, full TypeSpec substitution, function pointers, custom modifiers involving TypeSpec, type forwarders, generic constraints, exact assembly binding policy or Unity/IL2CPP runtime rules. A matching static signature is stronger evidence than a matching name, but only a FusionCore launch log and in-game test on the target device can confirm that the MOD actually works.


## Phase 25 — SNR / FusionCore direct-launch readiness

- Adds a dedicated diagnostic for an installed `SuperNewRoles.dll`, combining the actual plugin's target framework, P/Invoke method count, required FusionCore loader assemblies, dependency findings and signature-level API findings.
- Reads the ECMA-335 MethodDef `PinvokeImpl` flag without executing the DLL. A zero count is shown as one Android safety-test condition, not as a complete safety approval.
- Reports the presence of `BepInEx.Unity.IL2CPP`, `BepInEx.Core`, `0Harmony` and `Il2CppInterop.Runtime` in the selected FusionCore runtime folders.
- Keeps the existing static API / dependency checks attached to SNR's own plugin path, rather than mixing unrelated MOD warnings into the SNR readiness summary.
- Does not auto-block installation. Unsupported or incomplete scans remain Unknown and are not treated as passes.
- No Room schema migration or ownership-index format change. Debug builds use the distinct `jp.androidmodmanager.phase25` application ID.

### SNR / FusionCore upstream inspection (2027-01-02)

The latest SNR release at the inspection date is `3.3.1.0` (published 2027-01-01 UTC), from commit `d0257638082b8aaa0d91c5efa34c45ae60f111ea`. Its project targets `.NET 6.0`, and its source contains Android-specific runtime branches, Android AssetBundle selection, and a test that asserts the plugin assembly has no P/Invoke methods. Its build references Among Us / BepInEx core and interop DLLs supplied from external `$(AmongUs)` or `$(Build)` folders.

FusionCore's inspected source identifies a `.NET 10.0` CoreCLR runtime and the custom BepInEx Fusion fork. Its native bootstrap invokes `BepInEx.Unity.IL2CPP.FusionCoreEntrypoint.Start`. The BepInEx Fusion Core project targets `netstandard2.0` and references HarmonyX `2.10.2`, MonoMod.RuntimeDetour `25.4.0-alpha.dev`, and MonoMod.Utils `25.0.15-alpha.dev`.

**Conclusion:** Android-specific SNR source exists, but that does not prove that a particular SNR release DLL can load on FusionCore. The `.NET 6.0` target alone is not a reason to declare it incompatible with a `.NET 10.0` runtime. Actual compatibility depends on the exact BepInEx / IL2CPP / Unity API references and runtime binding. Phase 25 adds the checks to compare those references against the selected device's actual FusionCore folders; only a device launch, BepInEx Chainloader log and in-game test can confirm operation.

Full notes: [docs/Phase25_SNR_FusionCore_Analysis_JA.md](docs/Phase25_SNR_FusionCore_Analysis_JA.md).


## Phase 26 — AUMOD mobile package foundation

- Adds the .aumod extension as a distinct imported file type.
- Defines AUMOD v1 as a ZIP container with a root aumod.json manifest, an Android/Among Us target, the Android MOD Manager runtime API declaration, ABI, exact game version, entry assembly, dependencies, conflicts, file roles, and per-payload SHA-256 values.
- Adds a bounded read-only validator. It rejects path traversal, absolute paths, case-insensitive duplicate entries, missing or unlisted files, hash mismatches, unsupported ABI/runtime/game targets, oversized entries, native libraries, Windows executables, and malformed managed DLL headers.
- The AUMOD analyzer reports a verified package structure separately from runtime status. It explicitly warns that the custom game-process loader is not yet implemented; AUMOD v1 is not installed or executed in Phase 26.
- Adds regression tests for valid packages and the main malformed/tampered/unsupported cases.
- Bounds Assembly evidence persisted from imported packages and stops FusionCore API/dependency finding collection at the configured limits to avoid unbounded retained diagnostics.
- Debug build uses jp.androidmodmanager.phase26 and 0.26.0-phase26, keeping prior installed phase builds side by side.
- No Room schema migration, no existing file format rewrite, no existing MOD install/uninstall behavior change.

Specification: [docs/AUMOD_FORMAT_V1.md](docs/AUMOD_FORMAT_V1.md).

**Phase 26–30 boundary:** AUMOD validation confirms package structure, declared target metadata, and payload integrity only. Phase 30 now embeds a pinned FusionCore-derived runtime and provides an internal Bootstrap launch path, but AUMOD deployment, a versioned AUMOD runtime handshake, physical-device bootstrap, IL2CPP/CoreCLR initialization, Chainloader completion, and in-game MOD behavior remain unverified.


## Phase 27 — validation hardening and scan memory controls

- Hardens AUMOD manifest parsing against deeply nested JSON; the nesting limit is 64 levels and malformed bracket structure is rejected before JSONObject parsing.
- Requires an exact integral AUMOD format version. Present-but-wrong-type dependency/conflict fields are rejected instead of silently discarded.
- Rejects file / child-path collisions and common executable or nested-container signatures disguised as asset/config files. Common script and bytecode extensions are not allowed in AUMOD v1.
- Rechecks the archive length and SHA-256 after inspection to detect a file changing while it is being scanned.
- Replaces the previous CLR-flag-only PE check with mapped CLR-directory validation: section mapping, directory length, CLR header size, metadata RVA, and the BSJB metadata-root signature are checked before a DLL is called managed.
- Adds an aggregate FusionCore API-inventory budget across all scanned DLLs. When the budget is exceeded, the corresponding API surface is omitted and the report remains incomplete instead of retaining a large object graph.
- Precomputes TypeDef full-name lists once per metadata decode and bounds persisted AssemblyRef name/culture text.
- Adds regression tests for malformed JSON nesting, fractional format versions, wrong dependency/conflict JSON types, disguised executable assets, file/child path collisions, invalid CLR headers, and aggregate API inventory limits.

The Phase 27 changes do not install or execute AUMOD files. AUMOD remains a validated package container until a real runtime API and a game-process loader have been implemented and device-tested.


### Phase 28 — FusionCore起動前の端末・ゲーム互換性チェック
- FusionCore公開Androidビルドのarm64-v8a条件を基準に、端末ABIとAmong Usのbase APK / split APK内のlibil2cpp.soを照合します。
- APKのZIP中央ディレクトリだけを読み、ライブラリ本体やMOD DLLを抽出・実行しません。読み取り失敗や走査上限到達は「非対応」と誤判定せず、判定保留にします。
- FusionCore / Among Usのインストール状態、起動可能なLauncher Activity、Android API、保存先権限を個別に表示します。
- FusionCoreのゲーム選択画面を開いたあと、FusionCore側でAmong Usを選択して起動します。
- API 30未満は公開READMEのテスト済み範囲外として注意表示します。
- Roomスキーマ変更なし。既存のプロファイル、MOD、GitHub設定、保存ファイルは保持します。

### Phase 28の未確認事項
- FusionCoreは別アプリとして起動します。非公開のBootstrapActivityを外部から呼び出す実装はしていません。
- 静的チェック通過は実際のランタイム起動、MODロード、ゲーム内動作を保証しません。実機テストが必要です。
- SuperNewRolesの.NET 6向けDLLがFusionCoreの.NET 10実行環境でそのまま動作するとは判定しません。


### Phase 30 — FusionCore-derived runtime embedded in the app
- Pins the upstream FusionCore source as a Git submodule at `37cd79c057a3807d885f9010a7ec1d9a54f2c2fa` and builds it as an Android Library module.
- Includes FusionCore's ARM64 native libraries, CoreCLR runtime assets, BepInEx Fusion assets, Java/Kotlin bootstrap code, and CMake targets in the MOD Manager build.
- Keeps Bootstrap and game stub activities non-exported and starts Bootstrap from the manager's own `:fusion_runtime` process; the existing external FusionCore launcher remains available separately.
- Removes the upstream library's fixed application-ID assumptions from the activity handoff and uses the actual host application package name.
- Adds an ARM64 / Among Us APK ABI / storage-permission launch gate. The embedded runtime requires Android's all-files access permission on Android 11+ because FusionCore uses the shared `/FusionCore` data directory.
- Preserves existing MOD files, profiles, backups, install ownership records, and Room schema. Debug app ID is `jp.androidmodmanager.phase30`; app-private settings do not automatically migrate from earlier phase apps.
- FusionCore is GPL-3.0. See [docs/THIRD_PARTY_LICENSES.md](docs/THIRD_PARTY_LICENSES.md) before redistributing a combined APK.

**Phase 31 verification boundary:** the AUMOD install path validates the manifest and every declared payload, stages the package, matches the staged file set and managed DLL set to the manifest, and deploys through the existing verified FusionCore/BepInEx package installer with ownership records and rollback on failure. This does not prove that the entry assembly is a BepInEx IL2CPP plugin, that Chainloader discovers it, or that it works in-game. The runtime API handshake is not yet implemented; physical-device Bootstrap, IL2CPP/CoreCLR, Chainloader and gameplay tests remain required.

### Phase 31 — AUMOD payload deployment through the embedded FusionCore runtime

- Adds a user-confirmed install action for imported `.aumod` packages.
- Revalidates the AUMOD manifest, exact Android / Among Us target, runtime declaration, device and manifest `arm64-v8a` ABI, entry assembly and every declared payload SHA-256 before installation.
- Uses the existing bounded ZIP staging pipeline, then compares the staged payload path set against the manifest and compares the staged managed DLL path set against the declared `entrypoint` and `managed-library` roles.
- Deploys the verified files into `FusionCore/com.innersloth.spacemafia/BepInEx/plugins/mod-<full-archive-sha256>`, preserving relative asset/config paths. The full 256-bit archive hash, not an 8-character prefix, is the package identity.
- Performs destination SHA-256 checks, records ownership only for files created by the manager, refuses to overwrite conflicting existing files, and removes newly created files/directories if installation fails.
- Reruns the install preflight at confirmation time, compares every staged payload hash with the manifest, saves all declared AUMOD entrypoint/managed-library DLL names for coexistence diagnostics, and ensures the analyzed manifest identity and loader match the manifest inspected immediately before deployment.
- Keeps ZIP and standalone DLL workflows available; the AUMOD action is added alongside them.
- Adds regression tests for AUMOD preflight acceptance as UNKNOWN (not runtime-compatible) and explicit rejection of AUMOD declared for a different loader.
- Debug build uses `jp.androidmodmanager.phase31`; Phase 30 and earlier apps remain side by side. App-private settings and imported-file databases are not automatically migrated.

**Phase 31 limitation:** AUMOD is now deployable into the embedded BepInEx plugins directory, but there is no independent AUMOD runtime handshake yet. Static checks do not verify the entry assembly's BepInEx plugin type, Chainloader discovery, IL2CPP API compatibility, or gameplay behavior. Only a physical Android device launch and loader/game logs can establish those results. Do not treat a successful copy as a successful MOD load.


### Phase 32 — embedded launch evidence and legacy install adoption

- Records each embedded-runtime launch request, the result of the manager's preflight checks, and the time Android accepted the internal Bootstrap Activity start request.
- Correlates that request with the selected BepInEx LogOutput.log modification time. A log older than the current request is explicitly treated as stale, and SAF providers without a usable timestamp remain Unknown.
- Separates launch-request failure, activity-start acceptance, post-request log update, and a Chainloader initialized → startup complete sequence in the current log segment. An old completion line without a current initialization marker is not accepted. The UI no longer treats startActivity() returning as proof that the loader or game started.
- Preserves the old sanitized display-name plus 8-character SHA-256 prefix package root when a prior managed install is found. The existing root is reused only when its ownership record exactly matches the staged package paths, sizes, hashes, and every recorded on-disk file hash.
- Stops safely if an old folder is untracked, its registry entry is orphaned, the legacy and full-hash folders both exist, or any content differs. It never auto-merges, overwrites, or deletes unknown files. New installs continue to use mod-<full SHA-256>.
- Refreshes the existing legacy ownership record's MOD metadata without claiming extra user-added files. No Room schema migration and no change to old app-private data.
- Adds unit coverage for legacy naming and all runtime evidence states.
- Debug build uses jp.androidmodmanager.phase32 and 0.32.0-phase32; earlier phase installations remain side by side.

**Phase 32 boundary:** a successful Activity start request is not runtime startup. A post-request log timestamp plus the Chainloader completion line is stronger loader evidence, but does not prove that an AUMOD entry assembly was accepted or that its features work in-game. Physical-device tests are still required for Bootstrap, IL2CPP, CoreCLR, BepInEx, AUMOD loading, and gameplay.


### Phase 33 — actual game Activity handoff evidence

- Adds a bounded, app-private, cross-process event journal shared by the manager process and embedded `:fusion_runtime` process. Each run uses a fresh random session ID; records include only event timestamps, process IDs, event names and Activity class names.
- The manager records the launch request and whether Android accepted the Bootstrap Activity start request. The isolated FusionCore process records Bootstrap Activity creation/resume and fallback Stub Activity activation.
- Adds lifecycle records inside the pinned FusionCore Instrumentation override for game Activity instantiation, preparation, creation, resume and destruction. These records are emitted by the actual hook because FusionCore deliberately replaces the Activity's Application reference with the game's Application; callbacks registered only on the manager Application would miss game Activity lifecycle.
- The diagnostics now distinguish: no request, launch preflight failure, Bootstrap process not reached, fallback Stub reached, game Activity not resumed, game Activity resumed, stale/missing BepInEx log, Chainloader not completed, and Chainloader completed.
- The event journal is reset only at the beginning of a new launch attempt, uses inter-process file locks, and is capped when read. It does not collect user messages, account data, or game content.
- Adds regression tests for malformed event lines, session separation, Stub fallback, game Activity lifecycle and correlation with the BepInEx log.
- Debug package uses `jp.androidmodmanager.phase33` and `0.33.0-phase33`; previous installations remain side by side. No Room schema change.

**Phase 33 boundary:** a resumed game Activity proves that FusionCore reached the game's Android Activity lifecycle, not that Unity rendered successfully. A post-launch BepInEx Chainloader completion marker is stronger loader evidence, but it still does not prove that a specific MOD assembly was accepted or that its features work. Among Us Unity rendering, CoreCLR, IL2CPP, BepInEx plugin discovery and actual in-game behavior still require a physical-device run and the resulting logs.


### Phase 34 — AUMOD entrypoint is checked against BepInEx IL2CPP discovery

- Extends the bounded ECMA-335 reader to extract TypeDef base types, abstract/interface flags, and the declaring TypeDef rows for BepInEx.BepInPlugin custom attributes.
- Adds a read-only AUMOD entrypoint validator. It verifies the manifest-declared entry assembly and managed libraries, rechecks their payload SHA-256 values, and resolves the candidate plugin's base-type chain across managed libraries packaged in the same AUMOD.
- AUMOD deployment now requires at least one concrete class with BepInPlugin metadata that reaches BepInEx.Unity.IL2CPP.BasePlugin. A managed DLL without Chainloader plugin metadata, a different loader's plugin, an abstract/interface-only assembly, an unknown/incomplete CLR surface, or an unresolved base chain is not installed as a BepInEx plugin.
- The validator is bounded to 16 managed assemblies, 8 MiB per assembly and 32 MiB aggregate analysis input. Exceeding a bound produces an Unknown result and does not silently pass.
- This inspection does not load or execute the DLL. It verifies the static entrypoint shape expected by BepInEx IL2CPP; runtime binding, game API availability, Chainloader loading, and gameplay still require a device run.
- Keeps generic ZIP and standalone DLL installation paths unchanged. No Room schema or install-registry format change.
- Debug build uses `jp.androidmodmanager.phase34` and `0.34.0-phase34`; prior phase packages remain side by side.


### Phase 35 — Chainloader instantiation requirements are checked

- Extends managed TypeDef and MethodDef evidence with CLR visibility and static-method flags.
- AUMOD's entrypoint gate now requires a public concrete plugin class, a direct `BepInPlugin` attribute, the BepInEx Fusion IL2CPP `BasePlugin` inheritance chain, and a public parameterless instance constructor.
- The constructor rule mirrors the IL2CPP Chainloader's `Activator.CreateInstance(type)` call. A plugin without an instantiable public parameterless constructor is rejected before copy/deployment.
- The static check still does not load or execute the target assembly; it cannot prove native API binding, plugin Load execution, or gameplay behavior.
- Adds regression coverage for missing constructors and metadata visibility/static flags. Existing generic ZIP and standalone DLL flows remain unchanged.
- Debug build uses `jp.androidmodmanager.phase35` and `0.35.0-phase35`; prior phase apps remain side by side.


### Phase 36 — BepInPlugin constructor arguments are verified

- Reads the three serialized constructor arguments of `BepInEx.BepInPlugin(GUID, Name, Version)` directly from the CLR CustomAttribute blob. The DLL is never loaded or executed during inspection.
- Verifies that the GUID follows the character rule used by BepInEx Chainloader, that Name is not null, and that Version is parseable in the supported version format. Malformed blobs and unsupported named arguments remain Unknown and block AUMOD deployment.
- Corrects the entrypoint gate to match Chainloader type discovery: the class itself need not be public, but it must be concrete, inherit the IL2CPP BasePlugin chain, carry usable BepInPlugin metadata, and provide a public parameterless instance constructor for `Activator.CreateInstance(type)`.
- Adds synthetic managed-PE tests for decoding GUID/name/version, invalid values, undecodable metadata, internal plugin classes and constructor requirements.
- Existing generic ZIP and standalone DLL import/deployment flows remain unchanged. No Room schema or ownership-registry schema change.
- Debug build uses `jp.androidmodmanager.phase36` and `0.36.0-phase36`; earlier phase apps remain side by side.


### Phase 37 — native library routing is directly observable

- Replaces only the pinned FusionCore `NativeLibraryManager` source with an equivalent override that preserves its original symlink and ClassLoader native search-path behavior.
- Records `FUSION_NATIVE_ROUTING_INSTALLING`, `FUSION_NATIVE_ROUTING_READY`, and `FUSION_NATIVE_ROUTING_FAILED` around the actual native path setup. Failure detail is limited to exception class/message and the event journal remains app-private.
- The launch analyzer now gives a specific Native Library routing failure precedence over the generic Bootstrap error text, so symlink creation, hidden API reflection, or native path setup failures can be distinguished from later CoreCLR/game Application failures.
- Existing FusionCore native path setup behavior is not replaced with a new algorithm; this phase adds observability only. The final success event means path setup finished, not that every native library loaded or Unity/IL2CPP started.
- Adds regression coverage for native routing ready/failure/missing-event outcomes. No Room schema or MOD installation record format changes.
- Debug build uses `jp.androidmodmanager.phase37` and `0.37.0-phase37`; earlier phase builds remain side by side.


### Phase 38 — runtime event timeline and diagnostic copy

- The runtime report now shows the latest 30 events from the current launch session, including Bootstrap phases, native library routing, game Application initialization, and game Activity lifecycle.
- Adds a one-tap copy action for the runtime report. It combines the current status, phase/event timeline, plugin discovery/load records, errors and warnings, crash excerpt, and bounded BepInEx log excerpt into clipboard text.
- Event output stays bounded and does not include game chat, user account credentials, or message content. The copy is initiated only when the user presses the diagnostic copy button.
- When Bootstrap ends with a recorded error, the app waits briefly for the error event to be written, then terminates only the isolated `:fusion_runtime` process. This clears stale Instrumentation and GameClassLoader state before the next attempt; a normal game Activity handoff does not trigger process termination.
- Debug package uses `jp.androidmodmanager.phase38` and `0.38.0-phase38`; previous phase apps remain side by side.

### Phase 39 — Embedded runtime APK integrity gate
- Verify the final assembled APK contains the pinned ARM64 BepInEx and .NET runtime archives before uploading the CI artifact.
- Check the embedded archives' SHA-256, required core files, ZIP CRCs, duplicate entries, path safety and bounded entry counts.
- Check all 13 required ARM64 native libraries are present and non-empty.
- Validate the optional il2cpp2mono archive when it is present; its absence does not block the normal IL2CPP runtime path.
- The check reads package metadata and archive bytes only. It does not load or execute imported MODs, DLLs or native libraries.
- CI uploads the APK only after unit tests, APK assembly and embedded-runtime verification all pass.
- No Room schema migration, app-data format change, MOD install-path change or runtime launch behavior change.

**Phase 39 validation boundary:** A complete APK proves only that the expected runtime components were packaged. It does not prove physical-device Bootstrap startup, Unity/IL2CPP initialization, Chainloader completion, individual MOD loading or gameplay behavior. These still require device testing.

### Phase 40 — Safe runtime launch preflight
- Debug package uses `jp.androidmodmanager.phase40`, versionCode `40`, and `0.40.0-phase40`. It installs side-by-side with the Phase 38 app; app-private databases and imported files are not automatically migrated between package IDs.
- Before starting Bootstrap, calculate the uncompressed size of game APK `assets/` entries using the same scope as FusionCore's asset-copy routine.
- Reuse the existing asset cache only when its `.fusion_copied` fingerprint matches the installed base/split APK contents.
- Perform temporary create/write/sync/delete probes in the shared FusionCore directory and the app-private runtime directory.
- Require Assets copy size plus 128 MiB shared-storage headroom, and always reserve 256 MiB in app-private storage, even when some .NET files already exist, so a partial runtime extraction is never mistaken for a complete one.
- Block startup with a distinct user-facing reason when storage is unmounted, unwritable, unreadable or below the required reserve. Unknown asset sizes fail closed.
- Serialize concurrent launch calls, detect the dedicated `:fusion_runtime` process and apply an 8-second post-acceptance cooldown to prevent duplicate Bootstrap launches.
- Add pure unit tests for storage thresholds, boundary values, overflow and exact runtime-process identity.
- No Room schema migration, existing file/backup/profile format change, MOD install path change or FusionCore handoff/native routing modification.

**Phase 40 validation boundary:** These checks reduce avoidable storage failures and duplicate launch requests. They do not prove physical-device Bootstrap startup, Unity/IL2CPP initialization, BepInEx Chainloader completion, plugin loading or gameplay operation. Device verification remains required.
