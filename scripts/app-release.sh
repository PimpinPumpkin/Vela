#!/usr/bin/env bash
# Publishes the app's builds (SPEC 15, Channels). Nightlies go to their own repository, one release
# each and every one kept; the canary build goes to another, one release updated in place; a stable
# is a nightly published again in this repository. A release made in this repository is an item in
# the GitHub feed of everyone who follows it, so only stables are made here.
#
#   app-release.sh [--dry-run] last-nightly
#       The newest nightly as "<tag> TAB <commit>", the commit in this repository it was built from.
#       Prints nothing when the nightly repository has no release yet.
#   app-release.sh [--dry-run] nightly <version> <commit> <notes file> <apk>...
#       Publishes nightly v<version> to the nightly repository and marks it Latest there.
#   app-release.sh [--dry-run] canary <versionName> <commit> <notes file> <apk>...
#       Updates the one `canary` release in the canary repository in place, or makes it.
#   app-release.sh [--dry-run] promote
#       Publishes the newest nightly as the stable here, with WANT_TAG and WHATS_NEW as in
#       promote-stable.yml. Run from a full clone of this repository: the notes come from git.
#   app-release.sh nightly-repo
#       The nightly repository's name.
#
# The tags in the two release repositories point at their own commits, so each release's notes end
# with a line `commit: <40 hex>` naming the commit here. The in-app updater, the nightly cut and the
# promotion read that line. An empty release repository gets a README as its first commit, since a
# release needs a commit to tag.
#
# Environment:
#   MAIN_REPO             this repository (default $GITHUB_REPOSITORY)
#   NIGHTLY_REPO          default <owner>/vela-nightly, the owner of MAIN_REPO
#   CANARY_REPO           default <owner>/vela-canary
#   RELEASE_REPOS_TOKEN   for the two release repositories (Contents read and write on them only).
#                         Unset, gh's own token answers, which can read them since they are public.
#   GH_TOKEN              for MAIN_REPO (the workflow token)
#   WANT_TAG, WHATS_NEW   promote only, as in promote-stable.yml
# --dry-run (or APP_RELEASE_DRY_RUN=1) makes every read and prints every write instead of making it.
# Every GitHub call goes through scripts/gh-retry.sh.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/gh-retry.sh
source "$here/gh-retry.sh"

DRY="${APP_RELEASE_DRY_RUN:-0}"
if [ "${1:-}" = "--dry-run" ]; then DRY=1; shift; fi
MAIN_REPO="${MAIN_REPO:-${GITHUB_REPOSITORY:?no repository: set MAIN_REPO or GITHUB_REPOSITORY}}"
OWNER="${MAIN_REPO%%/*}"
NIGHTLY_REPO="${NIGHTLY_REPO:-$OWNER/vela-nightly}"
CANARY_REPO="${CANARY_REPO:-$OWNER/vela-canary}"
SERVER="${GITHUB_SERVER_URL:-https://github.com}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

die() { echo "::error::$*" >&2; exit 1; }

# gh against one of the two release repositories.
rgh() {
  if [ -n "${RELEASE_REPOS_TOKEN:-}" ]; then GH_TOKEN="$RELEASE_REPOS_TOKEN" gh "$@"; else gh "$@"; fi
}

# A write: made, or printed under --dry-run.
w() {
  if [ "$DRY" = 1 ]; then
    { printf 'dry run:'; printf ' %q' "$@"; echo; } >&2
    return 0
  fi
  "$@"
}

said() { if [ "$DRY" = 1 ]; then echo "Dry run, nothing written. $*"; else echo "$*"; fi; }

# The commit a release's notes name, read from stdin.
commit_line() { tr -d '\r' | sed -n 's/^commit:[[:space:]]*\([0-9a-f]\{40\}\)[[:space:]]*$/\1/p' | sed -n 1p; }

readme() {
  local kind="$1" main="$SERVER/$MAIN_REPO"
  if [ "$kind" = nightly ]; then
    cat <<EOF
# Vela Maps nightly builds

Every nightly build of [Vela Maps]($main), one release each, kept for good. A nightly is cut
once a day when \`main\` has moved. The weekly stable is published in [$MAIN_REPO]($main/releases/latest).

Each release's notes end with \`commit: <sha>\`, the commit in $MAIN_REPO the build came from. The
tags here all point at this repository's own first commit.

Nothing is built here. The builds are made by \`ci.yml\` in $MAIN_REPO and published with its
\`RELEASE_REPOS_TOKEN\`. Issues and questions go to [$MAIN_REPO]($main/issues).

Install, the signing certificate and the update channels: [Install]($main#install).
EOF
  else
    cat <<EOF
# Vela Maps canary build

The canary build of [Vela Maps]($main): one release, \`canary\`, replaced in place on every push to
the \`canary\` branch of $MAIN_REPO. It is the newest work and can break at any time. The weekly
stable is published in [$MAIN_REPO]($main/releases/latest).

The release notes carry \`versionName:\`, \`versionCode:\` and \`commit:\` lines, the last naming the
commit in $MAIN_REPO the build came from.

Nothing is built here. The builds are made by \`ci.yml\` in $MAIN_REPO and published with its
\`RELEASE_REPOS_TOKEN\`. Issues and questions go to [$MAIN_REPO]($main/issues).

Install, the signing certificate and the update channels: [Install]($main#install).
EOF
  fi
}

# The commit a release repository's releases are tagged on. An empty repository answers HTTP 409
# ("Git Repository is empty"), and gets the README as its first commit.
head_commit() {
  local repo="$1" kind="$2" sha
  if sha="$(rgh api "repos/$repo/commits?per_page=1" --jq '.[0].sha' 2>"$TMP/head.err")"; then
    [[ "$sha" =~ ^[0-9a-f]{40}$ ]] || { echo "unreadable head commit of $repo: $sha" >&2; return 1; }
    echo "$sha"; return 0
  fi
  if ! grep -qi "empty" "$TMP/head.err"; then cat "$TMP/head.err" >&2; return 1; fi
  readme "$kind" > "$TMP/README.md"
  if [ "$DRY" = 1 ]; then
    w rgh api -X PUT "repos/$repo/contents/README.md" -f message="Add the README" -f content="<README.md, base64>"
    printf '%040d\n' 0
    return 0
  fi
  rgh api -X PUT "repos/$repo/contents/README.md" -f message="Add the README" \
    -f content="$(base64 < "$TMP/README.md" | tr -d '\n')" --jq '.commit.sha'
}

# The latest release in the nightly repository as "<tag> TAB <commit>", or nothing when it has none.
latest_nightly() {
  local out tag
  if ! out="$(rgh api "repos/$NIGHTLY_REPO/releases/latest" --jq '.tag_name, .body' 2>"$TMP/latest.err")"; then
    if grep -q "HTTP 404" "$TMP/latest.err"; then return 0; fi
    cat "$TMP/latest.err" >&2; return 1
  fi
  tag="$(printf '%s\n' "$out" | sed -n 1p)"
  [[ "$tag" =~ ^v0\.[0-9]+\.[0-9]+$ ]] || { echo "the latest release in $NIGHTLY_REPO is $tag, not a nightly" >&2; return 1; }
  printf '%s\t%s\n' "$tag" "$(printf '%s\n' "$out" | sed 1d | commit_line)"
}

check_commit() { [[ "$1" =~ ^[0-9a-f]{40}$ ]] || die "not a full commit: $1"; }
check_files() { local f; for f in "$@"; do [ -f "$f" ] || die "no such file: $f"; done; }

cmd_nightly() {
  [ "$#" -ge 4 ] || die "usage: app-release.sh nightly <version> <commit> <notes file> <apk>..."
  VER="$1" COMMIT="$2" NOTES_FILE="$3"; shift 3
  APKS=("$@")
  check_commit "$COMMIT"; check_files "$NOTES_FILE" "${APKS[@]}"
  TAG="v$VER"
  [[ "$TAG" =~ ^v0\.[0-9]+\.[1-9][0-9]*$ ]] || die "not a nightly version: $VER"
  BODY="$(cat "$NOTES_FILE")"$'\n\n'"commit: $COMMIT"
  TARGET="$(gh_retry head_commit "$NIGHTLY_REPO" nightly)"
  publish_nightly() {
    # A try refused half way (release made, an upload refused) is cleared before the next.
    w rgh release delete "$TAG" --repo "$NIGHTLY_REPO" --yes --cleanup-tag 2>/dev/null || true
    w rgh release create "$TAG" --repo "$NIGHTLY_REPO" --target "$TARGET" \
      --title "Vela $VER nightly" --notes "$BODY" --latest "${APKS[@]}"
  }
  gh_retry publish_nightly
  said "Published nightly $TAG to $NIGHTLY_REPO, built from ${COMMIT:0:9}."
}

cmd_canary() {
  [ "$#" -ge 4 ] || die "usage: app-release.sh canary <versionName> <commit> <notes file> <apk>..."
  NAME="$1" COMMIT="$2" NOTES_FILE="$3"; shift 3
  APKS=("$@")
  check_commit "$COMMIT"; check_files "$NOTES_FILE" "${APKS[@]}"
  BODY="$(cat "$NOTES_FILE")"$'\n\n'"commit: $COMMIT"
  TARGET="$(gh_retry head_commit "$CANARY_REPO" canary)"
  # Delete and create: used when there is no release, or GitHub made a draft of it.
  recreate_canary() {
    w rgh release delete canary --repo "$CANARY_REPO" --yes --cleanup-tag 2>/dev/null || true
    w rgh release create canary --repo "$CANARY_REPO" --target "$TARGET" \
      --title "Vela $NAME" --notes "$BODY" --latest "${APKS[@]}"
  }
  # In place, in the order that keeps a phone from reading the new version lines over the old APK:
  # the files (each `--clobber` file is gone for the seconds its replacement uploads), a file this
  # build does not make (ABI_SPLITS switched) removed, then one edit for the title and the notes.
  # gh_retry runs this inside a condition, where `set -e` does not apply: every step returns on
  # failure, and each repeats safely.
  publish_canary() {
    local view name f keep
    if ! view="$(rgh release view canary --repo "$CANARY_REPO" --json isDraft,assets \
        --jq '.isDraft, .assets[].name' 2>"$TMP/canary.err")"; then
      if grep -q "release not found" "$TMP/canary.err"; then recreate_canary; return; fi
      cat "$TMP/canary.err" >&2; return 1
    fi
    if [ "$(printf '%s\n' "$view" | sed -n 1p)" != "false" ]; then recreate_canary; return; fi
    w rgh release upload canary --repo "$CANARY_REPO" "${APKS[@]}" --clobber || return 1
    while IFS= read -r name; do
      [ -n "$name" ] || continue
      keep=0
      for f in "${APKS[@]}"; do [ "$name" = "$(basename "$f")" ] && keep=1; done
      [ "$keep" = 1 ] || w rgh release delete-asset canary "$name" --repo "$CANARY_REPO" --yes || return 1
    done < <(printf '%s\n' "$view" | sed 1d)
    w rgh release edit canary --repo "$CANARY_REPO" --title "Vela $NAME" --notes "$BODY" || return 1
  }
  gh_retry publish_canary
  said "Published canary $NAME to $CANARY_REPO, built from ${COMMIT:0:9}."
}

cmd_promote() {
  runof() { echo "${1##*.}"; }
  local apps new_line new_tag new_sha old_nightly stable nightly from sha ver log compare since notes f
  # The newest stable here and the newest nightly cut here before the move, from the light listing
  # (scripts/app-releases.sh): the REST listing carries every asset of every release and times out.
  # App releases only (v0.*): the repository also hosts data releases.
  apps="$(bash "$here/app-releases.sh" "$MAIN_REPO")"
  stable="$(awk -F'\t' '$2 == "false" && $1 ~ /^v0[.][0-9]+[.][0-9]+$/ { print $1; exit }' <<<"$apps")"
  old_nightly="$(awk -F'\t' '$2 == "true" && $1 ~ /^v0[.][0-9]+[.][0-9]+$/ { print $1; exit }' <<<"$apps")"
  new_line="$(gh_retry latest_nightly)"
  new_tag="$(printf '%s\n' "$new_line" | cut -f1)"
  new_sha="$(printf '%s\n' "$new_line" | cut -s -f2)"
  # The higher run of the two. A nightly here is promoted in place, as before the move.
  if [ -n "$new_tag" ] && { [ -z "$old_nightly" ] || [ "$(runof "$new_tag")" -gt "$(runof "$old_nightly")" ]; }; then
    nightly="$new_tag"; from="$NIGHTLY_REPO"; sha="$new_sha"
  else
    nightly="$old_nightly"; from="$MAIN_REPO"; sha=""
  fi
  if [ -n "${WANT_TAG:-}" ] && [ "$nightly" != "$WANT_TAG" ]; then
    if [ "$stable" = "$WANT_TAG" ]; then echo "$WANT_TAG is already the stable."; return 0; fi
    die "The newest nightly is ${nightly:-none}, not the $WANT_TAG this promotion was asked for."
  fi
  if [ -z "$nightly" ]; then echo "No nightly to promote."; return 0; fi
  if [ -n "$stable" ] && [ "$(runof "$nightly")" -le "$(runof "$stable")" ]; then
    echo "Newest nightly $nightly is not newer than stable $stable. Nothing to do."; return 0
  fi
  ver="${nightly#v}"
  local end="$nightly"
  if [ "$from" = "$NIGHTLY_REPO" ]; then
    [ -n "$sha" ] || die "$nightly in $NIGHTLY_REPO names no commit (a 'commit: <sha>' line in its notes)."
    git cat-file -e "${sha}^{commit}" 2>/dev/null || die "$nightly was built from ${sha:0:9}, which this clone of $MAIN_REPO does not have."
    end="$sha"
  fi
  # The notes cover the whole span since the previous stable.
  if [ -n "$stable" ]; then
    log="$(bash "$here/changelog.sh" "${stable}..${end}")"
    compare="**Full changelog:** $SERVER/$MAIN_REPO/compare/${stable}...${nightly}"
  else
    log="$(bash "$here/changelog.sh" -n 30 "$end")"
    compare=""
  fi
  [ -z "$log" ] && log="- Maintenance and internal changes"
  if [ -n "${WHATS_NEW:-}" ]; then
    since="Everything since ${stable#v}"
    [ -n "$stable" ] || since="Everything in this release"
    notes="$(printf 'What'\''s new in %s\n\n%s\n\n%s\n\n%s\n\n%s\n' "$ver" "$WHATS_NEW" "$since" "$log" "$compare")"
  else
    notes="$(printf 'What'\''s changed in %s\n\n%s\n\n%s\n' "$ver" "$log" "$compare")"
  fi
  if [ "$from" = "$MAIN_REPO" ]; then
    # Cut here before the move: same tag, same files, the prerelease flag flipped.
    gh_retry w gh release edit "$nightly" --repo "$MAIN_REPO" \
      --title "Vela $ver" --prerelease=false --latest --notes "$notes"
    said "Promoted $nightly to stable."
    return 0
  fi
  # From the nightly repository: the same files, published here as a new release on the commit
  # they were built from. The files are byte for byte the nightly's, so their attestation holds.
  mkdir -p "$TMP/apks"
  gh_retry rgh release download "$nightly" --repo "$NIGHTLY_REPO" -p '*.apk' -D "$TMP/apks" --clobber
  PROMOTE_APKS=()
  while IFS= read -r f; do PROMOTE_APKS+=("$f"); done < <(find "$TMP/apks" -name '*.apk' | sort)
  [ "${#PROMOTE_APKS[@]}" -gt 0 ] || die "$nightly in $NIGHTLY_REPO has no APK."
  publish_stable() {
    if gh release view "$nightly" --repo "$MAIN_REPO" --json isDraft --jq .isDraft >/dev/null 2>"$TMP/stable.err"; then
      # An earlier try of this run got as far as making it.
      w gh release upload "$nightly" --repo "$MAIN_REPO" "${PROMOTE_APKS[@]}" --clobber || return 1
      w gh release edit "$nightly" --repo "$MAIN_REPO" --title "Vela $ver" --notes "$notes" \
        --draft=false --prerelease=false --latest || return 1
      return 0
    fi
    if ! grep -q "release not found" "$TMP/stable.err"; then cat "$TMP/stable.err" >&2; return 1; fi
    w gh release create "$nightly" --repo "$MAIN_REPO" --target "$sha" --title "Vela $ver" \
      --notes "$notes" --latest "${PROMOTE_APKS[@]}"
  }
  gh_retry publish_stable
  said "Promoted $nightly from $NIGHTLY_REPO to stable, built from ${sha:0:9}."
}

case "${1:-}" in
  last-nightly) shift; gh_retry latest_nightly ;;
  nightly) shift; cmd_nightly "$@" ;;
  canary) shift; cmd_canary "$@" ;;
  promote) shift; cmd_promote "$@" ;;
  nightly-repo) echo "$NIGHTLY_REPO" ;;
  *) sed -n '2,18p' "${BASH_SOURCE[0]}" >&2; exit 2 ;;
esac
