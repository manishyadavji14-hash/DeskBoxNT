#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
output_dir="$repo_root/app/src/main/assets/phase3"
output="$output_dir/phase3-arm64.exe"
mkdir -p "$output_dir" "$repo_root/build"

if [[ -n "${ZIG:-}" ]]; then
  zig_cmd=("$ZIG")
elif command -v zig >/dev/null 2>&1; then
  zig_cmd=(zig)
elif python3 -c 'import ziglang' >/dev/null 2>&1; then
  zig_cmd=(python3 -m ziglang)
else
  echo "Install Zig 0.17.0 or set ZIG" >&2
  exit 2
fi

version="$("${zig_cmd[@]}" version)"
[[ "$version" == "0.17.0" ]] || {
  echo "Zig 0.17.0 is required; found $version" >&2
  exit 2
}

"${zig_cmd[@]}" cc \
  -target aarch64-windows-gnu \
  -O2 \
  -s \
  -o "$output" \
  "$repo_root/phase3/guest/phase3_smoke.c"

file "$output" | grep -q 'PE32+ executable (console) Aarch64'
expected_hash="$(tr -d '[:space:]' < "$repo_root/phase3/guest/EXPECTED-ARM64.sha256")"
printf '%s  %s\n' "$expected_hash" "$output" | sha256sum -c -
sha256sum "$output" | tee "$repo_root/build/phase3-guest.sha256"
stat -c 'phase3-arm64.exe: %s bytes' "$output"
