#!/bin/bash
# Launches testapks/launch-refs-fixture and reads what its weak references held: the host's part of dev.apksim.LaunchRefs,
# which the translator fixture weak-refs.dex calls by hand. Three launches, about 100 s. Needs scripts/build.sh.
# docs/internals/translator-and-caches.md "Weak references while an app launches".
# 1. A launch starts the hold, the idle trim leaves it, a press at 30 s still finds the object, and the host's full
#    collection 30 s after the hold ended clears it.
# 2. Memory pressure rising during the launch lets it go at once.
# 3. Memory pressure rising further (warning to critical) after the hold ended does not wait for that collection.
# The pressure level comes from a file (-Dapksim.test.pressureFile), as in check-memory-pressure.sh.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# Under the state folder: on a Mac the instance's sandbox reads little outside it.
STATE="${APKSIM_HOME:-$ROOT/work}"
mkdir -p "$STATE/tmp"
OUT="$(mktemp -d)"
LEVEL="$STATE/tmp/launch-refs-pressure.$$" LOG="$OUT/log"
pid= watchdog= bad=0
stop() {
  [[ -z $pid ]] || kill "$pid" 2>/dev/null || true
  [[ -z $watchdog ]] || { pkill -P "$watchdog" 2>/dev/null || true; kill "$watchdog" 2>/dev/null || true; }
  [[ -z $pid ]] || wait "$pid" 2>/dev/null || true
  pid= watchdog=
}
trap 'stop; rm -rf "$OUT" "$LEVEL"' EXIT
# launch LEVEL: the fixture, at that memory pressure level.
launch() {
  echo "$1" > "$LEVEL"
  : > "$LOG"
  APKSIM_STANDBY=0 APKSIM_APK_AOT_AUTO=0 APKSIM_LOGCAT=1 "$ROOT/apksim" --headless --audio mute --no-network \
    --jvm "-Dapksim.test.pressureFile=$LEVEL" "$ROOT/testapks/launch-refs-fixture/launch-refs.apk" > "$LOG" 2>&1 &
  pid=$!
  (sleep 120; kill "$pid") >/dev/null 2>&1 &
  watchdog=$!
}
# Polls for one of the fixture's lines while it runs: wait_for LINE SECONDS.
wait_for() {
  local i
  for ((i = 0; i < $2 * 10; i++)); do
    grep -q "launchrefs.*$1" "$LOG" && return 0
    kill -0 "$pid" 2>/dev/null || break
    sleep 0.1
  done
  grep -q "launchrefs.*$1" "$LOG"
}
# expect LINE...
expect() {
  local want failed=0
  for want in "$@"; do
    if grep -q "launchrefs.*$want" "$LOG"; then echo "ok   $want"
    else echo "FAIL expected '$want'"; failed=1; fi
  done
  [[ $failed == 0 ]] || { bad=1; grep -E "launchrefs|Exception|Error" "$LOG" | head -10; tail -5 "$LOG"; }
}

echo "-- a still screen, normal pressure"
launch 1
wait "$pid" || true
stop
expect "at 1 s: held" "after the idle trim: held" "pressed at 30 s: held" "the early one after the launch: gone" \
  "one made after the launch: gone"

echo "-- pressure rises during the launch"
launch 1
wait_for "at 1 s: held" 60 || true
echo 2 > "$LEVEL"
wait_for "after the idle trim" 30 || true
stop
expect "at 1 s: held" "after the idle trim: gone"

echo "-- pressure rises from warning to critical after the hold ended"
launch 2
wait_for "after the idle trim: held" 60 || true
sleep 13  # 20 s in: the hold ended some 10 s after the first frame, the collection is not due before 40 s
echo 4 > "$LEVEL"
wait_for "pressed at 30 s" 30 || true
stop
expect "after the idle trim: held" "pressed at 30 s: gone"
exit $bad
