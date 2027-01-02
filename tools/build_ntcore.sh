#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
manifest="$repo_root/native/ntcore/SOURCE-MANIFEST.sha256"
expected_inputs="$(mktemp)"
actual_inputs="$(mktemp)"
trap 'rm -f "$expected_inputs" "$actual_inputs"' EXIT

awk '{sub(/^[^ ]+  /, ""); print}' "$manifest" | sort > "$expected_inputs"
{
  echo native/ntcore/CMakeLists.txt
  cd "$repo_root"
  find native/ntcore/src native/driver native/shell -type f -print
} | sort > "$actual_inputs"
diff -u "$expected_inputs" "$actual_inputs"
(cd "$repo_root" && sha256sum -c native/ntcore/SOURCE-MANIFEST.sha256 >/dev/null)

sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
[[ -n "$sdk" && -d "$sdk" ]] || { echo "Set ANDROID_SDK_ROOT" >&2; exit 2; }
ndk="${ANDROID_NDK_HOME:-$sdk/ndk/29.0.14206865}"
[[ -d "$ndk" ]] || { echo "Android NDK 29.0.14206865 is required" >&2; exit 2; }
grep -q '^Pkg.Revision = 29\.0\.14206865$' "$ndk/source.properties" || {
  echo "ANDROID_NDK_HOME is not NDK 29.0.14206865" >&2
  exit 2
}

cmake_bin="$sdk/cmake/3.22.1/bin/cmake"
ninja_bin="$sdk/cmake/3.22.1/bin/ninja"
[[ -x "$cmake_bin" && -x "$ninja_bin" ]] || {
  echo "Android SDK CMake 3.22.1 and Ninja are required" >&2
  exit 2
}
"$cmake_bin" --version | head -1 | grep -Eq 'version 3\.22\.1($|-)'

build_dir="$repo_root/build/ntcore-android"
build_jobs="${DESKBOXNT_BUILD_JOBS:-$(nproc)}"
if [[ "${CI:-false}" == "true" ]]; then
  best_root=""
  best_free=0
  for candidate in /dev/shm /mnt "${RUNNER_TEMP:-}" "$repo_root/build"; do
    [[ -n "$candidate" && -d "$candidate" && -w "$candidate" ]] || continue
    available="$(df -PB1 "$candidate" | awk 'NR == 2 { print $4 }')"
    if [[ "$available" =~ ^[0-9]+$ ]] && (( available > best_free )); then
      best_root="$candidate"
      best_free="$available"
    fi
  done
  if [[ -n "$best_root" ]]; then
    build_dir="$best_root/deskboxnt-ntcore-${GITHUB_RUN_ID:-$$}"
  fi
  build_jobs="${DESKBOXNT_BUILD_JOBS:-2}"
  echo "NT core build storage: $build_dir ($best_free bytes free)"
fi
symbol_dir="$repo_root/build/symbols"
package_dir="$repo_root/app/src/main/jniLibs/arm64-v8a"
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64"
objcopy="$toolchain/bin/llvm-objcopy"
readelf="$toolchain/bin/llvm-readelf"

mkdir -p "$repo_root/build" "$build_dir" "$package_dir"
if [[ "${DESKBOXNT_KEEP_SYMBOLS:-0}" == "1" ]]; then
  mkdir -p "$symbol_dir"
fi
"$cmake_bin" -S "$repo_root/native/ntcore" -B "$build_dir" -G Ninja \
  -DCMAKE_MAKE_PROGRAM="$ninja_bin" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-31 \
  -DCMAKE_BUILD_TYPE=Release >/dev/null
"$cmake_bin" --build "$build_dir" --target ntcore pntgpu pntvk pntvideo pntsound --parallel "$build_jobs"
echo "NT core and host driver link complete"

# Hosted runners can exhaust their small writable disk while strip creates its output.
# The linked executable is complete, so discard only generated objects before packaging.
if [[ "${CI:-false}" == "true" ]]; then
  echo "Removing native object files before packaging"
  find "$build_dir/CMakeFiles" -type f \
    \( -name '*.o' -o -name '*.o.d' \) -delete
  echo "Native object cleanup complete"
fi

if [[ "${DESKBOXNT_KEEP_SYMBOLS:-0}" == "1" ]]; then
  cp "$build_dir/ntcore" "$symbol_dir/ntcore-unstripped"
fi
echo "Packaging stripped NT core"
"$objcopy" --strip-debug "$build_dir/ntcore" "$package_dir/libntcore.so"
echo "NT core packaging complete"
chmod 0755 "$package_dir/libntcore.so"

elf_header="$("$readelf" -h "$package_dir/libntcore.so")"
grep -q 'Type:.*EXEC' <<<"$elf_header"
grep -q 'Machine:.*AArch64' <<<"$elf_header"
while read -r alignment; do
  value=$((alignment))
  if (( value < 16384 || (value & (value - 1)) != 0 )); then
    echo "libntcore.so has invalid LOAD alignment $alignment" >&2
    exit 1
  fi
done < <("$readelf" -l "$package_dir/libntcore.so" | awk '/LOAD/{print $NF}' | sort -u)

expected_hash_file="$repo_root/native/ntcore/EXPECTED-ARM64.sha256"
if [[ -f "$expected_hash_file" ]]; then
  expected_hash="$(tr -d '[:space:]' < "$expected_hash_file")"
  printf '%s  %s\n' "$expected_hash" "$package_dir/libntcore.so" | sha256sum -c -
fi
sha256sum "$package_dir/libntcore.so" | tee "$repo_root/build/ntcore.sha256"
stat -c 'libntcore.so: %s bytes' "$package_dir/libntcore.so"

# The host halves of the drivers. The NT core starts them from its own directory by these names (spawn.cpp, host.cpp).
host_programs=(pntgpu pntvk pntvideo pntsound)
for program in "${host_programs[@]}"; do
  if [[ "${DESKBOXNT_KEEP_SYMBOLS:-0}" == "1" ]]; then
    cp "$build_dir/$program" "$symbol_dir/$program-unstripped"
  fi
  "$objcopy" --strip-debug "$build_dir/$program" "$package_dir/lib$program.so"
  chmod 0755 "$package_dir/lib$program.so"
  header="$("$readelf" -h "$package_dir/lib$program.so")"
  grep -q 'Type:.*DYN' <<<"$header"
  grep -q 'Machine:.*AArch64' <<<"$header"
  while read -r alignment; do
    value=$((alignment))
    if (( value < 16384 || (value & (value - 1)) != 0 )); then
      echo "lib$program.so has invalid LOAD alignment $alignment" >&2
      exit 1
    fi
  done < <("$readelf" -l "$package_dir/lib$program.so" | awk '/LOAD/{print $NF}' | sort -u)
done
host_expected="$repo_root/native/ntcore/EXPECTED-HOST-ARM64.sha256"
if [[ -f "$host_expected" ]]; then
  (cd "$package_dir" && sha256sum -c --quiet "$host_expected")
fi
(cd "$package_dir" && for program in "${host_programs[@]}"; do sha256sum "lib$program.so"; done) | tee "$repo_root/build/host-drivers.sha256"
(cd "$package_dir" && for program in "${host_programs[@]}"; do stat -c '%n: %s bytes' "lib$program.so"; done)
