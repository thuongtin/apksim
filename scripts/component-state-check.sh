#!/bin/bash
# Checks that what an app set with PackageManager.setComponentEnabledSetting (and the list form of API 33) is still so
# when it is closed and opened again on the same data (ComponentStates), as on a phone, where the state belongs to the
# install: each launch is a real process that ends with `quit`. Then a later version of the app without one component,
# states set back to the default, a damaged file, and --fresh. The same on the ART engine with a data slot. In an
# APKSIM_HOME of its own, so no saved data is touched. The lines it expects are the ones an Android 16 emulator printed
# for the same fixture (testapks/component-fixture) over `am force-stop` and `adb install -r`.
#   scripts/component-state-check.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APKS="$ROOT/testapks/component-fixture"
PORT="${PORT:-7437}"
if nc -z 127.0.0.1 "$PORT" 2>/dev/null; then echo "component-state-check: port $PORT is in use (PORT=...)" >&2; exit 2; fi
TMP="$(mktemp -d)"
export APKSIM_HOME="$TMP/state" APKSIM_CONFIG_DIR="$TMP/config"
LOG="$TMP/log"
FILE="$APKSIM_HOME/cache/data/dev.apksim.componentfixture/default.device/component-states"
export APKSIM_STANDBY=0  # or a standby of the temporary APKSIM_HOME would outlive the check
APP=
FAILED=0
quit() {
  [[ -n "$APP" ]] || return 0
  python3 "$ROOT/scripts/drive.py" "$PORT" quit > /dev/null 2>&1 || true
  wait "$APP" 2>/dev/null || true
  APP=
}
trap 'quit; [[ -e "$FILE" ]] && chmod 600 "$FILE" 2>/dev/null || true; rm -rf "$TMP"' EXIT

fail() { echo "FAIL $1"; grep -E "componentfixture|component|FATAL|Exception" "$LOG" | head -20 || true; FAILED=1; }
seen() {  # TEXT: waits for a line of the app or of apksim
  for _ in $(seq 150); do
    grep -qF -- "$1" "$LOG" && return 0
    kill -0 "$APP" 2>/dev/null || return 1
    sleep 0.2
  done
  return 1
}
launch() {  # APK (a name in testapks/component-fixture) [OPTION...]
  quit
  local apk="$APKS/$1"; shift
  : > "$LOG"
  local quiet=(--audio mute)
  [[ " $* " != *" --engine art "* ]] || quiet=()  # the ART engine takes no --audio, and reads its value as an argument
  "$ROOT/apksim" --headless ${quiet[@]+"${quiet[@]}"} --control "$PORT" "$@" "$apk" >> "$LOG" 2>&1 &
  APP=$!
  seen "first-frame" || { fail "$apk did not start"; tail -20 "$LOG"; exit 1; }
}
says() {  # WHAT, the line
  if seen "$2"; then echo "ok   $1"; else fail "$1: wanted \"$2\""; fi
}

# A state, then whether the package's list of components has it (+) without MATCH_DISABLED_COMPONENTS.
NEW='componentfixture: states Marker=0+ Gone=0+ Off=0- Plain=0+ Batch=0+'
SET='Marker=2- Gone=2- Off=1+ Plain=0+ Batch=2-'
UPDATED='Marker=2- Gone=0- Off=1+ Plain=0+ Batch=2-'
CLEARED='Marker=0+ Gone=0- Off=0- Plain=0+ Batch=0+'

rounds() {  # PREFIX [OPTION...]: the launches an emulator was taken through
  local p="$1"; shift
  launch component-fixture.apk "$@" --env STATES=set
  says "${p}a first launch has the manifest's states" "$NEW"
  says "${p}set" "componentfixture: did set: $SET"

  launch component-fixture.apk "$@"
  says "${p}the states are there in onCreate of the next launch" "componentfixture: states $SET"

  launch component-fixture.apk "$@" --env STATES=validate
  says "${p}invalid, app-only and malformed batch states match Android" "componentfixture: validate ok"

  launch component-fixture-update.apk "$@"
  says "${p}a component the new version lacks has no state, the others keep theirs" "componentfixture: states $UPDATED"

  launch component-fixture-update.apk "$@" --env STATES=default
  says "${p}set back to the default" "componentfixture: did default: $CLEARED"

  launch component-fixture-update.apk "$@"
  says "${p}the default stays" "componentfixture: states $CLEARED"
  quit
}

rounds ""
if [[ ! -e "$FILE" ]]; then echo "ok   no file is left when every state is the default"; else fail "a file with no states is left"; fi

launch component-fixture.apk --env STATES=set
says "set again" "componentfixture: did set: $SET"
quit
if [[ -s "$FILE" ]]; then echo "ok   the states are in the slot's device folder"; else fail "no $FILE"; fi

cp "$FILE" "$TMP/kept"
printf '\377\376 not = a \\u00zz states file\nMarker\n' > "$FILE"
launch component-fixture.apk
says "a file of garbage is ignored and the app opens" "$NEW"
quit
cp "$TMP/kept" "$FILE"
printf 'dev.apksim.componentfixture.Nowhere=2\ndev.apksim.componentfixture.Plain=9\ndev.apksim.componentfixture.Main=3\n' >> "$FILE"
touch "$(dirname "$FILE")/component-states.123-abcd.tmp"
launch component-fixture.apk
says "a class the app lacks and a state that is none are passed over" "componentfixture: states $SET"
quit
if grep -qE 'Nowhere|=9|=3' "$FILE"; then fail "the lines passed over are still in the file"; else echo "ok   and leave the file"; fi
if [[ ! -e "$(dirname "$FILE")/component-states.123-abcd.tmp" ]]; then echo "ok   abandoned temp file is swept"; else fail "abandoned temp file stayed"; fi

printf 'dev.apksim.componentfixture.Marker=2\n' > "$FILE"
cp "$FILE" "$TMP/only-marker"
chmod 000 "$FILE"
launch component-fixture.apk --env STATES=set
says "an unreadable file is ignored and the app opens" "$NEW"
says "in-memory change still runs when file is unreadable" "componentfixture: did set: $SET"
quit
chmod 600 "$FILE"
if cmp -s "$TMP/only-marker" "$FILE"; then echo "ok   unreadable file is not overwritten"; else fail "unreadable file was overwritten"; fi
launch component-fixture.apk
says "once readable again the saved states come back" "componentfixture: states Marker=2- Gone=0+ Off=0- Plain=0+ Batch=0+"
quit

launch component-fixture.apk --fresh
says "--fresh starts with the manifest's states" "$NEW"
quit
if [[ ! -e "$FILE" ]]; then echo "ok   and without the file"; else fail "--fresh left the states file"; fi

# The ART engine keeps an app's data only in a named slot, and the states with it (art/src/dev/apksim/art/DataSlot.java).
if [[ -f "$ROOT/work/art.jar" ]]; then
  rounds "ART: " --engine art --data-slots states
else
  fail "no work/art.jar for the ART engine: scripts/build-art.sh"
fi
exit "$FAILED"
