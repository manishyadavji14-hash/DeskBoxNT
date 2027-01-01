#!/usr/bin/env bash
set -euo pipefail

: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT}"
: "${DESKBOXNT_KEYSTORE:?Set DESKBOXNT_KEYSTORE}"
: "${DESKBOXNT_KEY_ALIAS:?Set DESKBOXNT_KEY_ALIAS}"
: "${DESKBOXNT_STORE_PASS_FILE:?Set DESKBOXNT_STORE_PASS_FILE}"
: "${DESKBOXNT_KEY_PASS_FILE:?Set DESKBOXNT_KEY_PASS_FILE}"

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
"$repo_root/tools/release_gate.sh"
build_tools="$ANDROID_SDK_ROOT/build-tools/35.0.0"
unsigned="$repo_root/app/build/outputs/apk/release/app-release-unsigned.apk"
aligned="$repo_root/app/build/outputs/apk/release/app-release-aligned.apk"
metadata="$repo_root/app/build/outputs/apk/release/output-metadata.json"
version_name="$(python3 - "$metadata" <<'PY'
import json, re, sys
with open(sys.argv[1], encoding="utf-8") as stream:
    value = json.load(stream)["elements"][0]["versionName"]
if not re.fullmatch(r"[A-Za-z0-9._-]+", value):
    raise SystemExit("unsafe versionName")
print(value)
PY
)"
output="$repo_root/dist/DeskBoxNT-${version_name}-arm64.apk"

[[ -f "$unsigned" && -f "$metadata" ]] || { echo "Build the release APK first" >&2; exit 1; }
mkdir -p "$repo_root/dist"

"$build_tools/zipalign" -f -P 16 4 "$unsigned" "$aligned"
"$build_tools/apksigner" sign \
  --ks "$DESKBOXNT_KEYSTORE" \
  --ks-key-alias "$DESKBOXNT_KEY_ALIAS" \
  --ks-pass "file:$DESKBOXNT_STORE_PASS_FILE" \
  --key-pass "file:$DESKBOXNT_KEY_PASS_FILE" \
  --out "$output" \
  "$aligned"

"$build_tools/apksigner" verify --verbose --print-certs "$output"
"$build_tools/zipalign" -c -P 16 4 "$output"

size="$(stat -c '%s' "$output")"
limit="$((15 * 1024 * 1024))"
if (( size >= limit )); then
  echo "Signed APK is $size bytes; limit is $limit" >&2
  exit 1
fi
rm -f "$output.idsig"
printf 'Signed APK: %s\nSize: %s bytes\n' "$output" "$size"
sha256sum "$output"
