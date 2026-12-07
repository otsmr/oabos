#!/usr/bin/env python3
"""Describe verified release APKs for the app's GitHub updater."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shlex
import subprocess


def apk_info(badging):
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.M)
    sdk = re.search(r"^sdkVersion:'(\d+)'", badging, re.M)
    abis = re.search(r"^native-code: (.+)$", badging, re.M)
    if not package or not sdk or not abis or "application-debuggable" in badging:
        raise ValueError("Expected a non-debuggable APK with package, SDK and ABI metadata")
    return {"package": package[1], "versionCode": int(package[2]), "versionName": package[3],
            "minSdk": int(sdk[1]), "abis": shlex.split(abis[1])}


def manifest(apks, tag=""):
    first = apks[0][1]
    if first["package"] != "de.oabos.app" or first["versionCode"] < 1:
        raise ValueError("Unexpected application package or version")
    if not re.fullmatch(r"\d+\.\d+\.\d+", first["versionName"]):
        raise ValueError("A stable semantic version is required")
    if tag and tag != "v" + first["versionName"]:
        raise ValueError("Git tag must match the APK versionName")
    result = {"schema": 1, "versionCode": first["versionCode"], "versionName": first["versionName"],
              "minSdk": first["minSdk"], "apks": []}
    for path, info in apks:
        if any(info[key] != first[key] for key in ("package", "versionCode", "versionName", "minSdk")):
            raise ValueError("Phone and TV APKs must have matching package, version and minimum SDK")
        if path.name == "oabos-arm64-v8a-release.apk" and info["abis"] != ["arm64-v8a"]:
            raise ValueError("The phone APK must contain only arm64-v8a")
        if path.name == "oabos-tv-release.apk" and not {"arm64-v8a", "armeabi-v7a"}.issubset(info["abis"]):
            raise ValueError("The TV APK must support 32-bit and 64-bit ARM")
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        result["apks"].append({"name": path.name, "abis": info["abis"], "size": path.stat().st_size, "sha256": digest})
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--aapt", required=True)
    parser.add_argument("--phone", type=Path, required=True)
    parser.add_argument("--tv", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--tag", default="")
    args = parser.parse_args()
    apks = [(path, apk_info(subprocess.check_output([args.aapt, "dump", "badging", str(path)], text=True)))
            for path in (args.phone, args.tv)]
    args.output.write_text(json.dumps(manifest(apks, args.tag), indent=2) + "\n")


if __name__ == "__main__":
    main()
