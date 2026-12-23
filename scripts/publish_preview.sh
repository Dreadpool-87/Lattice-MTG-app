#!/usr/bin/env bash
# Only run in the dedicated, explicitly promoted Preview publication workflow.
set -euo pipefail

repo="Dreadpool-87/Lattice-MTG-app"
channel="android-preview-channel"
[[ "${GITHUB_REPOSITORY:-}" == "$repo" && "${GITHUB_REF:-}" == "refs/heads/preview/publish" ]]
: "${GITHUB_SHA:?Missing source commit}"
: "${GH_TOKEN:?Missing GitHub token}"

apk="$1"
index="$2"
[[ "$(basename "$apk")" == "lattice-android-preview.apk" ]]
[[ "$(basename "$index")" == "preview-update.json" ]]
read -r tag code checksum < <(PYTHONPATH=scripts python3 - "$index" "$apk" <<'PY'
import hashlib, json, sys
from preview_release import validate_index
with open(sys.argv[1]) as source:
    index = validate_index(json.load(source))
with open(sys.argv[2], "rb") as source:
    if hashlib.file_digest(source, "sha256").hexdigest() != index["sha256"]:
        raise ValueError("APK changed after verification")
print(index["tag"], index["versionCode"], index["sha256"])
PY
)
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
mkdir -p "$temp/old" "$temp/version"

assert_prerelease() {
    gh release view "$1" --repo "$repo" --json isDraft,isPrerelease,tagName \
        --jq 'if (.isPrerelease and (.isDraft | not)) then .tagName else "INVALID" end' | grep -Fx "$1"
}

# Never replace a newer index or silently republish a different APK under a version tag.
channel_exists=false
if gh release view "$channel" --repo "$repo" >/dev/null 2>&1; then
    channel_exists=true
    assert_prerelease "$channel"
    gh release download "$channel" --repo "$repo" --pattern preview-update.json --dir "$temp/old"
    PYTHONPATH=scripts python3 - "$temp/old/preview-update.json" "$index" <<'PY'
import json, sys
from preview_release import validate_index
with open(sys.argv[1]) as source:
    old = validate_index(json.load(source))
with open(sys.argv[2]) as source:
    new = validate_index(json.load(source))
if new["versionCode"] < old["versionCode"] or (
        new["versionCode"] == old["versionCode"] and new != old):
    raise ValueError("Refusing to replace current Preview index with an older or different build")
PY
fi

if gh release view "$tag" --repo "$repo" >/dev/null 2>&1; then
    assert_prerelease "$tag"
    gh release download "$tag" --repo "$repo" --pattern lattice-android-preview.apk --dir "$temp/version"
    actual="$(sha256sum "$temp/version/lattice-android-preview.apk" | cut -d ' ' -f 1)"
    [[ "$actual" == "$checksum" ]] || { echo "Existing version has different APK bytes; bump Preview versionCode." >&2; exit 1; }
else
    gh release create "$tag" "$apk" "$index" --repo "$repo" --target "$GITHUB_SHA" \
        --prerelease --latest=false --title "Lattice MTG Preview $code" --notes "Verified Preview build; not the stable Android app."
fi

# Publish the pointer only after the immutable APK is available; interrupted replacement
# can only cause a temporary missing index, never an unchecked or mismatched installation.
if "$channel_exists"; then
    if ! cmp -s "$index" "$temp/old/preview-update.json"; then
        gh release upload "$channel" "$index" --repo "$repo" --clobber
    fi
else
    gh release create "$channel" "$index" --repo "$repo" --target "$GITHUB_SHA" \
        --prerelease --latest=false --title "Lattice MTG Preview update channel" --notes "Machine-readable Preview update index; stable releases are separate."
fi
echo "Published Preview versionCode $code"
