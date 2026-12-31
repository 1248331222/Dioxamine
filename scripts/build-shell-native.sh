#!/usr/bin/env bash
# Rebuild the two arm64 helper binaries used by the local shell.
# Requires an Android NDK cross compiler (e.g. aarch64-linux-android-clang).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CC="${CC:-aarch64-linux-android-clang}"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"

mkdir -p "$OUT"
"$CC" -shared -fPIC -O2 -I"${PREFIX:-/usr}/include" \
  -o "$OUT/libdioxpty.so" "$ROOT/app/src/main/cpp/dioxpty.c"
"$CC" -O2 -fPIE -pie -I"${PREFIX:-/usr}/include" \
  -o "$OUT/libdioxadb.so" "$ROOT/app/src/main/cpp/dioxadb.c"

echo "built: $OUT/libdioxpty.so $OUT/libdioxadb.so"
