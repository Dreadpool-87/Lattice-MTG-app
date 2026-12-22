import unittest

from preview_release import PREVIEW_PACKAGE, PREVIEW_SIGNER, apk_metadata, manifest, validate_index


class PreviewReleaseTests(unittest.TestCase):
    def setUp(self):
        self.badging = f"package: name='{PREVIEW_PACKAGE}' versionCode='10' versionName='1.6-preview'"
        self.signing = f"Signer #1 certificate SHA-256 digest: {PREVIEW_SIGNER}"

    def test_correct_preview(self):
        self.assertEqual(apk_metadata(self.badging, self.signing), (10, "1.6-preview"))
        index = manifest(10, "a" * 64)
        self.assertEqual(index, validate_index(index))
        self.assertEqual(index["tag"], "android-preview-v10")

    def test_refuses_stable_or_wrong_version(self):
        for badging in (
            self.badging.replace(".preview'", "'"),
            self.badging.replace("1.6-preview", "1.6"),
            self.badging.replace("versionCode='10'", "versionCode='7'"),
        ):
            with self.assertRaises(ValueError):
                apk_metadata(badging, self.signing)

    def test_refuses_unknown_or_additional_signer(self):
        for signing in ("", self.signing.replace(PREVIEW_SIGNER, "0" * 64),
                        self.signing + "\nSigner #2 certificate SHA-256 digest: " + "1" * 64):
            with self.assertRaises(ValueError):
                apk_metadata(self.badging, signing)

    def test_refuses_invalid_or_cross_channel_index(self):
        for changes in ({"tag": "android-v1.6"}, {"channel": "stable"},
                        {"packageName": "some.other.app"}, {"versionCode": 11},
                        {"sha256": "bad"}):
            with self.assertRaises(ValueError):
                validate_index(manifest(10, "a" * 64) | changes)


if __name__ == "__main__":
    unittest.main()
