import tempfile
from pathlib import Path
import unittest

from build_update_manifest import apk_info, manifest


class UpdateManifestTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.phone = Path(self.directory.name) / "oabos-arm64-v8a-release.apk"
        self.tv = self.phone.with_name("oabos-tv-release.apk")
        self.phone.write_bytes(b"phone fixture")
        self.tv.write_bytes(b"tv fixture")
        self.info = {"package": "de.oabos.app", "versionCode": 19, "versionName": "0.3.1", "minSdk": 26, "abis": ["arm64-v8a"]}
        self.tv_info = dict(self.info, abis=["arm64-v8a", "armeabi-v7a"])

    def test_artifact_sizes_and_hashes_are_generated(self):
        result = manifest([(self.phone, self.info), (self.tv, self.tv_info)], "v0.3.1")
        self.assertEqual(result["versionCode"], 19)
        self.assertEqual(result["apks"][0]["size"], len(b"phone fixture"))
        self.assertEqual(len(result["apks"][0]["sha256"]), 64)
        self.assertNotEqual(result["apks"][0]["sha256"], result["apks"][1]["sha256"])

    def test_mismatched_tags_or_apks_cannot_be_published(self):
        with self.assertRaises(ValueError):
            manifest([(self.phone, self.info), (self.tv, self.tv_info)], "v0.4.0")
        for field, value in (("package", "other.app"), ("versionCode", 20), ("versionName", "0.4.0"), ("minSdk", 30)):
            with self.subTest(field=field), self.assertRaises(ValueError):
                manifest([(self.phone, self.info), (self.tv, dict(self.tv_info, **{field: value}))])

    def test_missing_tv_abis_are_rejected(self):
        with self.assertRaises(ValueError):
            manifest([(self.phone, self.info), (self.tv, self.info)])

    def test_actual_aapt_format_is_parsed_and_debuggable_apks_rejected(self):
        badging = "package: name='de.oabos.app' versionCode='19' versionName='0.3.1'\nsdkVersion:'26'\nnative-code: 'arm64-v8a'\n"
        self.assertEqual(apk_info(badging), self.info)
        with self.assertRaises(ValueError):
            apk_info(badging + "application-debuggable\n")


if __name__ == "__main__":
    unittest.main()
