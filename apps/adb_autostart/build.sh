#!/usr/bin/env bash
# Rebuild the adbprobe helper APK from a clean checkout. No device access.
#
# Requirements: JDK (javac), Android SDK build-tools (aapt2, d8, zipalign,
# apksigner) and platforms;android-28 (android.jar), plus zip.
#
# Configure via env if the defaults do not match your setup:
#   BT  — path to build-tools dir   (or ANDROID_SDK_ROOT/build-tools/<v>)
#   AJ  — path to android.jar       (or ANDROID_SDK_ROOT/platforms/android-28/android.jar)
#   KS  — signing keystore (generated on first run; storepass "android")
set -e

SDK=${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}
BT=${BT:-$SDK/build-tools/34.0.0}
AJ=${AJ:-$SDK/platforms/android-28/android.jar}
KS=${KS:-$(cd "$(dirname "$0")" && pwd)/debug.keystore}

for tool in "$BT/aapt2" "$BT/zipalign" "$BT/apksigner" d8 javac keytool zip; do
  command -v "$tool" >/dev/null 2>&1 || [ -x "$tool" ] || { echo "missing: $tool (set BT/AJ/ANDROID_SDK_ROOT)" >&2; exit 1; }
done
[ -f "$AJ" ] || { echo "android.jar not found: $AJ (set AJ)" >&2; exit 1; }

cd "$(dirname "$0")"

# Fresh keystore per checkout — never commit one. Debug key, alias "probe".
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -storepass android \
    -keypass android -alias probe -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=AdbProbe Debug,O=AdbProbe,C=US"
  echo "generated $KS"
fi

rm -rf out; mkdir -p out/classes
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -o out/base.apk -I "$AJ" --manifest AndroidManifest.xml \
    --min-sdk-version 21 --target-sdk-version 28 out/res.zip
javac -source 8 -target 8 -bootclasspath "$AJ" -classpath "$AJ" -d out/classes src/com/probe/adbroot/*.java
d8 --min-api 21 --lib "$AJ" --output out $(find out/classes -name '*.class')
( cd out && zip -j base.apk classes.dex >/dev/null )
"$BT/zipalign" -f -p 4 out/base.apk out/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out adbprobe.apk out/aligned.apk
echo "built adbprobe.apk"

# Optional manual install (not run by default): adb install -r adbprobe.apk
if [ "${1:-}" = install ]; then adb install -r adbprobe.apk; fi
