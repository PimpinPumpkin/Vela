#!/usr/bin/env bash
# The map's live layer stack, checked against the declared draw order
# (app/src/main/java/app/vela/ui/map/MapLayerOrder.kt).
#
#   scripts/map-layer-order.sh [-s serial] [-p package] [--restart] <label> <out dir>
#   scripts/map-layer-order.sh --check <out dir>
#
# The first form writes the stack the map holds now to <out dir>/<label>.txt, one
# "index|id|type|visibility" line per layer, bottom to top. Put the map in the state to check
# first (browse, a route preview, a drive, another look). The app logs its stack under VelaLayers
# each time `debug.vela.tune.layerDump` changes (MapLayerDump). It reads the dial when it creates
# the map, so the first dump of a session restarts the app; --restart forces that.
#
# The second form runs MapLayerOrderTest over every dump in the folder and prints what it found:
# ids in no group, groups out of order, and which of those are known (KNOWN in the test).
#
# A dump holds layer ids only, but keep it with the session's other output, out of the repo.
set -euo pipefail
cd "$(dirname "$0")/.."

SERIAL="${ANDROID_SERIAL:-}"
PKG="app.vela"
RESTART=0
CHECK=0
ARGS=()
while [ $# -gt 0 ]; do
  case "$1" in
    -s) SERIAL="$2"; shift 2 ;;
    -p) PKG="$2"; shift 2 ;;
    --restart) RESTART=1; shift ;;
    --check) CHECK=1; shift ;;
    *) ARGS+=("$1"); shift ;;
  esac
done

if [ "$CHECK" = 1 ]; then
  DIR="$(cd "${ARGS[0]:?usage: --check <out dir>}" && pwd)"
  rm -f "$DIR/check.txt"
  ./gradlew -q :app:testDebugUnitTest --tests 'app.vela.ui.map.MapLayerOrderTest' -DvelaLayerDump="$DIR" >/dev/null 2>&1 || true
  if [ -f "$DIR/check.txt" ]; then cat "$DIR/check.txt"; else echo "no report: run the test by hand to see why"; exit 1; fi
  exit 0
fi

LABEL="${ARGS[0]:?usage: map-layer-order.sh [-s serial] [-p package] [--restart] <label> <out dir>}"
OUT="${ARGS[1]:?usage: map-layer-order.sh [-s serial] [-p package] [--restart] <label> <out dir>}"
case "$LABEL" in *[!A-Za-z0-9_.-]*) echo "label: letters, digits, . _ - only"; exit 1 ;; esac
mkdir -p "$OUT"
A=(adb)
[ -n "$SERIAL" ] && A=(adb -s "$SERIAL")

armed="$("${A[@]}" shell getprop debug.vela.tune.layerDump | tr -d '\r')"
if [ "$RESTART" = 1 ] || [ -z "$armed" ]; then
  "${A[@]}" shell setprop debug.vela.tune.layerDump armed
  "${A[@]}" shell am force-stop "$PKG"
  "${A[@]}" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
  echo "restarted $PKG with the dial armed; waiting for the map"
  sleep 12
fi

TAG_VALUE="$LABEL-$(date +%s)"
"${A[@]}" shell setprop debug.vela.tune.layerDump "$TAG_VALUE"
for _ in $(seq 1 20); do
  sleep 1
  if "${A[@]}" logcat -d -s VelaLayers:I 2>/dev/null | grep -q "end $TAG_VALUE"; then break; fi
done
"${A[@]}" logcat -d -s VelaLayers:I 2>/dev/null | tr -d '\r' | python3 -I -c '
import re, sys
value, out = sys.argv[1], sys.argv[2]
lines, on, look = [], False, "?"
for raw in sys.stdin:
    m = re.search(r"VelaLayers\s*:\s*(.*)$", raw)
    if not m:
        continue
    text = m.group(1)
    if text.startswith("begin " + value + " "):
        on, lines = True, []
        look = re.search(r"look=(\S+)", text).group(1)
    elif text == "end " + value:
        on = False
        break
    elif on:
        lines.append(text)
if not lines:
    sys.exit("no dump seen: is the app on the map, and is it a build with MapLayerDump?")
with open(out, "w") as f:
    f.write("# look=%s\n" % look)
    f.write("\n".join(lines) + "\n")
print("%s: %d layers, look %s" % (out, len(lines), look))
' "$TAG_VALUE" "$OUT/$LABEL.txt"
