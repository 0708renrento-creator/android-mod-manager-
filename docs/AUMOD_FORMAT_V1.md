# AUMOD Android MOD Package v1

Phase 26 introduces the first version of the Android MOD Manager's own package container. This is a package-format and validation milestone only; it is not yet a game-process loader.

## Goals

- A mobile MOD has an explicit Android target instead of being inferred from a ZIP filename.
- The package declares the exact Among Us Android package, supported runtime API, ABI, game version, entry assembly, dependencies and conflicts.
- Every payload is enumerated and protected by a SHA-256 declaration.
- The manager rejects path traversal, ambiguous paths, unlisted files, duplicate entries, unsupported native payloads and malformed managed assemblies before any future deployment step.

## Container

An .aumod file is a ZIP container containing exactly one manifest at its root:

- aumod.json
- the files declared in files

The manifest itself is not included in the files hash list. Every other file in the archive must appear exactly once in files. Directory entries may be present, but must not contain data.

## Manifest example

The digest below is illustrative; package builders must put the actual SHA-256 of each payload file.

~~~json
{
  "format": "AUMOD",
  "formatVersion": 1,
  "mod": {
    "id": "com.example.samplemod",
    "name": "Sample Mobile Mod",
    "version": "1.0.0",
    "author": "Example Author"
  },
  "target": {
    "platform": "android",
    "gamePackage": "com.innersloth.spacemafia",
    "runtime": "android-mod-manager",
    "runtimeApi": "1.0",
    "gameVersion": "2026.12.1",
    "abi": ["arm64-v8a"]
  },
  "entryAssembly": "payload/SampleMod.dll",
  "dependencies": [
    {
      "id": "com.example.shared",
      "versionRange": "1.*",
      "optional": false
    }
  ],
  "conflicts": ["com.example.conflicting"],
  "files": [
    {
      "path": "payload/SampleMod.dll",
      "sha256": "replace-with-64-hex-character-sha256",
      "role": "entrypoint"
    },
    {
      "path": "assets/roles.bundle",
      "sha256": "replace-with-64-hex-character-sha256",
      "role": "asset"
    }
  ]
}
~~~

## v1 constraints

- format must be AUMOD and formatVersion must be 1.
- target.platform must be android.
- target.gamePackage must be com.innersloth.spacemafia.
- target.runtime must be android-mod-manager and runtimeApi must be 1.0.
- v1 package validation currently accepts arm64-v8a only.
- The target game version must be explicit; wildcard values are not accepted.
- Exactly one file must use the entrypoint role. It must match entryAssembly and be a managed PE/CLR DLL.
- Other managed assemblies use managed-library. Non-code payloads use asset or config.
- For runtimeApi 1.0, the entryAssembly must contain at least one public, concrete class with a directly-declared BepInEx.BepInPlugin custom attribute and a base-type chain that resolves to BepInEx.Unity.IL2CPP.BasePlugin. The chain may pass through managed-library assemblies declared in the same package.
- The plugin class must have a public, parameterless instance constructor so BepInEx IL2CPP Chainloader can instantiate it. The plugin class itself is not required to be public; the static check follows the Chainloader's actual type-discovery behavior.
- The direct BepInPlugin attribute must decode to a GUID containing only ASCII letters, digits, dot, underscore or hyphen, a non-null Name, and a parseable Version. Invalid metadata is rejected; unsupported or malformed attribute blobs are Unknown and are not accepted.
- The manager checks the entry class's CLR metadata without executing it. An unknown or incomplete metadata surface, unresolved TypeSpec base, missing plugin attribute, or different loader base class is not accepted for AUMOD deployment.
- Native .so libraries, Windows executables, APK/DEX/JAR payloads, common script/bytecode extensions, and DLLs mislabelled as assets/config are rejected. Asset/config payloads are also checked for common PE, ELF, DEX, Mach-O, Java class, WebAssembly, nested archive, gzip and shell-script signatures.
- Payload count is capped at 128; managed assemblies at 16; archive entries at 256; one payload file at 128 MiB; total expanded payload at 256 MiB; manifest at 256 KiB; archive at 512 MiB.
- IDs are stable lowercase identifiers. Dependency IDs and conflict IDs must be unique.

## Safety and compatibility boundary

The validator reads ZIP entries, hashes and PE/CLR headers without extracting files or executing code. It caps JSON nesting at 64 levels, rejects file/directory path-prefix collisions, and rechecks the archive SHA-256 after scanning to detect concurrent modification. A managed DLL must map the CLR data directory to a valid CLR header and a BSJB metadata-root signature. The initial package inspector's valid report means only that the package structure, target declaration, managed entrypoint header and declared payload hashes are internally consistent. Before AUMOD deployment, Phase 34 also runs the BepInEx entrypoint metadata check described above. Neither result proves successful runtime binding or in-game operation.

It does not prove that:
- a custom Android MOD runtime is present or operational;
- the DLL was compiled against the installed Among Us IL2CPP bindings;
- required Unity, BepInEx, Harmony or Il2CppInterop APIs exist;
- the MOD loads in the game process;
- gameplay features work or are safe in a live match.

The embedded FusionCore runtime and AUMOD payload deployment now exist in later phases. Phase 34 verifies the static BepInEx IL2CPP plugin entrypoint shape before deployment, but the AUMOD runtime API handshake, physical-device CoreCLR/IL2CPP startup, Chainloader plugin discovery, and in-game behavior are still not verified. Existing ZIP/DLL/FusionCore workflows remain separate and unchanged.

## Next runtime milestones

1. Build the Android game-process runtime from an auditable FusionCore fork or a compatible runtime implementation.
2. Expose a versioned package API and runtime handshake; reject packages built for another runtime API.
3. Stage AUMOD payloads atomically, verify hashes again at install time, and maintain rollback/ownership records.
4. Launch the game through the owned runtime path and collect loader logs.
5. Validate a minimal sample MOD on a physical Android device before declaring AUMOD v1 runtime support.
