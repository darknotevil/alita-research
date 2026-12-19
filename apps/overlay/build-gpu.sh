#!/usr/bin/env bash
# Repeatable build for the GPU counters probe (backend/gpu).
#
# - arm32 (armeabi-v7a, API 28, bionic) target for the alita TV, via Android NDK clang.
# - Optional host x86_64 build + offline behaviour tests (no device needed).
# - No installs, no TV/adb commands, no device interaction of any kind.
#
# Outputs:
#   build/gpu/gpu_counters_probe           arm32 bionic PIE binary (stripped)
#   build/gpu/gpu_counters_probe.sha256    sha256 of the binary
#   build/gpu/host/gpu_counters_probe      host build (offline testing only)
#
# NDK search order (searches installed toolchains first):
#   $ANDROID_NDK_HOME, $ANDROID_NDK_ROOT, $ANDROID_NDK,
#   ~/Android/Sdk/android-ndk-r*, ~/Android/Sdk/ndk/*/android-ndk-r*
set -euo pipefail
OVERLAY_ROOT=$(cd -- "$(dirname -- "$0")" && pwd)
GPU_ROOT="$OVERLAY_ROOT/backend/gpu"
OUT_DIR="$OVERLAY_ROOT/build/gpu"
HOST_ONLY=0
DO_TEST=1
for arg in "$@"; do
  case "$arg" in
    --host-only) HOST_ONLY=1 ;;
    --no-test) DO_TEST=0 ;;
    -h|--help) sed -n '2,20p' "$0"; exit 0 ;;
    *) echo "unknown option: $arg" >&2; exit 2 ;;
  esac
done

find_ndk() {
  local cand
  for cand in "${ANDROID_NDK_HOME:-}" "${ANDROID_NDK_ROOT:-}" "${ANDROID_NDK:-}" \
              "$HOME"/Android/Sdk/android-ndk-r* "$HOME"/Android/Sdk/ndk/* \
              "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/nonexistent}}"/ndk/*; do
    [[ -n "$cand" && -x "$cand/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi28-clang++" ]] || continue
    printf '%s' "$cand"
    return 0
  done
  return 1
}

command -v cmake >/dev/null || { echo "cmake is required" >&2; exit 1; }
command -v make >/dev/null || { echo "make is required" >&2; exit 1; }

# Vendored library provenance check (original Arm libGPUCounters, pinned).
PROV="$OVERLAY_ROOT/../../source/libGPUCounters"
[[ -f "$PROV/LICENSE.md" ]] || { echo "source/libGPUCounters missing LICENSE.md" >&2; exit 1; }
[[ -d "$PROV/backend/device" && -d "$PROV/hwcpipe" ]] || { echo "source/libGPUCounters incomplete" >&2; exit 1; }
PINNED="438edc2d42aa1d96e81c4a91875aa7d109544a0e"
grep -q "$PINNED" "$GPU_ROOT/PROVENANCE.md" || { echo "PROVENANCE.md missing pinned revision $PINNED" >&2; exit 1; }

mkdir -p "$OUT_DIR"
BUILD_COMMON=(-DCMAKE_BUILD_TYPE=Release -DHWCPIPE_ENABLE_LTO=OFF -DHWCPIPE_BUILD_EXAMPLES=OFF)

# --- host build + offline tests -------------------------------------------
HOST_CC=$(command -v g++ || command -v c++ || true)
[[ -n "$HOST_CC" ]] || { echo "no host C++ compiler for offline tests" >&2; exit 1; }
cmake -B "$OUT_DIR/host" -S "$GPU_ROOT" "${BUILD_COMMON[@]}" >/dev/null
make -C "$OUT_DIR/host" -j"$(nproc)" >/dev/null
echo "host build: $OUT_DIR/host/gpu_counters_probe"

host_test() {
  local bin="$OUT_DIR/host/gpu_counters_probe" tmp rc
  tmp=$(mktemp -d)
  trap 'rm -rf "$tmp"' RETURN

  # 1. missing device: info exits 3 and emits valid JSON lines
  rc=0; "$bin" info --json-out "$tmp/info.json" >/dev/null 2>&1 || rc=$?
  [[ "$rc" == 3 ]] || { echo "TEST FAIL: info expected exit 3, got $rc" >&2; exit 1; }
  python3 - "$tmp/info.json" <<'EOF' || exit 1
import json,sys
for ln in open(sys.argv[1]):
    json.loads(ln)
EOF

  # 2. missing device: sample exits 3 with valid JSON, no fd/counter side effects
  rc=0; "$bin" sample --samples 2 --interval-ms 50 --json-out "$tmp/sample.json" >/dev/null 2>&1 || rc=$?
  [[ "$rc" == 3 ]] || { echo "TEST FAIL: sample expected exit 3, got $rc" >&2; exit 1; }
  python3 - "$tmp/sample.json" <<'EOF' || exit 1
import json,sys
for ln in open(sys.argv[1]):
    o=json.loads(ln)
    assert o["type"] in ("header","error")
EOF
  grep -q '"stage":"open"' "$tmp/sample.json" || { echo "TEST FAIL: sample must fail at open stage" >&2; exit 1; }

  # 3. arg coherence: assumed clock requires provenance; unbounded runs refused
  rc=0; "$bin" sample --samples 3 --interval-ms 100 --clock-hz 552000000 >/dev/null 2>&1 || rc=$?
  [[ "$rc" == 2 ]] || { echo "TEST FAIL: clock-without-provenance must exit 2, got $rc" >&2; exit 1; }
  rc=0; "$bin" sample --samples 100 --interval-ms 60000 --max-runtime-ms 120000 >/dev/null 2>&1 || rc=$?
  [[ "$rc" == 2 ]] || { echo "TEST FAIL: unbounded run must exit 2, got $rc" >&2; exit 1; }
  rc=0; "$bin" bogus >/dev/null 2>&1 || rc=$?
  [[ "$rc" == 2 ]] || { echo "TEST FAIL: unknown mode must exit 2, got $rc" >&2; exit 1; }

  echo "host offline tests: PASS (4/4)"
}
if [[ "$DO_TEST" == 1 ]]; then host_test; fi

# --- arm32 build -----------------------------------------------------------
if [[ "$HOST_ONLY" == 1 ]]; then
  echo "host-only requested; skipping arm32"
  exit 0
fi
NDK=$(find_ndk) || { echo "no Android NDK with armv7a clang found; set ANDROID_NDK_HOME (see header)" >&2; exit 1; }
echo "NDK: $NDK"
cmake -B "$OUT_DIR/arm32" -S "$GPU_ROOT" "${BUILD_COMMON[@]}" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=armeabi-v7a \
  -DANDROID_PLATFORM=android-28 >/dev/null
make -C "$OUT_DIR/arm32" -j"$(nproc)" >/dev/null
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi28-clang" \
  -Wall -Wextra -Werror -Os "$OVERLAY_ROOT/backend/game_mode.c" -ldl -o "$OUT_DIR/game_mode_probe"
STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
[[ -x "$STRIP" ]] && "$STRIP" "$OUT_DIR/arm32/gpu_counters_probe"
cp "$OUT_DIR/arm32/gpu_counters_probe" "$OUT_DIR/gpu_counters_probe"
sha256sum "$OUT_DIR/gpu_counters_probe" | awk '{print $1}' > "$OUT_DIR/gpu_counters_probe.sha256"
file "$OUT_DIR/gpu_counters_probe"
echo "arm32 artifact: $OUT_DIR/gpu_counters_probe (sha256 $(cat "$OUT_DIR/gpu_counters_probe.sha256"))"
echo "Done. No install, no TV commands; parent reviews and runs bounded probes."
