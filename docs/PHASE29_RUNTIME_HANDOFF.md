# Phase 29 — FusionCore public launch handoff

## Scope

Phase 29 inspects the Android component boundary used by the public FusionCore launcher. It does not inject code, invoke hidden activities, or claim that game startup or plugin loading has been proven.

## Upstream source evidence

Inspected upstream FusionCore source:
- `fusionApp/src/main/AndroidManifest.xml`
- `fusionApp/src/main/java/dev/allofus/fusioncore/SelectorActivity.java`
- `fusionApp/src/main/java/dev/allofus/fusioncore/BootstrapActivity.java`

Repository: https://github.com/All-Of-Us-Mods/FusionCore

The manifest declares:
- `dev.allofus.fusioncore.SelectorActivity` as exported and as the MAIN/LAUNCHER activity.
- `dev.allofus.fusioncore.BootstrapActivity` as non-exported.

The selector starts BootstrapActivity internally and supplies target package and FusionCore settings extras. Therefore a third-party manager can safely open the public selector, but cannot directly start the internal bootstrap activity using a normal external intent.

## App changes

- Query the installed FusionCore package for the actual exported state of SelectorActivity and BootstrapActivity.
- Treat missing/unreadable activity metadata as UNKNOWN rather than assuming it is available.
- Block the launch-candidate result when the public selector is not confirmed exported.
- Explain the supported route in the preflight details.
- Keep the existing public FusionCore launcher handoff. The user still selects Among Us inside FusionCore.
- Add unit tests for exported, non-exported and unknown activity states.
- Bump the debug app to versionCode 29 / versionName 0.29.0-phase29 / applicationId suffix .phase29 so earlier installs remain side-by-side.

## Verification boundary

This static/component check does not prove:
- that the installed FusionCore build matches the inspected upstream source revision;
- that FusionCore's bootstrap can start the installed Among Us build;
- that BepInEx initializes successfully;
- that a particular plugin loads or is gameplay-compatible;
- that Starlight-free gameplay works on a physical Android device.

The next runtime step requires a real device launch and log evidence from the installed FusionCore build. Do not infer success from APK ABI checks or the activity export flags alone.
