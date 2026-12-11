#!/usr/bin/env bash
# Docs go in the same commit (CLAUDE.md), checked instead of remembered.
#
#   scripts/check-docs.sh [<git range>]          default: origin/main..HEAD
#   scripts/check-docs.sh --warn [<git range>]   report the misses and exit 0 (contributor pull requests)
#   scripts/check-docs.sh --new-only [<range>]   only commits on no branch of origin yet (the pre-push
#                                                hook: a branch with canary merged in is not held to
#                                                commits canary already has)
#
# A commit that changes app or core code also changes a doc: SPEC.md, FEATURES.md, README.md,
# ROADMAP.md, PRIVACY.md, or a Markdown file under docs/ (the book, the roadmap history, the user
# guides).
#
# Not counted as code: tests, translations (res/values-<language>/), files a tool or a bake writes
# (the region boundaries, the camera and toll files, the pronunciation dictionary, the icon table
# from gen-symbols.py, anything under generated/), and lines that are blank or only a comment.
# Skipped: merges, and commits whose subject starts with "Docs:".
#
# A commit that changes code and nothing a reader of the docs could notice says so in its body,
# on a line of its own:
#
#   Docs: none (<why>)
#
# such as "Docs: none (refactor)", "Docs: none (log line)" or "Docs: none (crash fix; the docs
# already describe this)". A contributor's commit whose docs come in the commit after it says
# "Docs: none (follow-up in the next commit)".
set -euo pipefail
WARN=0
NEW_ONLY=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    --warn) WARN=1; shift ;;
    --new-only) NEW_ONLY=1; shift ;;
    *) break ;;
  esac
done
RANGE="${1:-origin/main..HEAD}"

CODE='^(app|core)/src/main/'
NOT_CODE='^app/src/main/res/values-[a-z]{2,3}(-r[A-Z]{2})?/|^app/src/main/assets/(region_polys\.json|flock_cameras|tolls|pronunciation/|licenses/|fonts/)|/ui/icons/Sym\.kt$|/generated/'
DOCS='^(SPEC|FEATURES|README|ROADMAP|PRIVACY)\.md$|^docs/.*\.md$'
ESCAPE='^Docs: none \(.+\)'

code_files() { git diff-tree --no-commit-id --name-only -r --root "$1" | grep -E "$CODE" | grep -vE "$NOT_CODE" || true; }
# The code lines a commit adds or removes, less blank lines and whole-line comments. Empty for a
# comment sweep, which needs no doc.
code_lines() {
  local files=()
  while IFS= read -r f; do [ -n "$f" ] && files+=("$f"); done < <(code_files "$1")
  [ "${#files[@]}" -eq 0 ] && return 0
  git show --format= -U0 "$1" -- "${files[@]}" | grep -E '^[+-]' | grep -vE '^(\+\+\+|---)( |$)' \
    | sed 's/^[+-]//' | grep -vE '^[[:space:]]*(//|/\*|\*|<!--|-->|$)' || true
}

FAILED=()
CHECKED=0
while read -r sha; do
  [ -z "$sha" ] && continue
  case "$(git log -1 --format=%s "$sha")" in Docs:*) continue ;; esac
  [ -z "$(code_lines "$sha")" ] && continue
  CHECKED=$((CHECKED + 1))
  git diff-tree --no-commit-id --name-only -r --root "$sha" | grep -qE "$DOCS" && continue
  git log -1 --format=%b "$sha" | grep -qE "$ESCAPE" && continue
  FAILED+=("$sha")
done < <(if [ "$NEW_ONLY" -eq 1 ]; then git rev-list --no-merges --reverse "$RANGE" --not --remotes=origin; else git rev-list --no-merges --reverse "$RANGE"; fi 2>/dev/null || true)

if [ "${#FAILED[@]}" -eq 0 ]; then
  echo "docs check passed ($CHECKED code commits in $RANGE)"
  exit 0
fi

level="FAIL"; [ "$WARN" -eq 1 ] && level="WARN"
echo "$level: ${#FAILED[@]} of $CHECKED code commits in $RANGE change code and no doc:" >&2
for sha in "${FAILED[@]}"; do
  line="$(git log -1 --format='%h %s' "$sha")"
  if [ "$WARN" -eq 1 ] && [ -n "${GITHUB_ACTIONS:-}" ]; then
    echo "::warning::$line: changes app or core code with no doc in the same commit (CLAUDE.md, Docs go in the same commit)"
  fi
  echo "  $line" >&2
  echo "      $(code_files "$sha" | head -3 | tr '\n' ' ')" >&2
done
cat >&2 <<'EOF'

For each commit above, either:
  - put the doc change in that commit: the SPEC section, the book chapter, FEATURES.md or
    ROADMAP.md it touches. For the newest commit: edit the docs, git add, git commit --amend.
    For an older one: git rebase -i <sha>~1, mark it "edit", then the same.
  - or, if nothing a reader of the docs could notice changed, say so on a line of its own in the
    commit body: "Docs: none (refactor)". git commit --amend, or "reword" in git rebase -i.
EOF
[ "$WARN" -eq 1 ] && exit 0
exit 1
