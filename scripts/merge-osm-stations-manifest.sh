#!/usr/bin/env bash
# Merge region entries into osm-stations-manifest.json in one upload: the race-safe half of the
# CI matrix (build-osm-stations.sh MANIFEST_MODE=emit drops one entry file per region). Rows are
# replaced by id; regions not in this batch stay.
#
#   scripts/merge-osm-stations-manifest.sh <dir-of-entry-json-files>
#
# Each file in <dir> is one {id,name,url,sizeKb,bbox,count,updatedAt} object. Needs: gh (auth), jq.
set -euo pipefail

DIR="${1:?dir of *.json entry files}"
REPO="${VELA_REPO:-PimpinPumpkin/Vela}"
TAG="osm-stations"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
source "$(dirname "$0")/gh-retry.sh"

# Start from the live manifest. Only a release with no manifest yet starts from an empty list: any
# other failed download fails the merge, or the upload would publish this batch's rows alone.
ASSETS="$(gh_retry gh release view "$TAG" --repo "$REPO" --json assets -q '.assets[].name')"
if grep -qx 'osm-stations-manifest.json' <<<"$ASSETS"; then
  gh_retry gh release download "$TAG" --repo "$REPO" -p osm-stations-manifest.json -O "$WORK/manifest.json" --clobber
else
  echo '{"regions":[]}' > "$WORK/manifest.json"
fi

jq -s '.' "$DIR"/*.json > "$WORK/batch.json"
echo "→ merging $(jq 'length' "$WORK/batch.json") region entries into the manifest"
jq --slurpfile batch "$WORK/batch.json" '
  ($batch[0] | map(.id)) as $ids
  | .regions = ([.regions[] | select(.id as $i | $ids | index($i) | not)] + $batch[0])
  | .regions |= sort_by(.name)
' "$WORK/manifest.json" > "$WORK/osm-stations-manifest.json"

gh_retry gh release upload "$TAG" "$WORK/osm-stations-manifest.json" --clobber --repo "$REPO"
echo "✓ manifest now lists $(jq '.regions | length' "$WORK/osm-stations-manifest.json") regions"
