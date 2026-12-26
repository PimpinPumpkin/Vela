#!/bin/bash
# Builds the eSpeak NG library the Piper voices are phonemized with on a phone, for the
# pronunciation tools in tools/pronunciation/. sherpa-onnx 1.13.3 compiles eSpeak from
# csukuangfj/espeak-ng f6fed6c5, which is rhasspy/espeak-ng 8593723f (the commit
# scripts/build-espeak-dict.sh builds the dictionary from) plus build fixes only. A packaged
# espeak-ng (brew, apt) is a newer engine and lacks espeak_TextToPhonemesWithTerminator, the call
# Piper uses, so its output is close but not the phone's.
#
#   scripts/build-espeak-lib.sh [<espeak-ng source folder>]
#
# The source defaults to build/espeak/src, where build-espeak-dict.sh checks it out; it is fetched
# the same way when missing. Needs cmake and a C compiler. Writes build/espeak/lib/.
set -eu
cd "$(dirname "$0")/.."
SRC="${1:-$PWD/build/espeak/src}"
SOURCE_REPO=https://github.com/rhasspy/espeak-ng
SOURCE_COMMIT=8593723f10cfd9befd50de447f14bf0a9d2a14a4
if [ ! -f "$SRC/CMakeLists.txt" ]; then
    git init -q "$SRC"
    git -C "$SRC" fetch -q --depth 1 "$SOURCE_REPO" "$SOURCE_COMMIT"
    git -C "$SRC" checkout -q FETCH_HEAD
fi
WORK="$PWD/build/espeak/libbuild"
OUT="$PWD/build/espeak/lib"
rm -rf "$WORK" && mkdir -p "$WORK" "$OUT"
# The source's cmake fetches libsonic from GitHub when no system copy is found, even with
# USE_LIBSONIC off. Pointing it at a path that does not exist skips the fetch.
cmake -S "$SRC" -B "$WORK" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON \
    -DFETCHCONTENT_FULLY_DISCONNECTED=ON -DSONIC_LIB=/nonexistent/libsonic -DSONIC_INC=/nonexistent \
    -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF -DUSE_KLATT=OFF \
    -DUSE_SPEECHPLAYER=OFF -DBUILD_ESPEAK_NG_TESTS=OFF -DEXTRA_cmn=OFF -DEXTRA_ru=OFF >/dev/null
cmake --build "$WORK" --target espeak-ng -j 8 >/dev/null
find "$WORK/src" \( -name 'libespeak-ng*.dylib' -o -name 'libespeak-ng.so*' -o -name 'libucd*.dylib' -o -name 'libucd.so*' \) \
    -exec cp -P {} "$OUT/" \;
ls "$OUT"
