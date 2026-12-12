#!/bin/bash
# Build build/voctest.apk with plain SDK build-tools (no gradle).
# Env: ANDROID_HOME or ANDROID_SDK_ROOT (default ~/Android/Sdk).
# Needs: JDK (javac, java), SDK build-tools (aapt2, zipalign, apksigner),
#        a platform android.jar, and a d8.jar (build-tools or cmdline-tools).
# Note: use the newest d8 available — old d8 versions crash on newer JDKs.
set -e
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
[ -d "$SDK" ] || { echo "ERROR: Android SDK not found; set ANDROID_HOME" >&2; exit 1; }

BT=$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)
[ -n "$BT" ] && [ -x "$BT/aapt2" ] || { echo "ERROR: no build-tools (aapt2) in $SDK/build-tools" >&2; exit 1; }

AJAR=$(ls "$SDK"/platforms/*/android.jar 2>/dev/null | sort -V | tail -1)
[ -n "$AJAR" ] || { echo "ERROR: no platform android.jar in $SDK/platforms (install any platform, API 21+)" >&2; exit 1; }

D8JAR=$(ls "$SDK"/build-tools/*/lib/d8.jar "$SDK"/cmdline-tools/*/lib/d8.jar 2>/dev/null | sort -V | tail -1)
[ -n "$D8JAR" ] || { echo "ERROR: d8.jar not found under $SDK" >&2; exit 1; }
command -v java >/dev/null 2>&1 || { echo "ERROR: java not on PATH (JDK required)" >&2; exit 1; }

rm -rf build && mkdir -p build/classes build/dex
echo "[1/6] aapt2 compile+link (manifest + res -> base apk)  [$BT]"
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -I "$AJAR" --manifest AndroidManifest.xml \
  --min-sdk-version 21 --target-sdk-version 28 \
  build/res.zip \
  -o build/base.apk
echo "[2/6] javac"
javac -source 8 -target 8 -XDstringConcat=inline -bootclasspath "$AJAR" -encoding UTF-8 \
  -d build/classes $(find src -name '*.java') 2>&1 | grep -v 'bootstrap class path' | grep -v 'warning:' || true
echo "[3/6] d8  [$D8JAR]"
java -cp "$D8JAR" com.android.tools.r8.D8 --min-api 21 --lib "$AJAR" --output build/dex \
  $(find build/classes -name '*.class')
echo "[4/6] add classes.dex"
cp build/dex/classes.dex build/classes.dex
(cd build && zip -j -q base.apk classes.dex)
echo "[5/6] zipalign"
$BT/zipalign -f 4 build/base.apk build/voctest-aligned.apk
echo "[6/6] sign"
KS=debug.keystore
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias d -storepass android -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=voctest" >/dev/null 2>&1
fi
$BT/apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out build/voctest.apk build/voctest-aligned.apk
$BT/apksigner verify build/voctest.apk && echo "OK -> build/voctest.apk"
ls -la build/voctest.apk
