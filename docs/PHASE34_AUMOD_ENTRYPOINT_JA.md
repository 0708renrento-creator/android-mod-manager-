# Phase 34 — AUMOD BepInEx IL2CPP entrypoint validation

## Why

A managed PE/CLR DLL is not automatically a BepInEx plugin. BepInEx IL2CPP's chainloader discovers concrete plugin classes that inherit from BepInEx.Unity.IL2CPP.BasePlugin and carry BepInEx.BepInPlugin metadata. Copying any managed DLL into BepInEx/plugins is not enough.

## What is now inspected

The manager's bounded ECMA-335 metadata reader now retains TypeDef.Extends, abstract/interface flags and which TypeDef rows have a custom attribute constructed from BepInEx.BepInPlugin. The AUMOD entrypoint analyzer verifies the declared entry assembly and all declared managed-library payloads, including their manifest SHA-256 values. It then resolves a candidate plugin type's base class through same-package managed-library assemblies until it reaches BepInEx.Unity.IL2CPP.BasePlugin.

Deployment requires at least one concrete attributed plugin type. Missing BepInPlugin metadata, a type that does not derive from BasePlugin, an abstract/interface-only candidate, ambiguous assembly identities, oversized payloads or unsupported/incomplete metadata are not treated as success. Unknown cases stop the AUMOD deployment rather than relying on filename guesses.

Analysis limits are 16 managed assemblies, 8 MiB per assembly and 32 MiB total. The parser does not load or execute the inspected code.

## Integration points

The validator runs both during AUMOD preflight and again immediately before the install pipeline. Thus a package that passes the import-time format check but is not a BepInEx IL2CPP plugin is rejected before files are copied. Existing generic ZIP and standalone DLL paths are unchanged.

## Remaining boundary

This verifies the entrypoint's static metadata shape, not whether FusionCore's precise runtime assemblies bind every method and type reference. It also does not prove that Bootstrap works on a particular device, CoreCLR/IL2CPP initializes, Chainloader loads the plugin, or that its functions work in a live game. Those require a physical Android device and current BepInEx/FusionCore logs.

AUMOD runtimeApi 1.0 is still a package declaration; a protocol-level handshake between the package and the embedded runtime has not yet been implemented.
