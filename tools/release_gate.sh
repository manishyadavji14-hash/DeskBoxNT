#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$repo_root"

./tools/build_ntcore.sh
./tools/build_phase3_guest.sh
./tools/build_session_guests.sh

./gradlew --no-daemon --console=plain \
  testDebugUnitTest \
  assembleDebugAndroidTest \
  lintDebug \
  verifyReleaseApkSize

apk="$(find app/build/outputs/apk/release -maxdepth 1 -name '*.apk' -print -quit)"
if [[ -z "$apk" ]]; then
  echo "No release APK found" >&2
  exit 1
fi

printf 'Release APK: %s\n' "$apk"
stat -c 'Size: %s bytes' "$apk"
sha256sum "$apk"
