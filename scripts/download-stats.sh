#!/usr/bin/env bash
# Snapshot what GitHub will tell us about reach, before it expires.
#
#   scripts/download-stats.sh [out-dir]        (default: docs/stats)
#
# There is no such thing as a unique downloader in GitHub's API - release assets carry a counter
# and nothing else. What there IS, and what disappears for good if nobody writes it down:
#
#   * a release's download counter, which goes with the release if it is ever deleted. The
#     in-app updater and Obtainium each pull an APK once per device per release, so the newest
#     stable's counter is the closest thing to a floor on active installs. Nightlies live in
#     their own repository (NIGHTLY_REPO) and are read from there.
#   * the traffic API, which is a ROLLING 14 DAYS. Miss a fortnight and that fortnight is gone.
#   * which REGIONS people download, per asset, across the data catalogs. Aggregate, anonymous,
#     and the only signal there is about where Vela is actually used - it decides which bakes are
#     worth the runner time.
#
# Nothing here is telemetry: every number is a byproduct of hosting files, GitHub counts it whether
# we look or not, and none of it is attributable to a person.
#
# TWO TRAPS in reading the output, both of which make a number look smaller than the truth:
#   * REPLACING AN ASSET RESETS ITS COUNTER. Every re-bake does that, so a data release's figure is
#     "since this file was last rebuilt", never a total. The nightly places bake resets a seventh of
#     that catalog every night; the canary APK resets on every push, which is why canary is skipped
#     entirely rather than recorded as a suspiciously small number.
#   * The F-Droid channel is served from GitHub Pages, which publishes no counters at all. Those
#     installs are invisible here and always will be.
set -euo pipefail

REPO="${REPO:-PimpinPumpkin/Vela}"
# Nightlies are published there and kept, every one (SPEC 15). The canary repository is skipped
# for the reason below.
NIGHTLY_REPO="${NIGHTLY_REPO:-${REPO%%/*}/vela-nightly}"
OUT="${1:-docs/stats}"
DAY="$(date -u +%Y-%m-%d)"
mkdir -p "$OUT"

api() { gh api -H "Accept: application/vnd.github+json" "$@"; }

# Every release, paginated - the catalog releases push this past 400 and an unpaginated list
# silently truncates (it has cost this project a wrong damage report before). Thirty a page and
# retried: a page of 100 is 25 MB and takes 9 s, at the edge of GitHub's 10 s limit.
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/gh-retry.sh"
gh_retry api --paginate "repos/$REPO/releases?per_page=30" \
  -q '.[] | {tag: .tag_name, pre: .prerelease, at: .published_at,
             assets: [.assets[] | {name: .name, dl: .download_count}]} | @json' > /tmp/vela-rel.jsonl
# The nightly repository holds app releases only, marked "nightly" below. Before its first
# nightly it answers an empty list; a failure there leaves the nightlies out of this week's rows.
if ! gh_retry api --paginate "repos/$NIGHTLY_REPO/releases?per_page=30" \
    -q '.[] | {tag: .tag_name, nightly: true, at: .published_at,
               assets: [.assets[] | {name: .name, dl: .download_count}]} | @json' >> /tmp/vela-rel.jsonl; then
  echo "::warning::Could not list the releases of $NIGHTLY_REPO; its nightlies are not in this snapshot."
fi

python3 - "$OUT" "$DAY" <<'PY'
import csv, json, os, sys

out, day = sys.argv[1], sys.argv[2]
rows = [json.loads(l) for l in open('/tmp/vela-rel.jsonl')]

def append(path, header, lines):
    """Append today's rows, replacing any this day already wrote - a re-run (a retry, a manual
    dispatch beside the cron) must not double-count the day."""
    kept = []
    if os.path.exists(path):
        with open(path, newline='') as f:
            rows = list(csv.reader(f))
        kept = [r for r in rows[1:] if r and r[0] != day]
    with open(path, 'w', newline='') as f:
        w = csv.writer(f)
        w.writerow(header)
        w.writerows(kept)
        w.writerows(lines)

# 1. APP releases, one row per asset. `v0.*` is the app line; everything else is file hosting.
# A stable and the nightly it was promoted from share a tag and have separate counters.
app = []
for r in rows:
    if not r['tag'].startswith('v0.'):
        continue
    channel = 'nightly' if r.get('nightly') else 'prerelease' if r['pre'] else 'stable'
    for a in r['assets']:
        app.append([day, r['tag'], channel, r['at'][:10], a['name'], a['dl']])
app.sort(key=lambda x: x[1])
append(os.path.join(out, 'downloads.csv'),
       ['snapshot', 'tag', 'channel', 'published', 'asset', 'downloads'], app)

# 2. DATA releases, one row each. Per asset would be 2,000 rows a week; the total is the trend.
# The overlays that MapLibre range-reads (places, buildings, addresses, maxspeed) count a read as
# a download, so their totals measure map panning, not installs - marked so nobody reads them as
# people.
STREAMED = {'places-overlays', 'building-overlays', 'address-overlays', 'maxspeed-overlays'}
# Fetched by CI at build time, never by a phone. Counting these as reach would be counting our
# own runners.
CI = {'tts-runtime', 'obf-runtime', 'obf-tools'}
data = []
for r in rows:
    if r['tag'].startswith('v0.') or r['tag'] == 'canary':
        continue
    total = sum(a['dl'] for a in r['assets'])
    kind = 'ci' if r['tag'] in CI else 'streamed' if r['tag'] in STREAMED else 'downloaded'
    data.append([day, r['tag'], len(r['assets']), total, kind])
data.sort(key=lambda x: x[1])
append(os.path.join(out, 'data-releases.csv'),
       ['snapshot', 'tag', 'assets', 'downloads', 'kind'], data)

# 3. WHERE, current picture only (overwritten). Per-region counters for the catalogs a phone
# downloads WHOLE, so the numbers mean installs rather than tile reads.
WHERE = ('obf-regions', 'poi-packs', 'basemap-tiles', 'road-features')
where = []
for r in rows:
    if r['tag'] not in WHERE:
        continue
    for a in r['assets']:
        if a['dl'] > 0 and not a['name'].endswith('.json'):
            where.append([r['tag'], a['name'], a['dl']])
where.sort(key=lambda x: -x[2])
with open(os.path.join(out, 'regions.csv'), 'w', newline='') as f:
    w = csv.writer(f)
    w.writerow(['snapshot', 'tag', 'asset', 'downloads'])
    for row in where:
        w.writerow([day] + row)
print(f"app rows {len(app)}, data rows {len(data)}, region rows {len(where)}")
PY

# 4. Traffic and the repo counters. The traffic endpoints need a token with Administration: read,
# which the workflow's GITHUB_TOKEN never has, so in CI they answer 403 and are recorded as blanks
# rather than failing the snapshot. The fallback must REPLACE the capture: `gh api` prints the
# 403's JSON body on stdout, and `$(... || echo ",")` kept that body and appended the comma
# (2026-09-21 and 09-28 rows held raw error JSON until this was fixed).
views=$(api "repos/$REPO/traffic/views" -q '"\(.count),\(.uniques)"' 2>/dev/null) || views=","
clones=$(api "repos/$REPO/traffic/clones" -q '"\(.count),\(.uniques)"' 2>/dev/null) || clones=","
repo=$(api "repos/$REPO" -q '"\(.stargazers_count),\(.forks_count),\(.open_issues_count)"')
TRAFFIC="$OUT/traffic.csv"
[ -f "$TRAFFIC" ] || echo "snapshot,views,unique_views,clones,unique_clones,stars,forks,open_issues" > "$TRAFFIC"
grep -v "^$DAY," "$TRAFFIC" > "$TRAFFIC.tmp" && mv "$TRAFFIC.tmp" "$TRAFFIC"
echo "$DAY,$views,$clones,$repo" >> "$TRAFFIC"

# 5. Where the visitors came from, also a rolling 14 days.
REFS="$OUT/referrers.csv"
[ -f "$REFS" ] || echo "snapshot,referrer,views,unique_views" > "$REFS"
grep -v "^$DAY," "$REFS" > "$REFS.tmp" && mv "$REFS.tmp" "$REFS"
# Same trap as above: append only on success, or the 403 body lands in the file.
if refs=$(api "repos/$REPO/traffic/popular/referrers" -q ".[] | \"$DAY,\(.referrer),\(.count),\(.uniques)\"" 2>/dev/null); then
  [ -n "$refs" ] && printf '%s\n' "$refs" >> "$REFS"
fi

echo "wrote $OUT"
