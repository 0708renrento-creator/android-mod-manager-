# Embedded FusionCore runtime — third-party notices

This project pins the upstream FusionCore repository as a Git submodule:

- Repository: https://github.com/All-Of-Us-Mods/FusionCore
- Pinned revision: `37cd79c057a3807d885f9010a7ec1d9a54f2c2fa`
- License: GNU General Public License v3.0 (GPL-3.0)
- Upstream license file: `third_party/FusionCore/LICENSE`

The Android library module compiles the pinned upstream Java/Kotlin, resources, ARM64 native libraries, CoreCLR runtime assets, and BepInEx Fusion assets into the MOD Manager package. Local overrides are applied to the activity-host bridge and fallback stub activities; these changes are maintained under `fusioncore-runtime/src/overrides`.

When distributing the combined APK, preserve the GPL-3.0 notices and provide the complete corresponding source for the distributed build, including the local overrides and build scripts. The public repository plus its pinned submodule is intended to provide that source. Review the license obligations before creating any separate distribution channel.
