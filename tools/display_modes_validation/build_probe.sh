#!/usr/bin/env bash
# Offline only. Reuses the project's SDK/javac/d8/aapt2 build pattern.
set -euo pipefail
probe_root=$(cd -- "$(dirname -- "$0")" && pwd)
probe_sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/.local/opt/android-sdk}}
probe_bt=${DISPLAY_PROBE_BUILD_TOOLS:-$probe_sdk/build-tools/34.0.0}
probe_jar=${DISPLAY_PROBE_ANDROID_JAR:-$probe_sdk/platforms/android-34/android.jar}
if [[ ! -x "$probe_bt/aapt2" ]]; then probe_bt="$HOME/.local/opt/android-sdk/build-tools/34.0.0"; fi
if [[ ! -f "$probe_jar" ]]; then probe_jar="$HOME/Android/Sdk/platforms/android-34/android.jar"; fi
for binary in aapt2 d8 zipalign apksigner; do test -x "$probe_bt/$binary"; done
test -f "$probe_jar"
mkdir -p "$probe_root/build/classes" "$probe_root/build/dex" "$probe_root/tmp"
export TMPDIR="$probe_root/tmp"
export JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$probe_root/tmp"
javac --release 8 -classpath "$probe_jar" -d "$probe_root/build/classes" "$probe_root/probe/ModeProbeActivity.java"
jar cf "$probe_root/build/classes.jar" -C "$probe_root/build/classes" .
"$probe_bt/d8" --min-api 28 --lib "$probe_jar" --output "$probe_root/build/dex" "$probe_root/build/classes.jar"
"$probe_bt/aapt2" link -o "$probe_root/build/base.apk" -I "$probe_jar" --manifest "$probe_root/probe/AndroidManifest.xml" --min-sdk-version 28 --target-sdk-version 28
cp "$probe_root/build/base.apk" "$probe_root/build/unsigned.apk"
(cd "$probe_root/build/dex" && zip -q -j ../unsigned.apk classes.dex)
"$probe_bt/zipalign" -f -p 4 "$probe_root/build/unsigned.apk" "$probe_root/build/aligned.apk"
if [[ ! -f "$probe_root/build/probe.jks" ]]; then
  keytool -genkeypair -keystore "$probe_root/build/probe.jks" -storepass android -keypass android -alias probe -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Local Display Mode Probe' >/dev/null
fi
"$probe_bt/apksigner" sign --ks "$probe_root/build/probe.jks" --ks-pass pass:android --key-pass pass:android --ks-key-alias probe --out "$probe_root/build/display-mode-probe.apk" "$probe_root/build/aligned.apk"
"$probe_bt/apksigner" verify --verbose "$probe_root/build/display-mode-probe.apk"
sha256sum "$probe_root/build/display-mode-probe.apk"
