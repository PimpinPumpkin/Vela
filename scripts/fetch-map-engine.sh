#!/usr/bin/env bash
# Puts the map engine that gradle.properties pins (`vela.mapEngine`) into app/libs, from this repository's
# `map-engine` release, else the upstream one's. A build without it ships MapLibre's own library.
#
# Usage: scripts/fetch-map-engine.sh             download it
#        scripts/fetch-map-engine.sh check <apk> ...   fail unless each APK carries exactly that engine
set -euo pipefail
cd "$(dirname "$0")/.."
v=$(sed -n 's/^vela.mapEngine=//p' gradle.properties)
zip="app/libs/map-engine-$v.zip"

if [ "${1:-}" = check ]; then
  shift
  for apk in "$@"; do
    abis=$(unzip -Z1 "$apk" 'lib/*/libmaplibre.so' | cut -d/ -f2)
    [ -n "$abis" ] || { echo "$apk has no map engine" >&2; exit 1; }
    for abi in $abis; do
      cmp -s <(unzip -p "$apk" "lib/$abi/libmaplibre.so") <(unzip -p "$zip" "jni/$abi/libmaplibre.so") \
        || { echo "$(basename "$apk"): the $abi map engine is not map-engine-$v" >&2; exit 1; }
    done
    echo "$(basename "$apk"): map engine $v for" $abis
  done
  exit 0
fi

mkdir -p app/libs
for repo in ${GITHUB_REPOSITORY:-} PimpinPumpkin/Vela; do
  if curl -fsSL --retry 3 -o "$zip.part" "https://github.com/$repo/releases/download/map-engine/map-engine-$v.zip" && unzip -tq "$zip.part" > /dev/null; then
    mv "$zip.part" "$zip"; echo "map engine $v from $repo"; exit 0
  fi
done
rm -f "$zip.part"
echo "map-engine-$v.zip is on no map-engine release: map-engine.yml builds it, or run scripts/build-map-engine.sh" >&2
exit 1
