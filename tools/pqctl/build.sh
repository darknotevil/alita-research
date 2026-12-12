#!/usr/bin/env bash
# Build the pqctl helpers (32-bit-agnostic dex; runs on the TV's ART).
# Requires: javac + Android d8 + android.jar(API28). Optionally pushes to a rooted TV.
#   ./build.sh              -> compile + dex into prebuilt/
#   ./build.sh push         -> also push dex + wrappers to /data/local/tmp and chmod
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
D8="${D8:-d8}"
AJAR="${AJAR:-$HOME/.local/opt/android-sdk/platforms/android-28/android.jar}"


rm -rf "$HERE/classes"; mkdir -p "$HERE/classes" "$HERE/prebuilt"
javac -source 8 -target 8 -d "$HERE/classes" "$HERE"/src/sr/*.java "$HERE"/src/pq/*.java "$HERE"/src/fapi/*.java
"$D8" --min-api 28 --lib "$AJAR" --output "$HERE/prebuilt" "$HERE/classes/fapi/Main.class"
mv "$HERE/prebuilt/classes.dex" "$HERE/prebuilt/fapi.dex"
"$D8" --min-api 28 --lib "$AJAR" --output "$HERE/prebuilt" "$HERE/classes/sr/Main.class"
mv "$HERE/prebuilt/classes.dex" "$HERE/prebuilt/sr.dex"
"$D8" --min-api 28 --lib "$AJAR" --output "$HERE/prebuilt" "$HERE/classes/sr/Cap.class"
mv "$HERE/prebuilt/classes.dex" "$HERE/prebuilt/cap.dex"
"$D8" --min-api 28 --lib "$AJAR" --output "$HERE/prebuilt" "$HERE/classes/pq/Main.class"
mv "$HERE/prebuilt/classes.dex" "$HERE/prebuilt/pq.dex"
"$D8" --min-api 28 --lib "$AJAR" --output "$HERE/prebuilt" "$HERE/classes/sr/Frz.class"
mv "$HERE/prebuilt/classes.dex" "$HERE/prebuilt/frz.dex"
"$D8" --min-api 28 --lib "$AJAR" --output "$HERE/prebuilt" "$HERE/classes/sr/UsbCap.class"
mv "$HERE/prebuilt/classes.dex" "$HERE/prebuilt/usbcap.dex"
echo "built: prebuilt/sr.dex prebuilt/cap.dex prebuilt/pq.dex prebuilt/frz.dex prebuilt/usbcap.dex"

if [ "${1:-}" = "push" ]; then
  SERIAL=${ANDROID_SERIAL:?Set ANDROID_SERIAL}
  export ANDROID_SERIAL="$SERIAL"
  adb connect "$SERIAL" >/dev/null 2>&1 || true
  adb push "$HERE/prebuilt/sr.dex"  /data/local/tmp/sr.dex  >/dev/null
  adb push "$HERE/prebuilt/cap.dex" /data/local/tmp/cap.dex >/dev/null
  adb push "$HERE/onboard/sr" /data/local/tmp/sr >/dev/null
  adb push "$HERE/onboard/cap" /data/local/tmp/cap >/dev/null
  adb push "$HERE/prebuilt/pq.dex" /data/local/tmp/pq.dex >/dev/null
  adb push "$HERE/onboard/pq" /data/local/tmp/pq >/dev/null
  adb push "$HERE/prebuilt/frz.dex" /data/local/tmp/frz.dex >/dev/null
  adb push "$HERE/prebuilt/usbcap.dex" /data/local/tmp/usbcap.dex >/dev/null
  adb push "$HERE/onboard/frz" /data/local/tmp/frz >/dev/null
  adb push "$HERE/onboard/usbcap" /data/local/tmp/usbcap >/dev/null
  adb push "$HERE/prebuilt/fapi.dex" /data/local/tmp/fapi.dex
  adb push "$HERE/onboard/fapi" /data/local/tmp/fapi
  adb shell chmod 755 /data/local/tmp/fapi
  adb shell chmod 755 /data/local/tmp/sr /data/local/tmp/cap /data/local/tmp/pq /data/local/tmp/frz /data/local/tmp/usbcap
  echo "pushed to $SERIAL:/data/local/tmp/ (needs 'adb root')"
fi
