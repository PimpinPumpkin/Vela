#!/bin/bash
# Builds tools/pronunciation/bench/tts_bench.c for a phone or an emulator, linked against the
# sherpa-onnx libraries inside the vendored AAR, so a timing uses exactly what the app runs.
#
#   scripts/build-tts-bench.sh <sherpa-onnx source at v1.13.3> [abi=arm64-v8a] [aar]
#
# The source folder needs only sherpa-onnx/c-api/c-api.h at the AAR's version. Needs the Android
# NDK (ANDROID_HOME/ndk/<version>). Writes build/tts-bench/<abi>/: the binary and its libraries.
# Run it from /data/local/tmp, never from the app's folder:
#
#   adb push build/tts-bench/arm64-v8a /data/local/tmp/vela-bench
#   adb push <unpacked voice> /data/local/tmp/vela-bench/voice
#   adb shell 'cd /data/local/tmp/vela-bench && LD_LIBRARY_PATH=. ./tts-bench voice lines.txt 2 3 0.8'
set -eu
cd "$(dirname "$0")/.."
SRC="$(cd "${1:?give a sherpa-onnx source folder holding sherpa-onnx/c-api/c-api.h}" && pwd)"
ABI="${2:-arm64-v8a}"
AAR="${3:-app/libs/sherpa-onnx-1.13.3.aar}"
SDK="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' local.properties 2>/dev/null)}"
NDK="$(ls -d "$SDK"/ndk/* | sort -V | tail -1)"
HOST="$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)"
case "$ABI" in
  arm64-v8a) TRIPLE=aarch64-linux-android26 ;;
  x86_64) TRIPLE=x86_64-linux-android26 ;;
  *) echo "abi is arm64-v8a or x86_64" >&2; exit 1 ;;
esac
OUT="$PWD/build/tts-bench/$ABI"
rm -rf "$OUT" && mkdir -p "$OUT"
unzip -q -j -o "$AAR" "jni/$ABI/*.so" -d "$OUT"
"$NDK/toolchains/llvm/prebuilt/$HOST/bin/$TRIPLE-clang" -O2 -Wno-deprecated-declarations \
    -I "$SRC" tools/pronunciation/bench/tts_bench.c -L "$OUT" -lsherpa-onnx-c-api \
    -Wl,-rpath,'$ORIGIN' -o "$OUT/tts-bench"
ls "$OUT"
