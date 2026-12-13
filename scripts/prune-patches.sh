#!/usr/bin/env bash
# Deletes a region's older archive patches from a data release: prune-patches.sh <tag> <prefix> [keep]
#   <prefix> is the region's archive name without ".pmtiles" (places-delaware, basemap-delaware);
#   its patches are named <prefix>.<fromRev>.vpatch. [keep] is the one just published, if any.
# The manifest only ever names the patch from the revision before the current one, so the older
# ones are never asked for. Left on the release, one more per region per bake filled the places
# release to GitHub's 1,000-asset limit (December 2026), and new regions could not upload. One
# request lists the release (its object carries every asset), and one more per patch deleted.
# PRUNE_DRY=1 prints what would go and deletes nothing.
set -euo pipefail
TAG="$1"; PREFIX="$2"; KEEP="${3:-}"
REPO="${GITHUB_REPOSITORY:?}"
source "$(dirname "$0")/gh-retry.sh"
LIST=$(gh_retry gh api "repos/$REPO/releases/tags/$TAG" --jq '.assets[] | "\(.id) \(.name)"')
n=0
while read -r ID NAME; do
  [ -n "$NAME" ] || continue
  case "$NAME" in
    "$PREFIX".*.vpatch)
      rest="${NAME#"$PREFIX".}"; rev="${rest%.vpatch}"
      # Only <prefix>.<digits>.vpatch: another region whose id starts with this one's is not touched.
      [[ "$rev" =~ ^[0-9]+$ ]] || continue
      [ "$NAME" = "$KEEP" ] && continue
      if [ -n "${PRUNE_DRY:-}" ]; then echo "would delete $NAME"; n=$((n + 1)); continue; fi
      gh_retry gh api -X DELETE "repos/$REPO/releases/assets/$ID" >/dev/null && n=$((n + 1))
      ;;
  esac
done <<<"$LIST"
echo "pruned $n older patch(es) for $PREFIX"
