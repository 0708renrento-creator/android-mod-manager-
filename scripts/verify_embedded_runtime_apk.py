#!/usr/bin/env python3
"""Verify that a built APK contains a complete, uncorrupted ARM64 FusionCore runtime."""
from __future__ import annotations

import argparse
import hashlib
import shutil
import sys
import tempfile
import zipfile
from collections import Counter
from pathlib import Path

# SHA-256 pins for the assets in the FusionCore submodule revision referenced by
# third_party/FusionCore. Update these only when intentionally updating that revision.
REQUIRED_ASSETS = {
    "assets/BepInEx-arm64.zip": {
        "sha256": "cde9352c7fa85b9f27c2682a3d1ea6e2a5bfbd8fee837c01387c4b61ddd9d3e0",
        "max_bytes": 16 * 1024 * 1024,
        "required_entries": {
            "core/BepInEx.Core.dll",
            "core/BepInEx.Unity.IL2CPP.dll",
            "core/0Harmony.dll",
        },
    },
    "assets/dotnet-arm64.zip": {
        "sha256": "a25c4d9f2bc9c8b8221ceb9b4462fc5bb145a135112110b3441eee093c6dcb78",
        "max_bytes": 64 * 1024 * 1024,
        "required_entries": {
            "System.Private.CoreLib.dll",
            "Microsoft.NETCore.App.runtimeconfig.json",
        },
    },
}

OPTIONAL_MONO_ASSET = "assets/il2cpp2mono-arm64.zip"
OPTIONAL_MONO_SHA256 = "5c499e1b1af18b0566f375b9708597a3fc00f9cf223320404cf932f430737e88"

REQUIRED_ARM64_LIBRARIES = {
    "libSystem.Globalization.Native.so",
    "libSystem.IO.Compression.Native.so",
    "libSystem.Native.so",
    "libSystem.Security.Cryptography.Native.OpenSsl.so",
    "libclrjit.so",
    "libcoreclr.so",
    "libcrypto.so",
    "libdobby.so",
    "libfusion.so",
    "libmain.so",
    "libmscordaccore.so",
    "libmscordbi.so",
    "libssl.so",
}

CHUNK_SIZE = 1024 * 1024
MAX_INNER_ENTRIES = 2_000


class VerificationError(Exception):
    """The APK is missing or contains an invalid runtime component."""


def sha256_stream(stream) -> str:
    digest = hashlib.sha256()
    while True:
        chunk = stream.read(CHUNK_SIZE)
        if not chunk:
            break
        digest.update(chunk)
    return digest.hexdigest()


def verify_embedded_archive(apk: zipfile.ZipFile, name: str, expected_sha: str,
                            max_bytes: int, required_entries: set[str]) -> tuple[int, str]:
    info = apk.getinfo(name)
    if info.file_size <= 0 or info.file_size > max_bytes:
        raise VerificationError(f"{name}: unexpected size ({info.file_size} bytes)")

    with apk.open(name) as source:
        actual_sha = sha256_stream(source)
    if actual_sha != expected_sha:
        raise VerificationError(f"{name}: SHA-256 mismatch ({actual_sha})")

    # Use a temporary file so the .NET archive is not held in RAM all at once.
    with tempfile.TemporaryFile() as temporary:
        with apk.open(name) as source:
            shutil.copyfileobj(source, temporary, CHUNK_SIZE)
        temporary.seek(0)
        try:
            with zipfile.ZipFile(temporary) as inner:
                entries = inner.infolist()
                if len(entries) > MAX_INNER_ENTRIES:
                    raise VerificationError(f"{name}: too many ZIP entries ({len(entries)})")

                names = [entry.filename for entry in entries]
                duplicates = [entry for entry, count in Counter(names).items() if count > 1]
                if duplicates:
                    raise VerificationError(f"{name}: duplicate ZIP entries ({duplicates[:5]})")

                for entry_name in names:
                    parts = entry_name.replace("\\", "/").split("/")
                    if entry_name.startswith("/") or "\\" in entry_name or any(
                        part in {".", ".."} for part in parts
                    ):
                        raise VerificationError(f"{name}: unsafe inner path ({entry_name})")

                missing = required_entries - set(names)
                if missing:
                    raise VerificationError(f"{name}: required entries missing ({sorted(missing)})")

                corrupt = inner.testzip()
                if corrupt:
                    raise VerificationError(f"{name}: CRC failure ({corrupt})")
                uncompressed_size = sum(entry.file_size for entry in entries if not entry.is_dir())

        except zipfile.BadZipFile as error:
            raise VerificationError(f"{name}: invalid ZIP archive ({error})") from error

    return uncompressed_size, actual_sha


def verify_runtime_storage_metadata(apk: zipfile.ZipFile,
                                    verified: dict[str, tuple[int, str]]) -> None:
    metadata_name = "assets/fusioncore-runtime-storage.properties"
    if metadata_name not in apk.namelist():
        raise VerificationError(f"required runtime size metadata is missing: {metadata_name}")
    raw = apk.read(metadata_name)
    if len(raw) > 4096:
        raise VerificationError("runtime storage metadata is unexpectedly large")
    try:
        properties = {}
        for line in raw.decode("ascii").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or line.startswith("!"):
                continue
            if "=" not in line:
                raise ValueError("invalid properties line")
            key, value = line.split("=", 1)
            properties[key.strip()] = value.strip()
    except (UnicodeDecodeError, ValueError) as error:
        raise VerificationError(f"invalid runtime storage metadata ({error})") from error

    bepinex_size, bepinex_hash = verified["assets/BepInEx-arm64.zip"]
    dotnet_size, dotnet_hash = verified["assets/dotnet-arm64.zip"]
    expected = {
        "format_version": "1",
        "bepinex_uncompressed_bytes": str(bepinex_size),
        "dotnet_uncompressed_bytes": str(dotnet_size),
        "bepinex_sha256": bepinex_hash,
        "dotnet_sha256": dotnet_hash,
    }
    for key, expected_value in expected.items():
        if properties.get(key) != expected_value:
            raise VerificationError(
                f"runtime storage metadata mismatch for {key}: "
                f"expected {expected_value}, got {properties.get(key)!r}"
            )


def verify_apk(apk_path: Path) -> list[str]:
    if not apk_path.is_file():
        raise VerificationError(f"APK not found: {apk_path}")

    results: list[str] = []
    try:
        with zipfile.ZipFile(apk_path) as apk:
            names = apk.namelist()
            duplicates = [entry for entry, count in Counter(names).items() if count > 1]
            if duplicates:
                raise VerificationError(f"APK contains duplicate entries ({duplicates[:5]})")

            verified_runtime: dict[str, tuple[int, str]] = {}
            for asset, spec in REQUIRED_ASSETS.items():
                if asset not in names:
                    raise VerificationError(f"required runtime asset is missing: {asset}")
                verified_runtime[asset] = verify_embedded_archive(
                    apk,
                    asset,
                    spec["sha256"],
                    spec["max_bytes"],
                    spec["required_entries"],
                )
                results.append(f"OK {asset}")

            verify_runtime_storage_metadata(apk, verified_runtime)
            results.append("OK runtime extraction size/hash metadata")

            if OPTIONAL_MONO_ASSET in names:
                verify_embedded_archive(
                    apk,
                    OPTIONAL_MONO_ASSET,
                    OPTIONAL_MONO_SHA256,
                    32 * 1024 * 1024,
                    set(),
                )
                results.append(f"OK optional {OPTIONAL_MONO_ASSET}")
            else:
                results.append(f"INFO optional asset absent: {OPTIONAL_MONO_ASSET}")

            present = {
                entry.rsplit("/", 1)[-1]
                for entry in names
                if entry.startswith("lib/arm64-v8a/") and entry.endswith(".so")
            }
            missing_libraries = REQUIRED_ARM64_LIBRARIES - present
            if missing_libraries:
                raise VerificationError(
                    "required ARM64 native libraries are missing: "
                    + ", ".join(sorted(missing_libraries))
                )

            for library in REQUIRED_ARM64_LIBRARIES:
                info = apk.getinfo(f"lib/arm64-v8a/{library}")
                if info.file_size <= 0:
                    raise VerificationError(f"empty native library: {library}")
            results.append(f"OK {len(REQUIRED_ARM64_LIBRARIES)} required ARM64 native libraries")
    except zipfile.BadZipFile as error:
        raise VerificationError(f"invalid APK ZIP ({error})") from error

    return results


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path, help="APK generated by assembleDebug")
    args = parser.parse_args()

    try:
        results = verify_apk(args.apk)
    except (OSError, VerificationError) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1

    for result in results:
        print(result)
    print("Embedded FusionCore runtime verification: PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
