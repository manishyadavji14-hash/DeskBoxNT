#!/usr/bin/env bash
# Builds the Windows programs the desktop session needs, from the vendored PocketNT sources, with the pinned Zig and llvm-mingw:
#   pntshell.exe   the desktop, Start menu and taskbar (native/shell), for ARM64
#   pntd3d.dll     Direct3D on the phone's GPU (native/driver/umd)
#   pntaudio.dll   sound, where Windows' own would need a sound card's driver (native/driver/audio)
#   pntvideo.dll   video decoding with Android's MediaCodec (native/driver/video)
#   pntvk.dll      Vulkan for programs that draw with it themselves (native/driver/vulkan)
#   pntgl.dll      OpenGL after 1.1 (native/driver/glicd)
#   pntsxs.dll     the side-by-side assemblies installers share (native/driver/sxs)
#   pntui.dll      the scroll tracker that the NT core's registry points programs at (native/guest/ui)
# Each driver is built three times, as PocketNT's scripts/build_driver.sh does: for ARM64 programs (no suffix), for x64 programs
# that Windows' own translator runs (suffix 64, put in System32) and for 32-bit x86 programs (suffix 32, put in SysWOW64 under
# the plain name). For x64 programs the Direct3D, audio and OpenGL drivers are ARM64EC code, so that the translator does not run
# them; the others stay x64 (pntui64's thunks must). All of it is GPLv3 code of this repository: no Microsoft binary is produced
# or bundled. Sources are named relative to native/, so that no build machine's path can end up in a binary.
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
output_dir="$repo_root/app/src/main/assets/session"
work_dir="$repo_root/build/session-guests"
rm -rf "$work_dir"
mkdir -p "$output_dir" "$work_dir" "$repo_root/build"
# Stale outputs of an older layout must not be packaged.
find "$output_dir" -maxdepth 1 -type f \( -name '*.dll' -o -name '*.exe' -o -name '*.json' -o -name '*.lib' -o -name '*.pdb' \) -delete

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

# The pinned llvm-mingw: from LLVM_MINGW (its bin directory), from PATH, or fetched into build/llvm-mingw.
if [[ -n "${LLVM_MINGW:-}" ]]; then
  ec_bin="$LLVM_MINGW"
elif command -v arm64ec-w64-mingw32-clang++ >/dev/null 2>&1; then
  ec_bin="$(dirname "$(command -v arm64ec-w64-mingw32-clang++)")"
else
  ec_bin="$("$repo_root/tools/fetch_llvm_mingw.sh")"
fi
ec_cxx="$ec_bin/arm64ec-w64-mingw32-clang++"
ec_windres="$ec_bin/arm64ec-w64-mingw32-windres"
[[ -x "$ec_cxx" && -x "$ec_windres" ]] || { echo "llvm-mingw's arm64ec-w64-mingw32 tools are missing in $ec_bin" >&2; exit 2; }
"$ec_cxx" --version | head -1 | grep -q '^clang version 23\.1\.8 ' || {
  echo "llvm-mingw 20261215 (clang 23.1.8) is required: tools/fetch_llvm_mingw.sh" >&2
  exit 2
}

cd "$repo_root/native"
warnings=(-Wall -Wno-unused-parameter -Wno-missing-field-initializers)

"${zig_cmd[@]}" c++ -target aarch64-windows-gnu -O2 -s -fno-exceptions -fno-rtti "${warnings[@]}" \
  -std=c++20 -municode -Wl,--subsystem,windows -DUNICODE -D_UNICODE -Wno-cast-function-type -Wno-pragma-pack \
  -o "$work_dir/pntshell.exe" shell/*.cpp \
  -luser32 -lgdi32 -lshell32 -lole32 -luuid -ladvapi32 -lwindowscodecs -lversion -lcomctl32 -lshlwapi -lsecur32 -lnetapi32

# One processor's set of drivers, into a directory of its own: the linker writes import libraries named after the first source.
build_drivers() {
  local cpu="$1" into="$2"
  mkdir -p "$into"
  local zig=("${zig_cmd[@]}" c++ -target "$cpu-windows-gnu" -O2 -s -shared "${warnings[@]}")
  "${zig[@]}" -fno-exceptions -fno-rtti -Wno-cast-function-type -Wno-pragma-pack \
    -o "$into/pntd3d.dll" driver/umd/*.cpp driver/umd/pntd3d.rc driver/umd/pntd3d.def -luser32 -lntdll
  "${zig[@]}" -std=c++20 -fno-exceptions -fno-rtti -fms-extensions \
    -o "$into/pntaudio.dll" driver/audio/*.cpp driver/audio/pntaudio.def -lole32 -luser32
  "${zig[@]}" -std=c++20 -fno-exceptions -fno-rtti -fms-extensions -Wno-cast-function-type \
    -o "$into/pntvideo.dll" driver/video/client.cpp driver/video/transform.cpp driver/video/pntvideo.def -lmfplat -lole32 -lntdll
  "${zig[@]}" -std=c++20 -fno-exceptions -fno-rtti -Wno-cast-function-type \
    -o "$into/pntvk.dll" driver/vulkan/guest.cpp driver/vulkan/pntvk.def -lgdi32 -luser32 -lkernel32
  "${zig[@]}" -std=c++20 -fms-extensions -Wno-cast-function-type \
    -o "$into/pntgl.dll" driver/glicd/*.cpp driver/glicd/pntgl.def -ld3d11 -ldxgi -ld3dcompiler_47 -lgdi32 -luser32
  "${zig[@]}" -std=c++20 -fno-exceptions -fno-rtti \
    -o "$into/pntsxs.dll" driver/sxs/cache.cpp driver/sxs/pntsxs.rc driver/sxs/pntsxs.def -lole32 -lshlwapi -luser32
  "${zig[@]}" -std=c++20 -fno-exceptions -fno-rtti -fms-extensions \
    -o "$into/pntui.dll" guest/ui/tracker.cpp guest/ui/pntui.def
}

# The x64 programs' Direct3D, audio and OpenGL drivers as ARM64EC code (PocketNT's build_ec). -mguard=cf sends calls back into
# x64 code through Windows' checker; -static keeps C++'s runtime inside each DLL; no time stamp, so builds are reproducible.
# The output names are the final ones: the linker takes the DLL's own name from them.
build_arm64ec() {
  local into="$1"
  mkdir -p "$into"
  local ec=("$ec_cxx" -O2 -s -static -mguard=cf -shared -Wl,--no-insert-timestamp "${warnings[@]}")
  "$ec_windres" -O coff driver/umd/pntd3d.rc "$into/pntd3d.res.o"
  "${ec[@]}" -fno-exceptions -fno-rtti -Wno-cast-function-type -Wno-pragma-pack \
    -o "$into/pntd3d64.dll" driver/umd/*.cpp "$into/pntd3d.res.o" driver/umd/pntd3d.def -luser32 -lntdll
  "${ec[@]}" -std=c++20 -fno-exceptions -fno-rtti -fms-extensions \
    -o "$into/pntaudio64.dll" driver/audio/*.cpp driver/audio/pntaudio.def -lole32 -luser32 -lksguid -luuid
  "${ec[@]}" -std=c++20 -fms-extensions -Wno-cast-function-type \
    -o "$into/pntgl64.dll" driver/glicd/*.cpp driver/glicd/pntgl.def -ld3d11 -ldxgi -ld3dcompiler_47 -lgdi32 -luser32
}

build_drivers aarch64 "$work_dir/arm64" > "$work_dir/arm64.log" 2>&1 & arm64=$!
build_drivers x86_64 "$work_dir/x64" > "$work_dir/x64.log" 2>&1 & x64=$!
build_drivers x86 "$work_dir/x86" > "$work_dir/x86.log" 2>&1 & x86=$!
build_arm64ec "$work_dir/arm64ec" > "$work_dir/arm64ec.log" 2>&1 & arm64ec=$!
failed=0
for job in "$arm64:arm64" "$x64:x64" "$x86:x86" "$arm64ec:arm64ec"; do
  if ! wait "${job%%:*}"; then
    echo "The ${job#*:} drivers did not build:" >&2
    cat "$work_dir/${job#*:}.log" >&2
    failed=1
  fi
done
(( failed == 0 )) || exit 1

drivers=(pntd3d pntaudio pntvideo pntvk pntgl pntsxs pntui)
arm64ec_drivers=(pntd3d pntaudio pntgl)
cp "$work_dir/pntshell.exe" "$output_dir/pntshell.exe"
for name in "${drivers[@]}"; do
  cp "$work_dir/arm64/$name.dll" "$output_dir/$name.dll"
  cp "$work_dir/x64/$name.dll" "$output_dir/${name}64.dll"
  cp "$work_dir/x86/$name.dll" "$output_dir/${name}32.dll"
done
for name in "${arm64ec_drivers[@]}"; do
  cp "$work_dir/arm64ec/${name}64.dll" "$output_dir/${name}64.dll"
done
cp driver/vulkan/pntvk.json "$output_dir/pntvk.json"

ndk="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK 29.0.14206865}"
readobj="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readobj"
[[ -x "$readobj" ]] || { echo "llvm-readobj was not found in the pinned NDK" >&2; exit 2; }
check_pe() {
  local file="$1" format="$2" magic="$3" headers
  headers="$("$readobj" --file-headers "$output_dir/$file")"
  grep -q "^Format: $format\$" <<<"$headers" || { echo "$file is not $format" >&2; exit 1; }
  grep -q "Magic: $magic" <<<"$headers" || { echo "$file has the wrong optional header" >&2; exit 1; }
}
check_pe pntshell.exe COFF-ARM64 0x20B
grep -q 'Subsystem: IMAGE_SUBSYSTEM_WINDOWS_GUI' <<<"$("$readobj" --file-headers "$output_dir/pntshell.exe")"
for name in "${drivers[@]}"; do
  check_pe "$name.dll" COFF-ARM64 0x20B
  if [[ " ${arm64ec_drivers[*]} " == *" $name "* ]]; then
    check_pe "${name}64.dll" COFF-ARM64EC 0x20B
  else
    check_pe "${name}64.dll" COFF-x86-64 0x20B
  fi
  check_pe "${name}32.dll" COFF-i386 0x10B
done

mapfile -t packaged < <(cd "$output_dir" && find . -maxdepth 1 -type f \( -name '*.dll' -o -name '*.exe' -o -name '*.json' \) -printf '%f\n' | LC_ALL=C sort)
expected="$repo_root/native/guest/EXPECTED-SESSION.sha256"
if [[ -f "$expected" ]]; then
  diff <(awk '{print $2}' "$expected" | LC_ALL=C sort) <(printf '%s\n' "${packaged[@]}") || {
    echo "The session guests differ from the pinned list in $expected" >&2
    exit 1
  }
  (cd "$output_dir" && sha256sum -c --quiet "$expected")
fi
(cd "$output_dir" && sha256sum "${packaged[@]}") | tee "$repo_root/build/session-guests.sha256"
(cd "$output_dir" && du -cb "${packaged[@]}" | tail -1 | awk '{print "session guests: " $1 " bytes"}')
