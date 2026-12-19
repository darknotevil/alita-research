#!/usr/bin/env bash
# Linux build of the alita-TV fork. No install or device commands.
set -euo pipefail
OVERLAY_ROOT=$(cd -- "$(dirname -- "$0")" && pwd)
OVERLAY_SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/.local/opt/android-sdk}}
OVERLAY_BT=${OVERLAY_BUILD_TOOLS:-$OVERLAY_SDK/build-tools/34.0.0}
if [[ -z "${OVERLAY_BUILD_TOOLS:-}" && ! -x "$OVERLAY_BT/aapt2" ]]; then OVERLAY_BT="$HOME/.local/opt/android-sdk/build-tools/34.0.0"; fi
OVERLAY_AJAR=${OVERLAY_ANDROID_JAR:-$OVERLAY_SDK/platforms/android-34/android.jar}
if [[ ! -f "$OVERLAY_AJAR" ]]; then OVERLAY_AJAR="$HOME/Android/Sdk/platforms/android-34/android.jar"; fi
for tool in aapt2 d8 zipalign apksigner; do [[ -x "$OVERLAY_BT/$tool" ]] || { echo "Missing $OVERLAY_BT/$tool" >&2; exit 1; }; done
[[ -f "$OVERLAY_AJAR" ]] || { echo "Missing Android platform jar" >&2; exit 1; }
cd "$OVERLAY_ROOT"
mkdir -p build/backend-classes build/backend-dex build/app-classes build/app-dex build/package/assets
./build-gpu.sh --no-test
# Only disposable build outputs; the signing key is retained between builds.
# OVERLAY_KEYSTORE may point to a keystore outside the tree (signature continuity).
OVERLAY_KEYSTORE=${OVERLAY_KEYSTORE:-}
find build/backend-classes build/backend-dex build/app-classes build/app-dex build/package -type f -delete
mapfile -t backend_sources < <(find backend -name '*.java' -type f | sort)
[[ ${#backend_sources[@]} -gt 0 ]] || { echo 'No collector sources' >&2; exit 1; }
javac --release 8 -classpath "$OVERLAY_AJAR" -d build/backend-classes "${backend_sources[@]}"
jar cf build/collector-classes.jar -C build/backend-classes .
"$OVERLAY_BT/d8" --min-api 28 --lib "$OVERLAY_AJAR" --output build/backend-dex build/collector-classes.jar
cp build/backend-dex/classes.dex build/package/assets/collector.dex
cp build/gpu/game_mode_probe build/package/assets/game_mode_probe
cp build/gpu/gpu_counters_probe build/package/assets/gpu_counters_probe
cp ../../source/libGPUCounters/LICENSE.md build/package/assets/libGPUCounters-LICENSE.txt
# Optional fixed launch assets authored by the collector implementation.
if [[ -d app/assets ]]; then cp -a app/assets/. build/package/assets/; fi
[[ -f backend/collector.sh ]] || { echo "Missing backend/collector.sh" >&2; exit 1; }
cp backend/collector.sh build/package/assets/collector.sh
if [[ -d app/res ]]; then
 "$OVERLAY_BT/aapt2" compile --dir app/res -o build/res.zip
 "$OVERLAY_BT/aapt2" link -o build/base.apk -I "$OVERLAY_AJAR" --manifest app/AndroidManifest.xml --min-sdk-version 28 --target-sdk-version 28 -A build/package/assets build/res.zip
else
 "$OVERLAY_BT/aapt2" link -o build/base.apk -I "$OVERLAY_AJAR" --manifest app/AndroidManifest.xml --min-sdk-version 28 --target-sdk-version 28 -A build/package/assets
fi
mapfile -t app_sources < <(find app/src -name '*.java' -type f | sort)
javac --release 8 -classpath "$OVERLAY_AJAR" -d build/app-classes "${app_sources[@]}"
jar cf build/app-classes.jar -C build/app-classes .
"$OVERLAY_BT/d8" --min-api 28 --lib "$OVERLAY_AJAR" --output build/app-dex build/app-classes.jar
cp build/base.apk build/unsigned.apk
(cd build/app-dex && zip -q -j ../unsigned.apk classes.dex)
"$OVERLAY_BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
if [[ ! -f "$OVERLAY_KEYSTORE" ]]; then
 if [[ -n "${OVERLAY_KEYSTORE:-}" ]]; then echo "Missing keystore: $OVERLAY_KEYSTORE (refusing to create one at a given path)" >&2; exit 1; fi
 echo 'No keystore in clean checkout: generating a fresh local debug key (signature differs from previous builds)'
 keytool -genkeypair -keystore build/tv-overlay.jks -storepass android -keypass android -alias tv-overlay -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Local MiTV Diagnostics' >/dev/null
 OVERLAY_KEYSTORE=build/tv-overlay.jks
fi
"$OVERLAY_BT/apksigner" sign --ks "$OVERLAY_KEYSTORE" --ks-pass pass:android --key-pass pass:android --ks-key-alias tv-overlay --out build/tv-diagnostics-overlay.apk build/aligned.apk
"$OVERLAY_BT/apksigner" verify --verbose build/tv-diagnostics-overlay.apk
sha256sum build/tv-diagnostics-overlay.apk
