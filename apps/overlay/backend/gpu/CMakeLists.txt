#
# Standalone GPU counters probe for the alita TV diagnostics overlay.
#
# Links the ORIGINAL, pinned Arm libGPUCounters (MIT) from
# ../../../../source/libGPUCounters — no local modifications to the library.
#
# Armv7 (Android, arm32) build via NDK:
#   cmake -B <build> -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
#         -DANDROID_ABI=armeabi-v7a -DANDROID_PLATFORM=android-28 ...
#
# Host (x86_64 Linux) build for offline arg/JSON/error-path testing:
#   cmake -B <build> ... (no toolchain file)
#

cmake_minimum_required(VERSION 3.13.5)
project(gpu_counters_probe CXX)

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)

set(LIBGPU_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../source/libGPUCounters")

# Vendored library defaults: no exceptions, no RTTI, warnings as errors.
set(HWCPIPE_ENABLE_LTO OFF CACHE BOOL "" FORCE)
set(HWCPIPE_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(HWCPIPE_FRONTEND_ENABLE_TESTS OFF CACHE BOOL "" FORCE)
add_subdirectory("${LIBGPU_ROOT}" "${CMAKE_BINARY_DIR}/libGPUCounters-build")

add_executable(gpu_counters_probe src/gpu_counters_probe.cpp)

target_link_libraries(gpu_counters_probe
    PRIVATE
        hwcpipe
        device)

# Internal pinned header (instance_impl.hpp) exposes negotiated kbase
# version/product/backend type. Vendored unmodified; path is local.
target_include_directories(gpu_counters_probe
    PRIVATE
        "${LIBGPU_ROOT}/backend/device/src/device")

target_compile_options(gpu_counters_probe
    PRIVATE
        -Wall
        -Wextra)

# Same no-exception/no-RTTI discipline as the library (std::error_code only).
target_compile_options(gpu_counters_probe PRIVATE $<$<CXX_COMPILER_ID:GNU,Clang>:-fno-exceptions;-fno-rtti>)
