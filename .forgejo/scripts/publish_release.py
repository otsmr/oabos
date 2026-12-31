#!/usr/bin/env python3
"""Publish the verified phone/TV APKs and update manifest as one Forgejo release."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import urllib.error
import urllib.parse
import urllib.request

APK_NAMES = ("oabos-arm64-v8a-release.apk", "oabos-tv-release.apk")
MANIFEST = "oabos-update.json"


class Forgejo:
    def __init__(self, server, repo, token):
        self.base = f"{server.rstrip('/')}/api/v1/repos/{repo}"
        self.web = f"{server.rstrip('/')}/{repo}"
        self.token = token

    def request(self, method, url, data=None, content_type="application/json"):
        request = urllib.request.Request(url, data=data, method=method, headers={
            "Authorization": f"token {self.token}", "Content-Type": content_type, "Accept": "*/*"})
        with urllib.request.urlopen(request, timeout=600) as response:
            return response.read()

    def api(self, method, path, body=None):
        data = None if body is None else json.dumps(body).encode()
        result = self.request(method, self.base + path, data)
        return json.loads(result) if result else None

    def releases(self):
        result, page = [], 1
        while batch := self.api("GET", f"/releases?limit=50&page={page}"):
            result += batch
            page += 1
        return result

    def manifest(self, tag):
        return json.loads(self.request("GET", f"{self.web}/releases/download/{tag}/{MANIFEST}"))

    def upload(self, release_id, path):
        # Sent as the raw request body, so the APK is stored unchanged.
        url = f"{self.base}/releases/{release_id}/assets?name={urllib.parse.quote(path.name)}"
        self.request("POST", url, path.read_bytes(), "application/octet-stream")


def publish(forgejo, assets, target, requested_tag=""):
    incoming = json.loads((assets / MANIFEST).read_text())
    version = incoming["versionName"]
    if not re.fullmatch(r"\d+\.\d+\.\d+", version) or incoming["versionCode"] < 1:
        raise ValueError("Expected a stable Android app version")
    tag = "v" + version
    if requested_tag and requested_tag != tag:
        raise ValueError("Git tag must match the APK versionName")
    if len(incoming["apks"]) != 2 or {apk["name"] for apk in incoming["apks"]} != set(APK_NAMES):
        raise ValueError("Both phone and TV APKs are required")
    for apk in incoming["apks"]:
        payload = (assets / apk["name"]).read_bytes()
        if len(payload) != apk["size"] or hashlib.sha256(payload).hexdigest() != apk["sha256"]:
            raise ValueError(f"Release APK does not match the update manifest: {apk['name']}")

    releases = forgejo.releases()
    published = [item for item in releases if not item["draft"] and not item["prerelease"]]
    if any(item["tag_name"] == tag for item in published):
        print(f"{tag} is already published; increase versionName and versionCode for a new release.")
        return
    for item in published:
        if any(asset["name"] == MANIFEST for asset in item["assets"]):
            if incoming["versionCode"] <= forgejo.manifest(item["tag_name"])["versionCode"]:
                raise ValueError("Increase Android versionCode before publishing a new release")
            break  # Newest first: only the latest release matters.
    # A draft is left over from a failed upload. Start again instead of mixing builds.
    for item in releases:
        if item["draft"] and item["tag_name"] == tag:
            forgejo.api("DELETE", f"/releases/{item['id']}")

    release = forgejo.api("POST", "/releases", {
        "tag_name": tag, "target_commitish": target, "name": f"OAbos {tag}", "draft": True})
    for name in (*APK_NAMES, MANIFEST):
        forgejo.upload(release["id"], assets / name)
    forgejo.api("PATCH", f"/releases/{release['id']}", {"draft": False})
    print(f"Published {tag} with both APKs and the update manifest.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--target", required=True)
    parser.add_argument("--tag", default="")
    args = parser.parse_args()
    forgejo = Forgejo(os.environ["FORGEJO_SERVER"], os.environ["FORGEJO_REPOSITORY"], os.environ["FORGEJO_TOKEN"])
    try:
        publish(forgejo, args.assets, args.target, args.tag)
    except urllib.error.HTTPError as error:
        raise SystemExit(f"Forgejo returned HTTP {error.code} for {error.url}: {error.read(500).decode(errors='replace')}") from error


if __name__ == "__main__":
    main()
