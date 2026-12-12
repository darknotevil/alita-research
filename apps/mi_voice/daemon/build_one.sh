#!/bin/bash
# Build one standalone daemon tool:  ./build_one.sh mi_voc_daemon
# (each src/<name>.cpp has its own main() and builds into build/<name>)
#
# Toolchain: Android NDK r25c or newer, armv7a-linux-androideabi28.
# Our own C++ runtime is linked STATICALLY (-static-libstdc++). The device's
# /system/lib/libc++.so uses the old __1 ABI; NDK r27+/LLVM 17+ headers can no longer
# be forced back to it (-D_LIBCPP_ABI_NAMESPACE=__1 is overridden by __config_site), so
# linking the device libc++ breaks on modern NDKs. Nothing std:: crosses into the device
# libs (only POD / hidl types), so a self-contained static runtime is the portable fix;
# the device libs keep resolving their own __1 symbols from /system/lib at runtime.
#   Located via $ANDROID_NDK_HOME, or the newest NDK under $ANDROID_HOME/ndk/,
#   or $ANDROID_SDK_ROOT/ndk/, or ~/Android/Sdk/ndk/.
#
# Sysroot (NOT included in this checkout — see README, "Sysroot" section):
#   sysroot/include : AOSP android-9 headers (libhidl base+transport, libhwbinder,
#                     system/core libutils/libcutils/liblog/libsystem, libbase)
#   sysroot/lib     : armv7 device libs from the TV /system/lib: libc++ libhidlbase
#                     libhidltransport libhwbinder libutils libcutils liblog libbase
set -e
cd "$(dirname "$0")"

# --- locate NDK ---
find_ndk() {
  if [ -n "$ANDROID_NDK_HOME" ] && [ -d "$ANDROID_NDK_HOME/toolchains" ]; then
    echo "$ANDROID_NDK_HOME"; return 0
  fi
  local base="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
  local newest
  newest=$( (ls -d "$base"/ndk/* "$base"/android-ndk-* 2>/dev/null; ls -d "$HOME"/android-ndk-* /opt/android-ndk-* 2>/dev/null) | sort -V | tail -1 )
  [ -n "$newest" ] && { echo "$newest"; return 0; }
  return 1
}
NDK=$(find_ndk || true)
[ -n "$NDK" ] || { echo "ERROR: Android NDK not found. Set ANDROID_NDK_HOME (r25c or newer)." >&2; exit 1; }
CXX=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi28-clang++
[ -x "$CXX" ] || { echo "ERROR: armv7a-androideabi28 clang++ not found under $NDK" >&2; exit 1; }

# --- sysroot check (device libs + AOSP-9 headers are not shipped) ---
I=sysroot/include
[ -d "$I/libhidl" ] && [ -d "sysroot/lib" ] || {
  echo "ERROR: ./sysroot/ not populated — daemon links against device libs + AOSP-9 headers." >&2
  echo "       See README.md, 'Sysroot' section, for what to place in sysroot/{include,lib}." >&2
  exit 1
}

INCS="-I$I/libhidl/base/include -I$I/libhidl/transport/include -I$I/libhwbinder/include -I$I/core_libutils_include -I$I/core_libcutils_include -I$I/core_base_include -I$I/core_liblog_include -I$I/core_libsystem_include"
mkdir -p build
$CXX -std=c++17 -fPIE -pie -Wall -static-libstdc++ $INCS "src/$1.cpp" \
  sysroot/lib/libhidlbase.so sysroot/lib/libhidltransport.so sysroot/lib/libhwbinder.so \
  sysroot/lib/libutils.so sysroot/lib/libcutils.so sysroot/lib/liblog.so sysroot/lib/libbase.so \
  -o "build/$1"
echo "built build/$1"
