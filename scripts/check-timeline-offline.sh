#!/usr/bin/env bash
# The offline timeline never calls the network itself (SPEC 14, plan 4.6): naming a visit from
# places already on the phone must stay a pure on-device read, so nothing in
# core/src/main/java/app/vela/core/timeline/ may import the network layers, a geocoder client,
# or use an HTTP client. The one explicit online step (the lookup button on an unnamed visit)
# lives in the UI and goes through the normal map flow, which carries its own counting.
#
#   bash scripts/check-timeline-offline.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DIR="$ROOT/core/src/main/java/app/vela/core/timeline"
FAIL=0
# Imports from the network layers or any geocoder client (comments are not imports, so prose
# that names Google in a "never" sentence does not trip this).
if grep -rnE "^import .*(app\.vela\.(core\.net|web|core\.data\.google)|[Gg]eocod)" "$DIR" --include='*.kt'; then
  echo "FAIL: timeline/ imports a network layer or geocoder client" >&2; FAIL=1
fi
# An HTTP client used directly, whatever it was imported as.
if grep -rnE "HttpURLConnection|okhttp3|Cronet|WebView|HttpClient|Nominatim" "$DIR" --include='*.kt'; then
  echo "FAIL: timeline/ uses an HTTP client" >&2; FAIL=1
fi
[ "$FAIL" -eq 0 ] && echo "timeline offline checks passed"
exit "$FAIL"
