"""Protect the known-working v1.6 updater from Preview changes.

An intentional change to the stable updater requires an explicit review of
these fingerprints and a real update test; Preview changes do not.
"""
import hashlib
from pathlib import Path
import unittest

SRC = Path(__file__).resolve().parents[1] / "app" / "src"
UPDATER_FILES = {
    "data/repository/AppUpdates.kt": "9c604ae364ca166b2ec262f84d4ca4ef5de6c781f0a89184407e5716e9046882",
    "ui/screens/AppUpdateSettings.kt": "e34621ccad9b7eb9f5f7daf7129342b34954746d1f72e050c39114bde7dee1f3",
}


class StableUpdaterIsolationTest(unittest.TestCase):
    def test_release_uses_exact_v16_updater(self):
        for name, digest in UPDATER_FILES.items():
            with self.subTest(file=name):
                self.assertEqual(hashlib.sha256(
                    (SRC / "release" / "java/com/example" / name).read_bytes()
                ).hexdigest(), digest)

    def test_preview_implementation_has_its_own_source_set(self):
        for name in UPDATER_FILES:
            with self.subTest(file=name):
                self.assertTrue((SRC / "debug" / "java/com/example" / name).is_file())
                self.assertFalse((SRC / "main" / "java/com/example" / name).exists())


if __name__ == "__main__":
    unittest.main()
