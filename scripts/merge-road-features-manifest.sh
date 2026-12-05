#!/usr/bin/env bash
# Merge many region entries into road-features-manifest.json in ONE upload — the race-safe half of the CI
# matrix (build-road-features.sh MANIFEST_MODE=emit drops one entry file per region; this folds them
# all in). Replace-by-id, so re-running a region updates it; regions not in this batch are preserved.
#
#   scripts/merge-road-features-manifest.sh <dir-of-entry-json-files>
#
# Each file in <dir> is one {id,name,url,sizeMb,bbox} object (any filename). Needs: gh (auth), jq.
set -euo pipefail

DIR="${1:?dir of *.json entry files}"
REPO="${VELA_REPO:-PimpinPumpkin/Vela}"
TAG="road-features"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
source "$(dirname "$0")/gh-retry.sh"

# Start from the live manifest, which keeps the regions not in this batch. Only a release that has
# no manifest yet starts from an empty list: a download that fails for any other reason fails the
# merge, or the upload below would publish this batch's rows alone.
ASSETS="$(gh_retry gh release view "$TAG" --repo "$REPO" --json assets -q '.assets[].name')"
if grep -qx 'road-features-manifest.json' <<<"$ASSETS"; then
  gh_retry gh release download "$TAG" --repo "$REPO" -p road-features-manifest.json -O "$WORK/manifest.json" --clobber
else
  echo '{"regions":[]}' > "$WORK/manifest.json"
fi

# collect this batch's entries into one array, then upsert each by id
jq -s '.' "$DIR"/*.json > "$WORK/batch.json"
COUNT=$(jq 'length' "$WORK/batch.json")
echo "→ merging $COUNT region entr$( [ "$COUNT" = 1 ] && echo y || echo ies ) into the manifest"

jq --slurpfile batch "$WORK/batch.json" '
  ($batch[0] | map(.id)) as $ids
  | .regions = ([.regions[] | select(.id as $i | $ids | index($i) | not)] + $batch[0])
  | .regions |= sort_by(.name)
' "$WORK/manifest.json" > "$WORK/road-features-manifest.json"

jq -r '.regions[] | "   \(.name)  \(.sizeKb) KB  \(.count) features"' "$WORK/road-features-manifest.json"
gh_retry gh release upload "$TAG" "$WORK/road-features-manifest.json" --clobber --repo "$REPO"
echo "✓ manifest now lists $(jq '.regions | length' "$WORK/road-features-manifest.json") regions"
