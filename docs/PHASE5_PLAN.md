# Phase 5 — Compatibility, dependency, and conflict diagnostics

Status: design baseline. No game-side installation or activation is included in this phase.

## Objective
Turn imported files and profile membership into an explainable compatibility assessment. The manager must distinguish facts read from files, user-provided metadata, and unknown values. It must never label a MOD as safe or compatible solely because its filename or architecture looks plausible.

## Scope

### 1. Compatibility report
- Add a per-file report with detected format, CPU architecture, target game version, loader, declared dependencies, and evidence source.
- Use explicit states: Compatible (all required evidence matches), Incompatible (a known requirement conflicts), and Unknown (missing or unverifiable evidence).
- Show warnings separately from hard incompatibilities.
- Never treat a Windows PE/DLL as Android-loadable. Never execute a file to test it.

### 2. Dependency inventory
- Parse dependency declarations only from recognized, bounded JSON/XML manifests.
- Store dependency name, version range, optional/required flag, and source file.
- Resolve only against files already imported or a user-approved trusted catalog.
- Report missing, ambiguous, and version-mismatched dependencies. Do not silently download or install dependencies in Phase 5.

### 3. Profile conflict analysis
- Detect duplicate package/mod identifiers and conflicting declared versions.
- Detect mutually exclusive loader declarations and incompatible game-version constraints.
- Explain the exact evidence behind each conflict.
- Block a profile from being marked as ready when a hard conflict exists; do not change game files.

### 4. Loader and runtime inventory
- Maintain a catalog model for loader/runtime name, platform, supported game-version range, architecture, source URL, and verification state.
- Distinguish catalog metadata from a runtime actually installed on the device.
- Mark unverified community entries as unverified; no silent trust promotion.

### 5. Data and migration
- Add Room migration v3 to v4 with schema export enabled.
- Preserve all existing imported-file, metadata, profile, and profile-file records.
- Add migration tests for empty and populated v3 databases.
- Add tests for malformed manifests, oversized input, missing dependencies, version conflicts, and duplicate identifiers.

## UI
- Add a compatibility summary to each file detail.
- Add a profile diagnostics screen with filterable errors and warnings.
- Keep the existing file, profile, backup, restore, and export flows intact.
- Use mobile-first layouts and Japanese/English string resources.

## Acceptance criteria
1. A known mismatch is reported as Incompatible with a human-readable reason.
2. Missing evidence is reported as Unknown, never optimistically Compatible.
3. A PC DLL is always marked as not directly executable by the Android game runtime.
4. Dependency and conflict results are deterministic and covered by unit tests.
5. Existing v3 user data survives migration without loss.
6. ZIP backup and restore still pass regression tests.
7. CI builds the APK and runs unit tests; artifacts are uploaded only when checks pass.
8. No code is executed from imported MODs and no other app's private storage is modified.

## Explicitly out of scope
- Injecting code into Among Us, modifying its APK, bypassing protections, or altering private game data.
- Claiming FusionCore or another runtime is supported without a verified Android build, device test, and compatible game version.
- Automatically downloading or applying untrusted files.
