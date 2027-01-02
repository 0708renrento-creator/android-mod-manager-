# Phase 36 — BepInPlugin attribute metadata validation

## BepInEx contract

The pinned BepInEx Chainloader's `ToPluginInfo` path reads the direct `BepInPlugin` attribute, rejects a null/illegal GUID, a null parsed Version, or a null Name, and only then creates plugin metadata. The IL2CPP Chainloader later instantiates the concrete plugin type through `Activator.CreateInstance(type)` and calls `Load()`.

## Implementation

The managed PE metadata reader now resolves the CustomAttribute row attached to each TypeDef through the BepInEx.Core `BepInPlugin::.ctor` MemberRef. It reads the CustomAttribute blob's prolog, three SerString arguments (GUID, Name, Version) and named-argument count. No DLL code is loaded or executed.

The AUMOD entrypoint validator requires a decoded BepInPlugin attribute with a GUID using the same ASCII character set as Chainloader, a non-null Name, and a parseable numeric/SemVer-style Version. Malformed or unsupported attribute blobs stay Unknown and block deployment. The class itself may be non-public, as Chainloader does not require TypeDef public visibility; it must be concrete and have a public parameterless instance constructor.

## Safety and compatibility boundary

Inspection is bounded by existing metadata and archive limits. It does not establish that the package's runtime references match every method in the embedded BepInEx distribution, that the assembly loads under CoreCLR/IL2CPP, that Chainloader invokes `Load()` successfully, or that the MOD works in a live match. Those remain runtime/device tests.
