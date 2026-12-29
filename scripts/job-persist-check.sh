#!/bin/bash
# Checks that the jobs an app scheduled with setPersisted(true) are still there when it is closed and opened again on the
# same data (PersistedJobs), as after a restart of a phone, and that the others are not: each launch is a real process
# that ends with `quit`. Then a later version of the app without one job's service, a damaged file, a file of another
# version, --fresh, and an app without RECEIVE_BOOT_COMPLETED. In an APKSIM_HOME of its own, so no saved data is touched.
#   scripts/job-persist-check.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APKS="$ROOT/testapks/job-fixture"
PORT="${PORT:-7433}"
if nc -z 127.0.0.1 "$PORT" 2>/dev/null; then echo "job-persist-check: port $PORT is in use (PORT=...)" >&2; exit 2; fi
TMP="$(mktemp -d)"
export APKSIM_HOME="$TMP/state" APKSIM_CONFIG_DIR="$TMP/config"
LOG="$TMP/log"
FILE="$APKSIM_HOME/cache/data/dev.apksim.jobfixture/default.device/jobs"
APP=
FAILED=0
drive() { python3 "$ROOT/scripts/drive.py" "$PORT" "$@"; }
quit() {
  [[ -n "$APP" ]] || return 0
  drive quit > /dev/null 2>&1 || true
  wait "$APP" 2>/dev/null || true
  APP=
}
trap 'quit; rm -rf "$TMP"' EXIT

fail() { echo "FAIL $1"; grep -E "jobfixture|job |jobs|FATAL|Exception" "$LOG" | head -20 || true; FAILED=1; }
seen() {  # TEXT: waits for a line of the app or of apksim
  for _ in $(seq 150); do
    grep -qF "$1" "$LOG" && return 0
    kill -0 "$APP" 2>/dev/null || return 1
    sleep 0.2
  done
  return 1
}
launch() {  # APK [OPTION...]
  quit
  local apk="$1"; shift
  : > "$LOG"
  "$ROOT/apksim" --headless --audio mute --control "$PORT" "$@" "$APKS/$apk" > "$LOG" 2>&1 &
  APP=$!
  seen "first-frame" || { fail "$apk did not start"; exit 1; }
}
says() {  # WHAT, the line
  if seen "$2"; then echo "ok   $1"; else fail "$1: wanted \"$2\""; fi
}
says_not() {  # WHAT, text
  if grep -qF "$2" "$LOG"; then fail "$1: not wanted \"$2\""; else echo "ok   $1"; fi
}

ONE='1:.Job persisted earliest=4q latest=8q backoff=linear/40 extras=Alps u:\n<&>,7,2,true'
TWO='2:.Job persisted periodic=3600/600'
FIVE='5:.Job persisted earliest=4q'
GONE='8:.GoneJob persisted earliest=4q'
NS='jobfixture: pending in ns [ 4:.Job persisted charging batteryNotLow storageNotLow network=2 ]'

launch job-fixture.apk --env JOBS=schedule
says "a first launch has no jobs" "jobfixture: pending [ ]"
says "scheduled" "jobfixture: scheduled"
says "transient extras refused" "jobfixture: transient refused"
says "clip data refused" "jobfixture: clip refused"
says "content trigger refused" "jobfixture: trigger refused"
says "work with an Intent refused" "jobfixture: intent work refused: Cannot persist JobWorkItems with Intents"
says "the periodic job ran" "jobfixture: run 2"

launch job-fixture.apk --env JOBS=quiet
says "a restored job runs in a launch that never asks for the JobScheduler" "jobfixture: run 7"

launch job-fixture.apk
says "the persisted jobs are pending in onCreate, the others are not" "jobfixture: pending [ $ONE $TWO $FIVE $GONE ]"
says "a namespace keeps its jobs" "$NS"
drive 'wait 1500' > /dev/null
says_not "the periodic job waits for its next window" "jobfixture: run 2"
drive 'jobs run 1' > /dev/null
says "a restored job runs with its extras" 'jobfixture: run 1 extras=Alps u:\n<&>,7,2,true'
drive 'jobs run 5' > /dev/null
says "its work is kept" "jobfixture: run 5 Andes*1 Tokyo*1"

launch job-fixture.apk
says "a job that finished is gone" "jobfixture: pending [ $TWO $GONE ]"

launch job-fixture-update.apk
says "a job whose service the new version lacks is dropped" "jobfixture: pending [ $TWO ]"
says "the others stay" "$NS"
quit

printf 'not a jobs file' > "$FILE"
launch job-fixture.apk
says "a file of garbage is ignored and the app opens" "jobfixture: pending [ ]"

launch job-fixture.apk --env JOBS=schedule
says "scheduled again" "jobfixture: scheduled"
quit
SIZE=$(wc -c < "$FILE")
head -c $((SIZE - 7)) "$FILE" > "$TMP/short" && cp "$TMP/short" "$FILE"
launch job-fixture.apk
says "a file cut short is ignored" "jobfixture: pending [ ]"

launch job-fixture.apk --env JOBS=schedule
says "scheduled a third time" "jobfixture: scheduled"
quit
# The version is the int after the four bytes that name the file.
printf '\000\000\000\143' | dd of="$FILE" bs=1 seek=4 conv=notrunc 2> /dev/null
launch job-fixture.apk
says "a file of another version is ignored" "jobfixture: pending [ ]"

launch job-fixture.apk --env JOBS=schedule
says "scheduled a fourth time" "jobfixture: scheduled"
launch job-fixture.apk --fresh
says "--fresh starts without jobs" "jobfixture: pending [ ]"

launch job-fixture-noboot.apk --env JOBS=noboot
says "persisting needs RECEIVE_BOOT_COMPLETED" "jobfixture: no permission refused: Requested job cannot be persisted without holding android.permission.RECEIVE_BOOT_COMPLETED permission"
quit
exit "$FAILED"
