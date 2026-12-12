#!/usr/bin/env bash
# Apply only the Alita decoder fix unless optional patches are explicitly named.
set -euo pipefail
root=$(cd "$(dirname "$0")" && pwd)
export ORIG=$(realpath "${VK_APK:-$root/apk/orig_2115.apk}")
expected=424908855f7f2d0a0b1d28be7409b02aa204547357c8ea8f227219e1a33101f8
[[ $(sha256sum "$ORIG" | cut -d' ' -f1) == "$expected" ]] || {
    echo 'Unsupported APK. Review the porting checklist before updating the hash.' >&2
    exit 1
}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
jar=${ANDROID_JAR:-$sdk/platforms/android-28/android.jar}
[[ -f $jar ]] || { echo "Missing $jar" >&2; exit 1; }
key=${VK_KEYSTORE:-$root/keys/vk_patch.keystore}
if [[ -n ${VK_KEY_PASSWORD:-} ]]; then key=$(realpath "$key"); fi
mkdir -p "$root/build"
work=$(mktemp -d "$root/build/run.XXXXXXXX")
echo "Workspace: $work"
cd "$work"
apply_patch() { patch --batch --fuzz=0 -p1 < "$root/$1.patch"; }
apply_patch 01-alita-playback
for feature in "$@"; do
    case "$feature" in
        speed|quality|ads|telemetry|splash) ;;
        *) echo "Unknown option: $feature" >&2; exit 2 ;;
    esac
done
selected() { [[ " $features " == *" $1 "* ]]; }
features="$*"
if selected quality && ! selected speed; then
    echo 'quality requires the speed player hook' >&2
    exit 2
fi
if selected speed; then apply_patch 02-speed; fi
if selected quality; then apply_patch 03-quality; fi
if selected ads; then apply_patch 04-ads; fi
if selected telemetry; then apply_patch 05-telemetry; fi
if selected splash; then apply_patch 06-splash; fi

mkdir cls dex original
javac -source 8 -target 8 -bootclasspath "$jar" -d cls src/vkfix/*.java
d8 --release --min-api 28 --lib "$jar" --output dex cls/vkfix/*.class
baksmali d dex/classes.dex -o helpers
decode() {
    unzip -q "$ORIG" "$1" -d original
    baksmali d "original/$1" -o "$2"
}
decode classes.dex app_smali
[[ ! -e app_smali/vkfix ]]
cp -r helpers/vkfix app_smali/
bash -euo pipefail codec.sh
smali a app_smali -a 28 -o classes.dex
entries=(classes.dex)
if selected speed; then
    decode classes6.dex feat_smali
    python3 speed.py feat_smali
    smali a feat_smali -a 28 -o classes6.dex
    entries+=(classes6.dex)
fi
if selected ads; then
    decode classes5.dex ads_smali
    bash -euo pipefail ads.sh
    smali a ads_smali -a 28 -o classes5.dex
    entries+=(classes5.dex)
fi
if selected telemetry; then
    bash manifest.sh
    entries+=(AndroidManifest.xml)
fi
cp "$ORIG" raw.apk
zip -q -X raw.apk "${entries[@]}"
if selected splash; then bash -euo pipefail splash.sh; fi
zipalign -f -p 4 raw.apk aligned.apk
if [[ -n ${VK_KEY_PASSWORD:-} ]]; then
    apksigner sign --ks "$key" --ks-key-alias "${VK_KEY_ALIAS:-vkpatch}" \
        --ks-pass env:VK_KEY_PASSWORD --key-pass env:VK_KEY_PASSWORD \
        --min-sdk-version 28 --out patched.apk aligned.apk
    apksigner verify --min-sdk-version 28 patched.apk
    echo "Signed: $work/patched.apk"
else
    echo "Requires signing: $work/aligned.apk"
fi
