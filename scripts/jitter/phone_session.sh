#!/usr/bin/env bash
# Compares how two builds of Vela zoom on a phone, in turns, over San Francisco with Traffic on.
#   scripts/jitter/phone_session.sh <serial> <old.apk> <old id> <new.apk> <new id> <out folder>
# Both are test copies with app ids of their own, built with `-PappId=`. The script installs them,
# touches the screen only while one of them is in front, and touches no other app. However it ends,
# it removes the copies, its files and its debug properties. About 9 minutes. Leaves in the folder:
# a trace of each run for zoom_frames.py (RUNS, as <name>:<old or new>:<gestureFps>:<gestureBoostMs>,
# by default old, new and new with those dials at 0, twice each and mirrored, so a phone that heats
# up counts against both), a simpleperf profile of the new build when
# SIMPLEPERF names the phone's binary and the build is profileable by shell, and pictures of each.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
export ANDROID_SERIAL="${1:?serial}"; OLD_APK="${2:?old apk}"; OLD="${3:?old id}"; NEW_APK="${4:?new apk}"; NEW="${5:?new id}"; O="${6:?out}"; mkdir -p "$O"
AT=37.7755,-122.4110; T0=$(date +%s)
say(){ printf '%4ss  %s\n' $(( $(date +%s) - T0 )) "$*" | tee -a "$O/session.log"; }
# Read whole before it is searched: with pipefail, a grep that stops at its match fails the pipe.
here_is(){ local all; all=$(adb shell pm list packages | tr -d '\r'); case $'\n'"$all"$'\n' in *$'\n'"package:$1"$'\n'*) return 0;; esac; return 1; }
for p in $OLD $NEW; do here_is "$p" && { say "$p is already installed, stopping"; exit 1; }; done
vf0=$(adb shell getprop debug.vela.fps | tr -d '\r'); vc0=$(adb shell getprop debug.vela.cam | tr -d '\r'); fps0=$(adb shell getprop debug.vela.tune.gestureFps | tr -d '\r'); boost0=$(adb shell getprop debug.vela.tune.gestureBoostMs | tr -d '\r')
clean(){
  adb shell "setprop debug.vela.tune.gestureFps '$fps0'; setprop debug.vela.tune.gestureBoostMs '$boost0'; setprop debug.vela.fps '$vf0'; setprop debug.vela.cam '$vc0'"
  local p n=0; for p in $OLD $NEW; do here_is "$p" && adb uninstall "$p" >/dev/null; here_is "$p" && n=$((n + 1)); done
  adb shell "rm -f /data/local/tmp/vela-two-finger.dex /data/local/tmp/vk-simpleperf /data/local/tmp/vk-perf.data /data/misc/perfetto-traces/vk-zoom.pb /data/local/tmp/vk-ui.xml"
  say "clean: $n test copies left"
}
trap clean EXIT; trap 'exit 1' INT TERM
heat(){ adb shell "dumpsys thermalservice | grep -m1 'Thermal Status'; dumpsys battery | grep temperature; cat /sys/devices/system/cpu/cpufreq/policy*/scaling_max_freq 2>/dev/null | sort -n | uniq | sed 's/^/max /'" | tr -d '\r' | tr '\n' ' '; }
ui(){ adb shell "uiautomator dump /data/local/tmp/vk-ui.xml" >/dev/null 2>&1; adb shell cat /data/local/tmp/vk-ui.xml; }
at(){ ui | grep -oE "(text|content-desc)=\"$1\"[^>]*bounds=\"[^\"]*\"" | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]' | sed -n 1p | tr -c '0-9\n' ' ' | awk '{print int(($1+$3)/2), int(($2+$4)/2)}'; }
APP=
# Nothing is touched unless the test copy is the app in front.
front(){ local top; top=$(adb shell dumpsys activity activities | grep -i topResumedActivity); case "$top" in *" $APP/"*) ;; *) false;; esac || { say "$APP is not in front, stopping"; exit 1; }; }
tap(){ local p; p=$(at "$1"); [ -n "$p" ] || return 1; front; adb shell input tap $p; }
back(){ front; adb shell input keyevent BACK; }
# The welcome pages and the place sheet, by reading the screen, until the map is free.
ready(){
  local i s; for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14; do
    s=$(ui)
    case "$s" in
      *'"Get started"'*) tap "Get started";;
      *'"Not now"'*) tap "Not now";;
      *'"Continue"'*) tap Continue;;
      *'"Skip notifications?"'*) tap Skip;;
      *'"Use system voice"'*) tap "Use system voice";;
      *'"Use Google?"'*|*'"Use Google"'*) front; adb shell input swipe $(px 540 1800) $(px 540 700) 200;;
      *'"Copy address"'*|*'"Directions"'*) back;;
      *'"Layers"'*) return 0;;
    esac; sleep 1
  done; front; adb exec-out screencap -p > "$O/stuck.png"; say "the map did not come free"; exit 1
}
size=$(adb shell wm size | tr -d '\r' | tail -n 1 | grep -oE '[0-9]+x[0-9]+'); W=${size%x*}; H=${size#*x}
px(){ echo $(( $1 * W / 1080 )) $(( $2 * H / 2400 )); }
pinch(){ front; "$here/../touch/two-finger.sh" $(px 500 1150) $(px 300 1350) $(px 580 1250) $(px 900 1650) 40 8 40 2 3 >/dev/null; }
open(){ # app zoom
  APP=$1; adb shell "input keyevent WAKEUP; am force-stop $1" # the key keeps a short screen timeout away
  adb shell "setprop debug.vela.fps true; setprop debug.vela.cam ''"
  adb shell "am start -W -p $1 -a android.intent.action.VIEW -d 'geo:$AT?z=16'" >/dev/null; sleep "${3:-6}"
  ready
  # A link opens at its own zoom, so the map is sent to the wanted one after it.
  adb shell "setprop debug.vela.cam '0,$2'"; sleep 3
}
zooms(){ adb logcat -d --pid="$(adb shell pidof "$APP" | tr -d '\r')" -s VelaFps 2>/dev/null | grep -oE 'z=[0-9.,]+-[0-9.,]+' | tr -d 'z=' | tr -- '-,' '\n.'; }
# Each thread's processor time, and how long each group of cores ran at each clock, for zoom_frames.py.
counters(){ adb shell "p=\$(pidof $APP); for t in /proc/\$p/task/*; do read a b x < \$t/schedstat; read c < \$t/comm; echo \"\${t##*/} \$a \$b \$c\"; done 2>/dev/null; echo \"up \$(cut -d' ' -f1 /proc/uptime) \$p\"; for k in /sys/devices/system/cpu/cpufreq/policy*; do sed \"s/^/clock \${k##*policy} /\" \$k/stats/time_in_state; done 2>/dev/null"; }
trace(){ # name app
  sed -e "s/app\.vela/$2/" -e 's/duration_ms: .*/duration_ms: 14000/' "$here/perfetto.cfg" | adb shell 'cat | perfetto -c - --txt -o /data/misc/perfetto-traces/vk-zoom.pb' >/dev/null 2>&1 &
  local t=$!; sleep 1.5; counters > "$O/$1.t0"; pinch; counters > "$O/$1.t1"; wait $t; adb exec-out cat /data/misc/perfetto-traces/vk-zoom.pb > "$O/$1.pb"
}
run(){ # name app fps boost
  adb shell "setprop debug.vela.tune.gestureFps '$3'; setprop debug.vela.tune.gestureBoostMs '$4'"
  open "$2" 13; say "$1 starts, $(heat)"; trace "$1" "$2"; say "$1 done, zooms $(zooms | tail -n 24 | sort -n | sed -n '1p;$p' | tr '\n' ' '), $(heat)"; adb shell input keyevent WAKEUP; sleep "${REST:-12}"
}

say "screen ${W}x$H, $(heat)"
adb install "$OLD_APK" | tail -n 1; adb install "$NEW_APK" | tail -n 1
for p in $OLD $NEW; do
  for q in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do adb shell pm set-permission-flags $p android.permission.$q user-set user-fixed 2>/dev/null; done
  open $p 15 5; tap Layers; sleep 2; tap Traffic || { say "no Traffic switch"; exit 1; }; sleep 2; back; sleep 4
  adb exec-out screencap -p > "$O/traffic_$p.png"
  open $p 13 5; pinch; say "$p warm"
done
# In turns, so a phone that heats up counts against both.
for r in ${RUNS:-old1:old:: new1:new:: engine1:new:0:0 engine2:new:0:0 new2:new:: old2:old::}; do
  IFS=: read -r name which fps boost <<< "$r"; [ "$which" = old ] && p=$OLD || p=$NEW; run "$name" "$p" "$fps" "$boost"
done
adb shell "setprop debug.vela.tune.gestureFps ''; setprop debug.vela.tune.gestureBoostMs ''"
# Where the map thread's time goes.
if [ -n "${SIMPLEPERF:-}" ]; then
  adb push "$SIMPLEPERF" /data/local/tmp/vk-simpleperf >/dev/null 2>&1; adb shell chmod 755 /data/local/tmp/vk-simpleperf
  open $NEW 13
  # A phone counts cycles; an emulator has the clock only.
  ev=cpu-cycles:u; adb shell "/data/local/tmp/vk-simpleperf stat --app $NEW -e $ev --duration 0.2" >/dev/null 2>&1 || ev=cpu-clock
  adb shell "/data/local/tmp/vk-simpleperf record --app $NEW -e $ev -f 2000 -g --duration 10 -o /data/local/tmp/vk-perf.data" >"$O/simpleperf.txt" 2>&1 &
  t=$!; sleep 1.5; pinch; wait $t; adb exec-out cat /data/local/tmp/vk-perf.data > "$O/perf.data"; say "profile $(wc -c < "$O/perf.data") bytes"
fi
# Labels, shields and place icons, for the eye.
for p in $OLD $NEW; do for z in 13 15 17; do open $p $z 5; sleep 6; adb exec-out screencap -p > "$O/look_${p}_$z.png"; done; done
say "finished, $(heat)"
