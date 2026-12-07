#!/usr/bin/env python3
"""Publish verified phone/TV artifacts on main without requiring a manual tag."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile


APK_NAMES = ("oabos-arm64-v8a-release.apk", "oabos-tv-release.apk")


def gh(*arguments):
    return subprocess.check_output(["gh", *arguments], text=True, stderr=subprocess.PIPE)


def release(repo, tag):
    try:
        return json.loads(gh("api", f"repos/{repo}/releases/{tag}"))
    except subprocess.CalledProcessError as error:
        # A missing release is expected on the first run; auth/network errors are not.
        if "(HTTP 404)" in error.stderr:
            return None
        raise


def publish(assets, target, requested_tag=""):
    manifest_path = assets / "oabos-update.json"
    incoming = json.loads(manifest_path.read_text())
    version = incoming["versionName"]
    if not re.fullmatch(r"\d+\.\d+\.\d+", version) or incoming["versionCode"] < 1:
        raise ValueError("Expected a stable Android app version")
    tag = "v" + version
    if requested_tag and requested_tag != tag:
        raise ValueError("Git tag must match the APK versionName")
    apks = incoming["apks"]
    if len(apks) != 2 or {apk["name"] for apk in apks} != set(APK_NAMES):
        raise ValueError("Both phone and TV APKs are required")
    for apk in apks:
        path = assets / apk["name"]
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        if path.stat().st_size != apk["size"] or digest != apk["sha256"]:
            raise ValueError(f"Release APK does not match the update manifest: {path.name}")

    repo = os.environ["GH_REPO"]
    existing = release(repo, "tags/" + tag)
    if existing is not None and not existing["draft"]:
        print(f"{tag} is already published; increase versionName and versionCode for a new release.")
        return
    if existing is not None and existing["target_commitish"] != target:
        raise ValueError("The draft release belongs to another commit; increase the app version or remove that draft before retrying")

    latest = release(repo, "latest")
    if latest is not None:
        with tempfile.TemporaryDirectory() as directory:
            gh("release", "download", latest["tag_name"], "--pattern", "oabos-update.json", "--dir", directory)
            previous = json.loads((Path(directory) / "oabos-update.json").read_text())
        if incoming["versionCode"] <= previous["versionCode"]:
            raise ValueError("Increase Android versionCode before publishing a new release")

    if existing is None:
        arguments = ["release", "create", tag, "--target", target, "--draft", "--title", f"OAbos {tag}", "--generate-notes"]
        if requested_tag:
            arguments.append("--verify-tag")
        gh(*arguments)
    gh("release", "upload", tag, *(str(assets / name) for name in (*APK_NAMES, manifest_path.name)), "--clobber")
    gh("release", "edit", tag, "--draft=false", "--latest")
    print(f"Published {tag} with both APKs and the update manifest.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--target", required=True)
    parser.add_argument("--tag", default="")
    args = parser.parse_args()
    try:
        publish(args.assets, args.target, args.tag)
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.stderr.strip()) from error


if __name__ == "__main__":
    main()
