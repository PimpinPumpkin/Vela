#!/usr/bin/env bash
# Build ONE region's STATION TABLE (OpenStreetMap's railway, metro, light rail and tram stations,
# their names, codes and outlines) for the `osm-stations` release, and emit or merge its manifest
# entry. The app groups the Transitous stops it draws by these stations (SPEC 8, Stations from OSM).
#
#   scripts/build-osm-stations.sh <id> "<Display name>" <pbf_url>
#
# Output: <id>.bin, the gzipped TSV scripts/osm_stations.py writes (format in its header), with the
# hand-edited fixes in tools/osm-stations-overrides.tsv applied. Named `.bin` like every baked file
# (aapt un-gzips a `.gz` asset). Needs: gh (authenticated), osmium-tool, jq, python3.
set -euo pipefail

ID="${1:?region id}"; NAME="${2:?display name}"; URL="${3:?pbf url}"
REPO="${VELA_REPO:-PimpinPumpkin/Vela}"
TAG="osm-stations"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT

echo "→ downloading $URL"
bash "$ROOT/scripts/fetch-pbf.sh" "$URL" "$WORK/region.osm.pbf"

# [S,W,N,E] from the declared extract region (header.boxes), same rule as every other bake.
read -r MINLON MINLAT MAXLON MAXLAT < <(osmium fileinfo -g header.boxes "$WORK/region.osm.pbf" | tr -d '()' | tr ',' ' ')
BBOX="[$MINLAT,$MINLON,$MAXLAT,$MAXLON]"

echo "→ filtering stations and stop areas"
osmium tags-filter "$WORK/region.osm.pbf" \
  nwr/public_transport=station nwr/railway=station,halt \
  nwr/station=subway,light_rail,monorail,funicular \
  r/public_transport=stop_area \
  -o "$WORK/stations.osm.pbf" --overwrite
rm -f "$WORK/region.osm.pbf"

echo "→ writing the table"
COUNT=$(osmium add-locations-to-ways "$WORK/stations.osm.pbf" -f opl -o - \
  | python3 "$ROOT/scripts/osm_stations.py" "$WORK/$ID.bin" --overrides "$ROOT/tools/osm-stations-overrides.tsv")
SIZE_KB=$(( ( $(stat -f%z "$WORK/$ID.bin" 2>/dev/null || stat -c%s "$WORK/$ID.bin") + 1023 ) / 1024 ))
ASSET_URL="https://github.com/$REPO/releases/download/$TAG/$ID.bin"
UPDATED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
echo "→ $ID: $COUNT stations, ${SIZE_KB} KB, bbox $BBOX"

source "$ROOT/scripts/gh-retry.sh"
ensure_release() {
  gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1 || \
    gh release create "$TAG" --repo "$REPO" --prerelease --title "Station tables" \
      --notes "Baked per-region station tables (railway, metro, light rail and tram stations with their names, codes and outlines) from OpenStreetMap (ODbL) for on-device use. INFRA release - do not delete."
}
gh_retry ensure_release
gh_retry gh release upload "$TAG" "$WORK/$ID.bin" --clobber --repo "$REPO"

ENTRY="$(jq -nc --arg id "$ID" --arg name "$NAME" --arg url "$ASSET_URL" --argjson size "$SIZE_KB" --argjson bbox "$BBOX" \
  --argjson count "$COUNT" --arg updated "$UPDATED_AT" \
  '{id:$id,name:$name,url:$url,sizeKb:$size,bbox:$bbox,count:$count,updatedAt:$updated}')"

if [ "${MANIFEST_MODE:-merge}" = "emit" ]; then
  printf '%s\n' "$ENTRY" > "${ENTRY_OUT:?set ENTRY_OUT in emit mode}"
  echo "✓ built $ID, file uploaded, entry → $ENTRY_OUT (manifest merged separately)"
else
  mkdir -p "$WORK/entries"
  printf '%s\n' "$ENTRY" > "$WORK/entries/$ID.json"
  bash "$ROOT/scripts/merge-osm-stations-manifest.sh" "$WORK/entries"
  echo "✓ published $ID"
fi
