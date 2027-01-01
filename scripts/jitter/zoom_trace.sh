#!/usr/bin/env bash
# One Perfetto trace of the map while it is pinched in and out over a fixture city, for zoom_frames.py.
#   scripts/jitter/zoom_trace.sh out.pb [app id] [lat,lon] [zoom]
# Three sweeps of two pinches each way, from [zoom] to about 4.7 levels closer and back, some 27
# seconds with the wait for the map. It restarts the app, because the map reads debug.vela.fps when
# it is made. The first run over a city also pays for its tiles: run it once to warm them, then
# alternate the builds or the dials being compared.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$1"; app="${2:-app.vela}"; at="${3:-37.7755,-122.4110}"; zoom="${4:-13}"
trap 'adb shell "setprop debug.vela.fps \"\"; setprop debug.vela.cam \"\""' EXIT
adb shell "am force-stop $app; setprop debug.vela.fps true; setprop debug.vela.cam ''"
adb shell "am start -W -p $app -a android.intent.action.VIEW -d 'geo:$at?z=16'" >/dev/null
sleep "${SETTLE:-6}"
adb shell input keyevent BACK # the place sheet, so the whole map is free
sleep 1
adb shell "setprop debug.vela.cam '0,$zoom'" # a link opens at a zoom of its own
sleep 3
sed -e "s/app\.vela/$app/" -e 's/duration_ms: .*/duration_ms: 12000/' "$here/perfetto.cfg" |
  adb shell 'cat | perfetto -c - --txt -o /data/misc/perfetto-traces/zoom.pb' >/dev/null 2>&1 &
sleep 1.5
"$here/../touch/two-finger.sh" 500 1150 300 1350 580 1250 900 1650 40 8 40 2 3 >/dev/null
wait
adb exec-out cat /data/misc/perfetto-traces/zoom.pb > "$out"
adb shell rm /data/misc/perfetto-traces/zoom.pb
