import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from publish_android_release import APK_NAMES, publish


class PublishAndroidReleaseTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.assets = Path(directory.name)
        self.metadata = {"versionName": "0.3.1", "versionCode": 19, "apks": []}
        for name in APK_NAMES:
            payload = name.encode()
            (self.assets / name).write_bytes(payload)
            self.metadata["apks"].append({"name": name, "size": len(payload), "sha256": hashlib.sha256(payload).hexdigest()})
        self.save_manifest()
        self.existing = None
        self.previous_code = None
        self.upload_fails = False
        self.calls = []
        self.target = "a" * 40
        self.environment = patch.dict(os.environ, GH_REPO="owner/repo")
        self.environment.start()
        self.addCleanup(self.environment.stop)
        github = patch("publish_android_release.gh", side_effect=self.fake_gh)
        self.github = github.start()
        self.addCleanup(github.stop)

    def save_manifest(self):
        (self.assets / "oabos-update.json").write_text(json.dumps(self.metadata))

    def fake_gh(self, *arguments):
        self.calls.append(arguments)
        if arguments[0] == "api":
            value = self.existing if "/tags/" in arguments[1] else (
                {"tag_name": "v0.3.0"} if self.previous_code is not None else None)
            if value is None:
                raise subprocess.CalledProcessError(1, arguments, stderr="gh: Not Found (HTTP 404)")
            return json.dumps(value)
        if arguments[:2] == ("release", "download"):
            (Path(arguments[-1]) / "oabos-update.json").write_text(json.dumps({"versionCode": self.previous_code}))
        if arguments[:2] == ("release", "upload") and self.upload_fails:
            raise subprocess.CalledProcessError(1, arguments, stderr="Upload failed")
        return ""

    def test_main_build_creates_tag_at_built_commit_and_publishes_all_assets(self):
        publish(self.assets, self.target)
        changes = [call for call in self.calls if call[0] == "release"]
        self.assertEqual([call[1] for call in changes], ["create", "upload", "edit"])
        self.assertIn("--draft", changes[0])
        self.assertEqual(changes[0][changes[0].index("--target") + 1], self.target)
        self.assertEqual(changes[0][2], "v0.3.1")
        self.assertNotIn("--verify-tag", changes[0])
        self.assertEqual(changes[1][3:-1], tuple(str(self.assets / name) for name in (*APK_NAMES, "oabos-update.json")))
        self.assertEqual(changes[2], ("release", "edit", "v0.3.1", "--draft=false", "--latest"))

    def test_explicit_tag_still_requires_the_existing_matching_tag(self):
        publish(self.assets, self.target, "v0.3.1")
        self.assertIn("--verify-tag", next(call for call in self.calls if call[:2] == ("release", "create")))
        self.calls.clear()
        with self.assertRaises(ValueError):
            publish(self.assets, self.target, "v0.4.0")
        self.assertEqual(self.calls, [])

    def test_published_release_is_immutable(self):
        self.existing = {"draft": False}
        publish(self.assets, self.target)
        self.assertEqual(len(self.calls), 1)

    def test_draft_can_be_completed_on_retry(self):
        self.existing = {"draft": True, "target_commitish": self.target}
        publish(self.assets, self.target)
        self.assertFalse(any(call[:2] == ("release", "create") for call in self.calls))
        self.assertEqual(self.calls[-1][:2], ("release", "edit"))

    def test_draft_for_another_commit_cannot_receive_different_apks(self):
        self.existing = {"draft": True, "target_commitish": "b" * 40}
        with self.assertRaises(ValueError):
            publish(self.assets, self.target)
        self.assertFalse(any(call[0] == "release" for call in self.calls))

    def test_version_code_must_increase_for_app_updates(self):
        self.previous_code = 19
        with self.assertRaises(ValueError):
            publish(self.assets, self.target)
        self.assertFalse(any(call[:2] == ("release", "create") for call in self.calls))
        self.previous_code = 18
        publish(self.assets, self.target)
        self.assertEqual(self.calls[-1][:2], ("release", "edit"))

    def test_missing_or_unpacked_or_corrupted_apks_cannot_be_published(self):
        phone = self.assets / APK_NAMES[0]
        phone.write_bytes(b"corrupt")
        with self.assertRaises(ValueError):
            publish(self.assets, self.target)
        phone.unlink()
        with self.assertRaises(FileNotFoundError):
            publish(self.assets, self.target)
        self.assertEqual(self.calls, [])

    def test_auth_failure_is_not_treated_as_a_missing_release(self):
        self.github.side_effect = subprocess.CalledProcessError(1, "gh", stderr="gh: Forbidden (HTTP 403)")
        with self.assertRaises(subprocess.CalledProcessError):
            publish(self.assets, self.target)

    def test_upload_failure_never_publishes_an_incomplete_release(self):
        self.upload_fails = True
        with self.assertRaises(subprocess.CalledProcessError):
            publish(self.assets, self.target)
        self.assertFalse(any(call[:2] == ("release", "edit") for call in self.calls))


if __name__ == "__main__":
    unittest.main()
