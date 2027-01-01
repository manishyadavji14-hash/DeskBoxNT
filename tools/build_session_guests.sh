#!/usr/bin/env bash
# Builds the Windows ARM64 programs the desktop session needs, from the vendored PocketNT sources:
#   pntshell.exe  the desktop, Start menu and taskbar (native/shell)
#   pntui.dll     the scroll tracker that the NT core's registry points programs at (native/guest/ui)
# Both are GPLv3 code of this repository, compiled with the pinned Zig. No Microsoft binary is produced or bundled.
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
output_dir="$repo_root/app/src/main/assets/session"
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
[[ "$version" == "0.17.0" ]] || { echo "Zig 0.17.0 is required; found $version" >&2; exit 2; }

common=(-target aarch64-windows-gnu -O2 -s -fno-exceptions -fno-rtti
        -Wall -Wno-unused-parameter -Wno-missing-field-initializers)

"${zig_cmd[@]}" c++ "${common[@]}" -std=c++20 -municode -Wl,--subsystem,windows \
  -DUNICODE -D_UNICODE -Wno-cast-function-type -Wno-pragma-pack \
  -o "$output_dir/pntshell.exe" "$repo_root"/native/shell/*.cpp \
  -luser32 -lgdi32 -lshell32 -lole32 -luuid -ladvapi32 -lwindowscodecs -lversion -lcomctl32 -lshlwapi -lsecur32 -lnetapi32

"${zig_cmd[@]}" c++ "${common[@]}" -std=c++20 -fms-extensions -shared \
  -o "$output_dir/pntui.dll" "$repo_root/native/guest/ui/tracker.cpp" "$repo_root/native/guest/ui/pntui.def"

rm -f "$output_dir"/*.pdb "$output_dir"/*.lib

ndk="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK 29.0.14206865}"
readobj="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readobj"
[[ -x "$readobj" ]] || { echo "llvm-readobj was not found in the pinned NDK" >&2; exit 2; }
for f in pntshell.exe pntui.dll; do
  headers="$("$readobj" --file-headers "$output_dir/$f")"
  grep -q '^Format: COFF-ARM64$' <<<"$headers"
  grep -q 'Magic: 0x20B' <<<"$headers"
done
grep -q 'Subsystem: IMAGE_SUBSYSTEM_WINDOWS_GUI' <<<"$("$readobj" --file-headers "$output_dir/pntshell.exe")"

expected="$repo_root/native/guest/EXPECTED-SESSION-ARM64.sha256"
if [[ -f "$expected" ]]; then
  (cd "$output_dir" && sha256sum -c "$expected")
fi
(cd "$output_dir" && sha256sum pntshell.exe pntui.dll) | tee "$repo_root/build/session-guests.sha256"
stat -c '%n: %s bytes' "$output_dir/pntshell.exe" "$output_dir/pntui.dll"
