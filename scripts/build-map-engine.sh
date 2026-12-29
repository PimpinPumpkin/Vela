#!/usr/bin/env bash
# Builds the map engine the app ships: MapLibre Native for Android, at the version of the Maven artifact
# in gradle/libs.versions.toml, with the changes in engine/patches (SPEC 6, The map engine). The Java
# side stays Maven's; only libmaplibre.so is replaced.
#
# Usage: scripts/build-map-engine.sh [out-dir] [abi ...]    (default: app/libs, all four)
# Writes map-engine-<version>.zip (jni/<abi>/libmaplibre.so and the licenses) for app/libs, and
# map-engine-<version>-symbols.zip for reading a crash. <version> is `vela.mapEngine` in
# gradle.properties: MapLibre's version, a dash and a number that goes up with every change here.
#
# Needs git, Python, CMake 3.24 or newer, Ninja, and the NDK below (sdkmanager "ndk;28.2.13676358"), found in
# ANDROID_NDK_HOME or under the Android SDK. MAP_ENGINE_WORK keeps the checkout and the build folders for
# the next run.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK_VERSION=28.2.13676358
MIMALLOC_TAG=v3.7.2
MIMALLOC_COMMIT=d152301e379fd5040408a9a1f60b4b0db9811ab4
MAPLIBRE_COMMIT=0e98316e4da449236147ed563e61593661fe83f7

OUT="${1:-$ROOT/app/libs}"; [ $# -gt 0 ] && shift
ABIS="${*:-arm64-v8a armeabi-v7a x86 x86_64}"
VERSION=$(sed -n 's/^vela.mapEngine=//p' "$ROOT/gradle.properties")
MAPLIBRE="${VERSION%-*}"
pinned=$(sed -n 's/^maplibre = "\(.*\)"$/\1/p' "$ROOT/gradle/libs.versions.toml")
[ "$MAPLIBRE" = "$pinned" ] || { echo "vela.mapEngine is $VERSION, but the app uses MapLibre $pinned" >&2; exit 1; }

NDK="${ANDROID_NDK_HOME:-}"
if [ ! -f "$NDK/source.properties" ] || ! grep -q "$NDK_VERSION" "$NDK/source.properties"; then
  NDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}/ndk/$NDK_VERSION"
fi
[ -d "$NDK" ] || { echo "NDK $NDK_VERSION is not installed" >&2; exit 1; }

if [ -n "${MAP_ENGINE_WORK:-}" ]; then
  WORK="$MAP_ENGINE_WORK"; mkdir -p "$WORK"; WORK="$(cd "$WORK" && pwd)"
else
  WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
fi

# checkout <folder> <repository> <tag> <commit>: a tag can be moved, so the commit is checked too.
checkout() {
  [ -d "$WORK/$1/.git" ] || git -c advice.detachedHead=false clone -q --depth 1 --branch "$3" "$2" "$WORK/$1"
  [ "$(git -C "$WORK/$1" rev-parse HEAD)" = "$4" ] || { echo "$2 $3 is not commit $4" >&2; exit 1; }
}
checkout maplibre https://github.com/maplibre/maplibre-native "android-v$MAPLIBRE" "$MAPLIBRE_COMMIT"
checkout mimalloc https://github.com/microsoft/mimalloc "$MIMALLOC_TAG" "$MIMALLOC_COMMIT"
cd "$WORK/maplibre"
git reset -q --hard && git clean -fdq
# --force: a run that was stopped in the middle can leave a submodule without its files.
git submodule update -q --init --recursive --force --depth 1 --jobs 8
for p in "$ROOT"/engine/patches/*.patch; do
  git apply --index "$p" || { echo "$(basename "$p") does not apply to MapLibre $MAPLIBRE" >&2; exit 1; }
done

# The paths of the machine that builds it stay out of the library.
MAPPED="-ffile-prefix-map=$WORK/maplibre=/maplibre -ffile-prefix-map=$WORK/mimalloc=/mimalloc -ffile-prefix-map=$WORK=/build"
rm -rf "$WORK/out"
for abi in $ABIS; do
  cmake -G Ninja -S platform/android/MapLibreAndroid/src/cpp -B "$WORK/build-$abi" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-23 -DANDROID_STL=c++_static -DANDROID_TOOLCHAIN=clang \
    -DANDROID_CPP_FEATURES=exceptions -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_BUILD_TYPE=RelWithDebInfo -DMLN_WITH_OPENGL=ON \
    -DMLN_ANDROID_OPTIMIZE=-O3 -DMLN_ANDROID_LTO=-flto=thin \
    -DMLN_OWN_ALLOCATOR=ON -DMLN_MIMALLOC_DIR="$WORK/mimalloc" \
    -DCMAKE_C_FLAGS="$MAPPED" -DCMAKE_CXX_FLAGS="$MAPPED" > "$WORK/$abi.log" 2>&1 \
    || { tail -n 40 "$WORK/$abi.log" >&2; exit 1; }
  cmake --build "$WORK/build-$abi" --target maplibre >> "$WORK/$abi.log" 2>&1 \
    || { grep -m5 -A12 'error:\|FAILED' "$WORK/$abi.log" >&2; exit 1; }
  so=$(find "$WORK/build-$abi" -name libmaplibre.so | sed -n 1p)
  strip=$(echo "$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip)
  mkdir -p "$WORK/out/jni/$abi" "$WORK/out/symbols/$abi"
  "$strip" --strip-unneeded -o "$WORK/out/jni/$abi/libmaplibre.so" "$so"
  "$strip" --strip-debug -o "$WORK/out/symbols/$abi/libmaplibre.so" "$so"
  if grep -qaF "$WORK" "$WORK/out/jni/$abi/libmaplibre.so"; then echo "$abi: a path of this machine is in the library" >&2; exit 1; fi
  echo "$abi: $(stat -c%s "$WORK/out/jni/$abi/libmaplibre.so") bytes"
done
mkdir -p "$WORK/out/licenses"
cp LICENSE.md "$WORK/out/licenses/maplibre-native.md"
cp "$WORK/mimalloc/LICENSE" "$WORK/out/licenses/mimalloc.txt"

mkdir -p "$OUT"; OUT="$(cd "$OUT" && pwd)"
# One order and one date, so the same libraries make the same file.
python3 - "$WORK/out" "$OUT/map-engine-$VERSION" <<'PY'
import os, sys, zipfile
root, name = sys.argv[1:]
for path, parts in ((name + '.zip', ('jni', 'licenses')), (name + '-symbols.zip', ('symbols',))):
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for f in sorted(os.path.join(d, f) for part in parts for d, _, files in os.walk(os.path.join(root, part)) for f in files):
            info = zipfile.ZipInfo(os.path.relpath(f, root), (2026, 1, 1, 0, 0, 0))
            info.external_attr, info.compress_type = 0o644 << 16, zipfile.ZIP_DEFLATED
            with open(f, 'rb') as data: z.writestr(info, data.read())
PY
echo "$OUT/map-engine-$VERSION.zip"
