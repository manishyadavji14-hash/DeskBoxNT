#!/usr/bin/env bash
# Fetches the pinned llvm-mingw release into the directory given (default: build/llvm-mingw) and prints its bin directory.
# Its arm64ec-w64-mingw32 compiler builds the x64 programs' Direct3D, audio and OpenGL drivers as ARM64EC code, so that Windows'
# translator does not run them. It is the release PocketNT's CI uses.
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
target="${1:-$repo_root/build/llvm-mingw}"
release=20261215
url="https://github.com/mstorsjo/llvm-mingw/releases/download/$release/llvm-mingw-$release-ucrt-ubuntu-22.04-x86_64.tar.xz"
sha256=7f4e94c4c3a22644d55d161c15c3c0cb4aae2373a83af87e460bb8c0af7058be

if [[ -x "$target/bin/arm64ec-w64-mingw32-clang++" && -f "$target/.deskboxnt-release" ]] &&
   [[ "$(cat "$target/.deskboxnt-release")" == "$release $sha256" ]]; then
  echo "$target/bin"
  exit 0
fi
archive="$(mktemp "${TMPDIR:-/tmp}/llvm-mingw.XXXXXX.tar.xz")"
trap 'rm -f "$archive"' EXIT
curl -fLsS --retry 3 -o "$archive" "$url"
echo "$sha256  $archive" | sha256sum -c - >&2
rm -rf "$target"
mkdir -p "$target"
tar -xJf "$archive" -C "$target" --strip-components=1
echo "$release $sha256" > "$target/.deskboxnt-release"
echo "$target/bin"
