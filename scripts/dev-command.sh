#!/usr/bin/env bash
# One adb developer command (SPEC 14.2, Developer commands), quoted for the phone's shell, and
# its answer printed.
#
#   scripts/dev-command.sh [-p app.vela.dev] <command> [argument...]
#   scripts/dev-command.sh say "developer alert, the light's late"
#   scripts/dev-command.sh notice @notice.json      # an argument @<file> sends the file's text
#
# Needs `adb shell setprop debug.vela.tune.devCommands 1` once per boot. ANDROID_SERIAL picks the
# phone; wireless debugging works the same once `adb connect` has it.
set -euo pipefail
pkg=app.vela
if [ "${1:-}" = "-p" ]; then pkg="$2"; shift 2; fi
cmd="${1:-help}"
shift || true
arg="$*"
case "$arg" in @*) [ -f "${arg#@}" ] && arg="$(tr '\n' ' ' < "${arg#@}")" ;; esac
# Single quotes for the phone's shell, with each ' inside written as '\''.
q() { printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"; }
line="am broadcast -a app.vela.DEV -p $(q "$pkg") --es cmd $(q "$cmd")"
[ -n "$arg" ] && line="$line --es arg $(q "$arg")"
out=$(adb shell "$line")
# `am` prints: Broadcast completed: result=0, data="<answer>". No data: the switch is off.
case "$out" in
  *'data="'*) data="${out#*data=\"}"; printf '%s\n' "${data%\"}" ;;
  *) echo "no answer: is debug.vela.tune.devCommands 1, and is $pkg installed?" >&2; exit 1 ;;
esac
