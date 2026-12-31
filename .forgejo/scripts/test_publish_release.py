import hashlib
import json
from pathlib import Path
import tempfile
import unittest

from publish_release import APK_NAMES, MANIFEST, publish


class FakeForgejo:
    def __init__(self, releases=(), previous_code=0, fail_upload=False):
        self.existing, self.previous_code, self.fail_upload = list(releases), previous_code, fail_upload
        self.calls = []

    def releases(self):
        return self.existing

    def manifest(self, tag):
        return {"versionCode": self.previous_code}

    def api(self, method, path, body=None):
        self.calls.append((method, path, body))
        return {"id": 7}

    def upload(self, release_id, path):
        if self.fail_upload:
            raise OSError("Upload failed")
        self.calls.append(("UPLOAD", release_id, path.name))


def release(tag, draft=False, number=1):
    return {"id": number, "tag_name": tag, "draft": draft, "prerelease": False, "assets": [{"name": MANIFEST}]}


class PublishReleaseTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.assets = Path(directory.name)
        metadata = {"versionName": "0.3.1", "versionCode": 19, "apks": []}
        for name in APK_NAMES:
            (self.assets / name).write_bytes(name.encode())
            metadata["apks"].append({"name": name, "size": len(name), "sha256": hashlib.sha256(name.encode()).hexdigest()})
        (self.assets / MANIFEST).write_text(json.dumps(metadata))

    def test_publishes_only_after_all_uploads(self):
        forgejo = FakeForgejo([release("v0.3.0")], previous_code=18)
        publish(forgejo, self.assets, "a" * 40, "v0.3.1")
        self.assertEqual([call[0] for call in forgejo.calls], ["POST", "UPLOAD", "UPLOAD", "UPLOAD", "PATCH"])
        self.assertTrue(forgejo.calls[0][2]["draft"])
        self.assertEqual(forgejo.calls[0][2]["target_commitish"], "a" * 40)
        self.assertEqual(forgejo.calls[-1], ("PATCH", "/releases/7", {"draft": False}))

    def test_failed_upload_stays_a_draft(self):
        forgejo = FakeForgejo(fail_upload=True)
        with self.assertRaises(OSError):
            publish(forgejo, self.assets, "main")
        self.assertNotIn("PATCH", [call[0] for call in forgejo.calls])

    def test_leftover_draft_is_replaced(self):
        forgejo = FakeForgejo([release("v0.3.1", draft=True, number=4)])
        publish(forgejo, self.assets, "main")
        self.assertEqual(forgejo.calls[0][:2], ("DELETE", "/releases/4"))

    def test_published_version_is_never_changed(self):
        forgejo = FakeForgejo([release("v0.3.1")], previous_code=19)
        publish(forgejo, self.assets, "main")
        self.assertEqual(forgejo.calls, [])

    def test_rejects_old_version_code_wrong_tag_and_corrupt_apk(self):
        forgejo = FakeForgejo([release("v0.3.0")], previous_code=19)
        with self.assertRaises(ValueError):
            publish(forgejo, self.assets, "main")
        with self.assertRaises(ValueError):
            publish(FakeForgejo(), self.assets, "main", "v0.4.0")
        (self.assets / APK_NAMES[0]).write_bytes(b"corrupt")
        with self.assertRaises(ValueError):
            publish(FakeForgejo(), self.assets, "main")
        self.assertEqual(forgejo.calls, [])


if __name__ == "__main__":
    unittest.main()
