#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
ndk="${1:-${ANDROID_NDK_HOME:-}}"
if [[ -z "$ndk" || ! -d "$ndk" ]]; then
  echo "Usage: $0 /path/to/android-ndk" >&2
  exit 2
fi

host_tag="linux-x86_64"
toolchain="$ndk/toolchains/llvm/prebuilt/$host_tag"
source_dir="$repo_root/third_party/wimlib"
output_dir="$repo_root/native/config/android-arm64"
build_dir="$(mktemp -d)"
trap 'rm -rf "$build_dir"' EXIT

cd "$build_dir"
CC="$toolchain/bin/aarch64-linux-android31-clang" \
AR="$toolchain/bin/llvm-ar" \
RANLIB="$toolchain/bin/llvm-ranlib" \
NM="$toolchain/bin/llvm-nm" \
STRIP="$toolchain/bin/llvm-strip" \
"$source_dir/configure" \
  --build="$("$source_dir/build-aux/config.guess")" \
  --host=aarch64-linux-android \
  --without-fuse \
  --without-ntfs-3g \
  --disable-shared \
  --enable-static \
  --disable-test-support >/dev/null

mkdir -p "$output_dir"
cp config.h "$output_dir/config.h"
echo "Generated $output_dir/config.h"
