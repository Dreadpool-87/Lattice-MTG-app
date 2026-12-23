"""Prepare the Preview channel index only from a verified, compatible APK."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

PREVIEW_PACKAGE = "com.aistudio.latticemtg.k7m2px.test.preview"
PREVIEW_SIGNER = "689dba5d8faaee5430300bd9af7a752d8a5690d9b589a31d518e766a00463361"
MAX_APK_BYTES = 128 * 1024 * 1024


def apk_metadata(badging: str, signing: str) -> tuple[int, str]:
    match = re.search(
        r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'",
        badging, re.MULTILINE,
    )
    if not match or match[1] != PREVIEW_PACKAGE or not match[3].endswith("-preview"):
        raise ValueError("APK is not Lattice MTG Preview")
    code = int(match[2])
    if not 13 <= code <= 2_100_000_000:
        raise ValueError("Invalid Preview version code")
    signers = re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]+)\s*$",
                         signing, re.MULTILINE)
    if [signer.lower() for signer in signers] != [PREVIEW_SIGNER]:
        raise ValueError("APK signer does not match the existing Preview installation")
    return code, match[3]


def manifest(code: int, digest: str) -> dict:
    if type(code) is not int or not 13 <= code <= 2_100_000_000:
        raise ValueError("Invalid Preview version code")
    if not re.fullmatch(r"[a-f0-9]{64}", digest):
        raise ValueError("Invalid APK checksum")
    return {
        "channel": "preview",
        "packageName": PREVIEW_PACKAGE,
        "tag": f"android-preview-v{code}",
        "versionCode": code,
        "sha256": digest,
    }


def validate_index(index: dict) -> dict:
    expected = manifest(index["versionCode"], index["sha256"])
    if index != expected:
        raise ValueError("Invalid Preview update index")
    return expected


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt2", required=True)
    parser.add_argument("--apksigner", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if not 0 < args.apk.stat().st_size <= MAX_APK_BYTES:
        raise ValueError("APK size exceeds updater limit")
    badging = subprocess.check_output([args.aapt2, "dump", "badging", str(args.apk)], text=True)
    signing = subprocess.check_output(
        [args.apksigner, "verify", "--print-certs", str(args.apk)], text=True,
    )
    code, name = apk_metadata(badging, signing)
    with args.apk.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    args.output.write_text(json.dumps(manifest(code, digest), indent=2) + "\n", encoding="utf-8")
    print(f"Verified Preview {name} (versionCode {code}); generated {args.output.name}")


if __name__ == "__main__":
    main()
