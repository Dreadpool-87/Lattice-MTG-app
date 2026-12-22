"""Simulate publication without contacting GitHub or touching real releases."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from preview_release import manifest

FAKE_GH = r'''#!/usr/bin/env python3
import json, os, pathlib, sys
args = sys.argv[1:]
assert args[0] == "release"
action, tag = args[1:3]
assert args[args.index("--repo") + 1] == "Dreadpool-87/Lattice-MTG-app"
assert tag == "android-preview-channel" or tag.startswith("android-preview-v")
state_path = pathlib.Path(os.environ["FAKE_RELEASES"])
state = json.loads(state_path.read_text())
if action == "view":
    if tag not in state:
        sys.exit(1)
    if "--jq" in args:
        print(tag if state[tag]["prerelease"] else "INVALID")
elif action == "download":
    name = args[args.index("--pattern") + 1]
    pathlib.Path(args[args.index("--dir") + 1], name).write_bytes(bytes.fromhex(state[tag]["assets"][name]))
elif action in ("create", "upload"):
    if action == "create":
        assert tag not in state
        assert "--prerelease" in args and "--latest=false" in args
        state[tag] = {"prerelease": True, "assets": {}}
    else:
        assert tag == "android-preview-channel" and "--clobber" in args
    for value in args[3:]:
        if value.startswith("--"):
            break
        file = pathlib.Path(value)
        state[tag]["assets"][file.name] = file.read_bytes().hex()
    state_path.write_text(json.dumps(state))
else:
    raise AssertionError(action)
'''


class PreviewPublisherTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.state = self.root / "state.json"
        self.state.write_text("{}")
        gh = self.root / "gh"
        gh.write_text(FAKE_GH)
        gh.chmod(0o700)
        self.env = os.environ | {
            "PATH": str(self.root) + os.pathsep + os.environ["PATH"],
            "FAKE_RELEASES": str(self.state),
            "GITHUB_REPOSITORY": "Dreadpool-87/Lattice-MTG-app",
            "GITHUB_REF": "refs/heads/preview/publish",
            "GITHUB_SHA": "a" * 40,
            "GH_TOKEN": "mock-only",
        }
        self.apk = self.root / "lattice-android-preview.apk"
        self.index = self.root / "preview-update.json"

    def run_publish(self, code, payload=b"test apk", branch="refs/heads/preview/publish"):
        self.apk.write_bytes(payload)
        self.index.write_text(json.dumps(manifest(code, hashlib.sha256(payload).hexdigest())) + "\n")
        return subprocess.run(
            ["bash", "scripts/publish_preview.sh", str(self.apk), str(self.index)],
            env=self.env | {"GITHUB_REF": branch}, capture_output=True, text=True,
        )

    def test_publishes_separate_prereleases_monotonically_and_is_idempotent(self):
        first = self.run_publish(10)
        self.assertEqual(first.returncode, 0, first.stderr)
        state = json.loads(self.state.read_text())
        self.assertEqual(set(state), {"android-preview-channel", "android-preview-v10"})
        self.assertTrue(all(release["prerelease"] for release in state.values()))
        self.assertEqual(self.run_publish(10).returncode, 0)
        self.assertNotEqual(self.run_publish(10, b"changed apk").returncode, 0)
        self.assertEqual(self.run_publish(11).returncode, 0)
        self.assertNotEqual(self.run_publish(10).returncode, 0)
        state = json.loads(self.state.read_text())
        current = json.loads(bytes.fromhex(state["android-preview-channel"]["assets"]["preview-update.json"]))
        self.assertEqual(current["versionCode"], 11)

    def test_refuses_any_other_branch(self):
        result = self.run_publish(10, branch="refs/heads/main")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(json.loads(self.state.read_text()), {})

    def test_refuses_non_prerelease_channel(self):
        self.state.write_text(json.dumps({"android-preview-channel": {"prerelease": False, "assets": {}}}))
        result = self.run_publish(10)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(set(json.loads(self.state.read_text())), {"android-preview-channel"})


if __name__ == "__main__":
    unittest.main()
