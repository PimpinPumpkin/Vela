#!/usr/bin/env bash
# Build ONE region's STATION TABLE (OpenStreetMap's railway, metro, light rail and tram stations,
# their names, codes and outlines) from an extract already on disk, and upload it to the
# `osm-stations` release. The app groups the Transitous stops it draws by these stations (SPEC 8,
# Stations from OSM). scripts/build-road-features.sh runs it on the extract it has downloaded, so
# the table costs no download of its own.
#
#   scripts/build-osm-stations.sh <id> <region.osm.pbf>
#
# Output: <id>.bin in $STATIONS_OUT (default: the current folder), the gzipped TSV
# scripts/osm_stations.py writes (format in its header), with the hand-edited fixes in
# tools/osm-stations-overrides.tsv applied. Named `.bin` like every baked file (aapt un-gzips a
# `.gz` asset). With STATIONS_ENTRY_OUT set, it also writes {id,count,bbox} there for
# scripts/repair-osm-stations-manifest.sh. STATIONS_BBOX is the extract's [S,W,N,E] when the caller
# has read it. STATIONS_UPLOAD=0 builds without uploading (a local run); STATIONS_RELEASE_READY=1
# skips the release check (the workflow's prep job made it). Needs: osmium-tool, python3, jq, and
# gh (authenticated) to upload.
set -euo pipefail

ID="${1:?region id}"; PBF="${2:?region .osm.pbf}"
REPO="${VELA_REPO:-PimpinPumpkin/Vela}"
TAG="osm-stations"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${STATIONS_OUT:-$PWD}"
mkdir -p "$OUT"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

BBOX="${STATIONS_BBOX:-}"
if [ -z "$BBOX" ]; then
  # [S,W,N,E] from the declared extract region (header.boxes), as every other bake reads it.
  read -r MINLON MINLAT MAXLON MAXLAT < <(osmium fileinfo -g header.boxes "$PBF" | tr -d '()' | tr ',' ' ')
  BBOX="[$MINLAT,$MINLON,$MAXLAT,$MAXLON]"
fi

echo "→ stations: filtering stations and stop areas"
osmium tags-filter "$PBF" \
  nwr/public_transport=station nwr/railway=station,halt \
  nwr/station=subway,light_rail,monorail,funicular \
  r/public_transport=stop_area \
  -o "$WORK/stations.osm.pbf" --overwrite

echo "→ stations: writing the table"
COUNT=$(osmium add-locations-to-ways "$WORK/stations.osm.pbf" -f opl -o - \
  | python3 "$ROOT/scripts/osm_stations.py" "$OUT/$ID.bin" --overrides "$ROOT/tools/osm-stations-overrides.tsv")
SIZE_KB=$(( ( $(stat -f%z "$OUT/$ID.bin" 2>/dev/null || stat -c%s "$OUT/$ID.bin") + 1023 ) / 1024 ))
echo "→ stations: $ID: $COUNT stations, ${SIZE_KB} KB, bbox $BBOX"

if [ "${STATIONS_UPLOAD:-1}" != "0" ]; then
  source "$ROOT/scripts/gh-retry.sh"
  if [ "${STATIONS_RELEASE_READY:-0}" != "1" ]; then
    source "$ROOT/scripts/bake-lib.sh" # CELLS_RELEASE_TARGET: data releases sit on the root commit
    ensure_release() {
      gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1 || \
        gh release create "$TAG" --repo "$REPO" --prerelease --target "$CELLS_RELEASE_TARGET" --title "Station tables" \
          --notes "Baked per-region station tables (railway, metro, light rail and tram stations with their names, codes and outlines) from OpenStreetMap (ODbL) for on-device use. INFRA release - do not delete."
    }
    gh_retry ensure_release
  fi
  gh_retry gh release upload "$TAG" "$OUT/$ID.bin" --clobber --repo "$REPO"
fi

if [ -n "${STATIONS_ENTRY_OUT:-}" ]; then
  jq -nc --arg id "$ID" --argjson count "$COUNT" --argjson bbox "$BBOX" '{id:$id,count:$count,bbox:$bbox}' > "$STATIONS_ENTRY_OUT"
fi
