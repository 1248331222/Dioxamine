#!/usr/bin/env bash
# Downloads the Termux aarch64 aapt2 build and its shared libraries into
# tools/aapt2-arm64/ so Gradle can use a native ARM64 aapt2 instead of the
# x86_64 binary that AGP ships for Linux hosts.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="$ROOT/tools/aapt2-arm64"
INDEX_URL="https://packages.termux.dev/apt/termux-main/dists/stable/main/binary-aarch64/Packages"
REPO_URL="https://packages.termux.dev/apt/termux-main"

mkdir -p "$DEST/runtime/lib" "$DEST/.downloads"
cd "$DEST/.downloads"

echo "Fetching Termux package index..."
curl -fsSL --retry 3 "$INDEX_URL" -o Packages

# Package -> relative pool path is resolved from the index so versions stay current.
list_packages() {
    python3 - "$1" <<'PY'
import re, sys
pkg = sys.argv[1]
index = open("Packages", errors="ignore").read()
for block in index.split("\n\n"):
    if re.search(rf"^Package: {re.escape(pkg)}$", block, re.M):
        m = re.search(r"^Filename: (\S+)$", block, re.M)
        if m:
            print(m.group(1))
            break
PY
}

download() {
    local pkg="$1"
    local file
    file="$(list_packages "$pkg")"
    if [ -z "$file" ]; then
        echo "Package not found in Termux index: $pkg" >&2
        exit 1
    fi
    local name
    name="$(basename "$file")"
    local localname
    localname="${name//:/_}"
    echo "  $pkg -> $name"
    curl -fsSL --retry 3 -o "$localname" "$REPO_URL/$file"
    ar x "$localname"
    local data
    data="$(ls data.tar.* 2>/dev/null | head -n 1)"
    tar xf "$data" \
        --exclude='./data/data/com.termux/files/usr/share/doc/*' \
        --exclude='./data/data/com.termux/files/usr/share/man/*' \
        --exclude='./data/data/com.termux/files/usr/share/LICENSES/*'
    rm -f data.tar.* control.tar.* debian-binary "$localname"
}

for pkg in aapt2 abseil-cpp fmt libc++ libexpat libpng libprotobuf libzopfli zlib; do
    download "$pkg"
done

cp -f data/data/com.termux/files/usr/bin/aapt2 "$DEST/aapt2-bin"
cp -a data/data/com.termux/files/usr/lib/. "$DEST/runtime/lib/"
chmod +x "$DEST/aapt2-bin"
cd "$DEST"
rm -rf .downloads

cat > "$DEST/aapt2" <<'WRAPPER'
#!/bin/sh
DIR="$(cd "$(dirname "$0")" && pwd)"
export LD_LIBRARY_PATH="$DIR/runtime/lib"
exec "$DIR/aapt2-bin" "$@"
WRAPPER
chmod +x "$DEST/aapt2"

echo "Done: $DEST/aapt2"
"$DEST/aapt2" version 2>&1 | tail -n 1
