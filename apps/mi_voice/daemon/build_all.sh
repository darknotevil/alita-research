#!/bin/bash
# Build every standalone tool in src/ (each has its own main()).
# Requires NDK (see build_one.sh header) and the sysroot/ tree (see README).
set -e
cd "$(dirname "$0")"
for f in src/*.cpp; do ./build_one.sh "$(basename "$f" .cpp)"; done
