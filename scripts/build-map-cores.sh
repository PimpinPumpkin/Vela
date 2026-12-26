#!/usr/bin/env bash
# Builds libvelacores.so (app/src/main/cpp/velacores.c) for the three ABIs into app/src/main/jniLibs, which is not
# committed. Run it before a build that is to have it (ui/map/MapCores.kt); without the library the app changes nothing.
#
#   scripts/build-map-cores.sh
#
# The NDK is taken from ANDROID_NDK_HOME, else the newest one under ANDROID_HOME/ndk.
set -euo pipefail
cd "$(dirname "$0")/.."

NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ]; then
  SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  [ -n "$SDK" ] && NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
fi
[ -n "$NDK" ] && [ -d "$NDK/toolchains/llvm/prebuilt" ] || { echo "no NDK: set ANDROID_NDK_HOME" >&2; exit 1; }
BIN="$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin | head -n 1)"
CLANG="$BIN/clang"
[ -x "$CLANG" ] || CLANG="$BIN/clang.exe"

build() { # <abi> <target triple>
  mkdir -p "app/src/main/jniLibs/$1"
  "$CLANG" --target="$2" -shared -fPIC -Os -s -nostdlib++ -Wl,-z,max-page-size=16384 \
    -o "app/src/main/jniLibs/$1/libvelacores.so" app/src/main/cpp/velacores.c
  echo "built app/src/main/jniLibs/$1/libvelacores.so"
}
build arm64-v8a aarch64-linux-android26
build armeabi-v7a armv7a-linux-androideabi26
build x86_64 x86_64-linux-android26
