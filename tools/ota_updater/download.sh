#!/bin/bash
# Download a full OTA package. aria2c gets ~26 MB/s off this CDN, plain curl ~1.
# Packages are ~1.4 GB: they go to an external directory, never into the repo.
set -euo pipefail
DEVICE=${DEVICE:-alita}
INCR=${1:?usage: download.sh <incremental> [buildtype] }
TYPE=${2:-userdebug}
DEST=${DEST:-$HOME/Downloads/ota}
URL="https://ota-mitv.cdn.pandora.xiaomi.com/translator/full/package-${DEVICE}-${INCR}-${TYPE}.zip"
mkdir -p "$DEST"
if command -v aria2c >/dev/null; then
    aria2c -x16 -s16 -d "$DEST" "$URL"
else
    echo "aria2c not found, falling back to curl (much slower)" >&2
    curl -L --fail -o "$DEST/package-${DEVICE}-${INCR}-${TYPE}.zip" "$URL"
fi
