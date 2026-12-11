#!/usr/bin/env bash
# Build osm-stations-manifest.json from the <id>.bin station tables on the osm-stations release
# (SPEC 8, Stations from OSM): the name from tools/routing-regions.json, the size and updatedAt
# from the release asset (its upload time, so a rebaked table reads as new), the bounds and the
# station count from this run's entries, else from the old manifest's row, else (bounds only) from
# app/src/main/assets/region_polys.json. A table with no bounds anywhere is left out until its next
# bake.
#
# This is the bake's merge as well as its repair: the manifest is a function of what is published,
# so a merge that never ran, or ran before another upload, costs a table nothing. The road features
# workflow runs it after its region jobs.
#
#   scripts/repair-osm-stations-manifest.sh [entries-dir]
#
# entries-dir holds {id,count,bbox} files from scripts/build-osm-stations.sh (STATIONS_ENTRY_OUT).
# Needs: gh (authenticated), jq.
set -euo pipefail
REPO="${VELA_REPO:-PimpinPumpkin/Vela}"
TAG="osm-stations"
ENTRIES="${1:-}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
source "$ROOT/scripts/gh-retry.sh"

if [ -n "$ENTRIES" ] && ls "$ENTRIES"/*.json >/dev/null 2>&1; then
  jq -s 'map({key: .id, value: .}) | from_entries' "$ENTRIES"/*.json > "$WORK/fresh.json"
else
  echo '{}' > "$WORK/fresh.json"
fi

list_assets() {
  gh_retry gh release view "$TAG" --repo "$REPO" --json assets -q '.assets[] | "\(.name) \(.size) \(.updatedAt)"' | sort
}

derive() {
  list_assets > "$WORK/assets.txt"
  if grep -q '^osm-stations-manifest\.json ' "$WORK/assets.txt"; then
    gh_retry gh release download "$TAG" --repo "$REPO" -p osm-stations-manifest.json -O "$WORK/old.json" --clobber
  else
    echo '{"regions":[]}' > "$WORK/old.json"
  fi
  : > "$WORK/rows.ndjson"
  while read -r NAME SIZE UPDATED; do
    case "$NAME" in *.bin) ;; *) continue ;; esac
    ID="${NAME%.bin}"
    ROW=$(jq -nc --arg id "$ID" --arg updated "$UPDATED" --argjson size "$SIZE" \
      --arg url "https://github.com/$REPO/releases/download/$TAG/$NAME" \
      --slurpfile fresh "$WORK/fresh.json" --slurpfile old "$WORK/old.json" \
      --slurpfile catalog "$ROOT/tools/routing-regions.json" --slurpfile polys "$ROOT/app/src/main/assets/region_polys.json" '
      ($fresh[0][$id] // {}) as $f
      | ([$old[0].regions[] | select(.id == $id)][0] // {}) as $o
      | ([$catalog[0].regions[] | select(.id == $id)][0].name // $o.name // $id) as $name
      | ([$polys[0][$id].o // [] | .[][]]) as $p
      | ([range(0; $p | length; 2) as $i | $p[$i]]) as $lats
      | ([range(1; $p | length; 2) as $i | $p[$i]]) as $lons
      | (if ($lats | length) > 0 then [($lats | min), ($lons | min), ($lats | max), ($lons | max)] else null end) as $polyBox
      | ($f.bbox // $o.bbox // $polyBox) as $bbox
      | (if $f.count != null then $f.count elif $o.updatedAt == $updated then $o.count else null end) as $count
      | if $bbox == null then empty else
          {id: $id, name: $name, url: $url, sizeKb: ((($size + 1023) / 1024) | floor), bbox: $bbox, updatedAt: $updated}
          + (if $count == null then {} else {count: $count} end)
        end')
    if [ -z "$ROW" ]; then echo "skip $ID (no bounds in this run, the old manifest or region_polys.json)"; continue; fi
    printf '%s\n' "$ROW" >> "$WORK/rows.ndjson"
  done < "$WORK/assets.txt"
  jq -s '{regions: sort_by(.name)}' "$WORK/rows.ndjson" > "$WORK/osm-stations-manifest.json"
}

for attempt in 1 2 3; do
  derive
  gh_retry gh release upload "$TAG" "$WORK/osm-stations-manifest.json" --clobber --repo "$REPO"
  echo "station tables manifest lists $(jq '.regions | length' "$WORK/osm-stations-manifest.json") regions (attempt $attempt)"
  # A table uploaded while this ran is not in the listing above; go round once more.
  list_assets > "$WORK/assets.after"
  if diff -q <(grep '\.bin ' "$WORK/assets.txt") <(grep '\.bin ' "$WORK/assets.after") >/dev/null; then break; fi
  echo "the release changed during the merge; deriving again"
done
