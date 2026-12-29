#!/bin/bash
# Checks the background work a running instance does for its app (BackgroundWork), with the test app's "Background" row:
# a JobService's job, an alarm, a started service, and work enqueued for a job (JobScheduler.enqueue) whose service is a
# plain Service with a JobServiceEngine's binder, as androidx.core's JobIntentService has: three pieces, two of them the
# same object, reach it in order, once each, and the job is then over; a second tap does it all again. Then with its
# "Ending jobs" row: a job cancelled while it holds a piece of work (cancel and an enqueue under the same id, then
# cancelAll) is told to stop and may still complete that piece, the new work goes to a run of its own, and work enqueued
# just after a JobService's jobFinished runs too. Then with its "Replacing jobs" row: a job scheduled again under its own id
# as its run ends, while it runs (told to stop), over a periodic one that has run, and with work in hand (which goes on to
# the new job), and from the old service's onCreate, or another thread while
# that runs (the old job never starts). A launch and not an --instrument test, because jobs do not run in a test
# run. Then with its "Retrying jobs" row: jobFinished(true) keeps the job for its backoff (in a namespace, periodic, with
# work in hand; not one cancelled or replaced), and a WorkManager worker that returns retry() runs again, one that
# succeeds does not. Then with its "Finishing jobs" row: jobFinished inside onStartJob, every way round. Run it by hand on the Mac after a change to jobs: no CI job runs it. docs/internals/control-commands.md, "Background
# work".
# The "Finishing jobs" row then runs once more on the ART engine (scripts/build-art.sh first).
#   scripts/job-check.sh [APP.apk]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:-$ROOT/testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk}"
PORT="${PORT:-7431}"
if nc -z 127.0.0.1 "$PORT" 2>/dev/null; then echo "job-check: port $PORT is in use (PORT=...)" >&2; exit 2; fi
LOG="$(mktemp)"
drive() { python3 "$ROOT/scripts/drive.py" "$PORT" "$@"; }
trap 'drive quit >/dev/null 2>&1 || true; wait; rm -f "$LOG"' EXIT
"$ROOT/apksim" --headless --audio mute --control "$PORT" "$APK" > "$LOG" 2>&1 &
APP=$!
alive() { kill -0 "$APP" 2>/dev/null || { echo "FAIL: the app ended"; grep -A3 -E "FATAL|exit [0-9]" "$LOG" | head -8; exit 1; }; }
for _ in $(seq 120); do grep -q "first-frame" "$LOG" && break; sleep 0.5; done
drive 'wait 1500' 'tap 515 1690' 'wait 1500' > /dev/null
for _ in $(seq 12); do
  drive nodes | grep -q "ended: stop" && break
  drive 'swipe 411 1300 411 500 300' 'wait 700' > /dev/null
done
WANT="background: job ran, alarm ran, service ran, work Alps 1 + Tokyo 1 + Tokyo 1"
drive 'wait 1500' > /dev/null  # a tap while the list still glides only stops it
for round in 1 2; do
  drive 'tap-text Background' > /dev/null
  ok=0  # the tap clears what the last round, or the last launch, left: without that, its text would pass for this one's
  for _ in $(seq 10); do
    if ! drive nodes | grep -q "background: job ran, alarm ran"; then ok=1; break; fi
    sleep 0.1
  done
  if [[ "$ok" != 1 ]]; then echo "FAIL round $round: the tap did not start the work"; exit 1; fi
  ok=0
  for _ in $(seq 30); do
    sleep 0.5
    alive
    if drive nodes | grep -qF "$WANT"; then ok=1; break; fi
  done
  if [[ "$ok" != 1 ]]; then
    echo "FAIL round $round: wanted \"$WANT\", got: $(drive nodes | grep -o 'background: [^"]*' | head -1)"
    grep -E "job |jobs|service" "$LOG" | tail -10
    exit 1
  fi
  for _ in $(seq 20); do drive jobs | grep -q "job 3\b\|TripWorkService" || break; sleep 0.5; done
  if drive jobs | grep "TripWorkService"; then echo "FAIL round $round: the job is still pending after its work"; exit 1; fi
  echo "ok   round $round: $WANT"
done
for how in cancel cancelAll; do  # the row does one, then the other
  WANT="ended: stop told, held completed, again Andes, late Alps + Tokyo"
  [[ "$how" == cancelAll ]] && WANT="ended: stop told, held completed, again -, late -"
  drive 'tap-text Ending jobs' 'wait 1000' > /dev/null
  ok=0
  for _ in $(seq 20); do
    sleep 0.5
    alive
    if drive nodes | grep -qF "$WANT" && [[ "$(drive jobs)" != *WorkService* ]]; then ok=1; break; fi
  done
  if [[ "$ok" != 1 ]]; then
    echo "FAIL $how: wanted \"$WANT\" and no job left, got: $(drive nodes | grep -o 'ended: [^"]*' | head -1); jobs: $(drive jobs | tail -1)"
    grep -E "job |jobs" "$LOG" | tail -10
    FAILED=1
  else
    echo "ok   $how: $WANT"
  fi
done
# Jobs scheduled again under their own id, each of which a device runs: the job in the place of another once.
WANT="replaced: self first second, running first stop second, periodic daily second, held Alps 1 stop Alps 2 Tokyo 1, create second, thread second"
for _ in $(seq 8); do
  drive nodes | grep -q "replaced: " && break
  drive 'swipe 411 1300 411 700 300' 'wait 700' > /dev/null
done
drive 'tap-text Replacing jobs' 'wait 1000' > /dev/null
ok=0
for _ in $(seq 30); do
  sleep 0.5
  alive
  if drive nodes | grep -qF "$WANT" && [[ "$(drive jobs)" != *ReplacedJob* && "$(drive jobs)" != *RemadeJob* && "$(drive jobs)" != *HeldWorkService* ]]; then ok=1; break; fi
done
if [[ "$ok" != 1 ]]; then
  # A periodic job stays pending if the one-off never took its place.
  echo "FAIL replaced: wanted \"$WANT\", got: $(drive nodes | grep -o 'replaced: [^"]*' | head -1); jobs: $(drive jobs | tail -1)"
  grep -E "job |jobs" "$LOG" | tail -12
  FAILED=1
else
  echo "ok   replaced: $WANT"
fi
# Jobs that ask to run again: jobFinished(true), each after an hour's backoff unless `jobs run` says so.
retried() {  # WHAT, the row's text
  local i
  for i in $(seq 30); do
    sleep 0.5
    alive
    if drive nodes | grep -qF "$2"; then echo "ok   $1: $2"; return 0; fi
  done
  echo "FAIL $1: wanted \"$2\", got: $(drive nodes | grep -o 'retried: [^"]*' | head -1); jobs: $(drive jobs | tail -1)"
  grep -E "job |jobs" "$LOG" | tail -12
  FAILED=1
}
for _ in $(seq 8); do
  drive nodes | grep -q "retried: " && break
  drive 'swipe 411 1300 411 700 300' 'wait 700' > /dev/null
done
drive 'tap-text Retrying jobs' 'wait 1000' > /dev/null
retried "first runs" "retried: now 1, space 1, daily 1, work 1, cancel 1, replace 2, again 1, once 1, held Alps 1"
# WorkManager's own jobs are numbered from 0, in a namespace; a retry is a new one, which is due by the wall clock.
pending() { drive jobs | sed 's/.*-> //' | tr ';' '\n' | sed 's/^ *//'; }
for id in 20 21 22 23; do
  pending | grep -qE "^(\[[^]]*\] )?$id: " || { echo "FAIL job $id is not pending after jobFinished(true)"; FAILED=1; }
done
if pending | grep -qE "^24: "; then echo "FAIL job 24 was cancelled and is still pending"; FAILED=1; fi
if pending | grep -qE "^25: "; then echo "FAIL job 25's replacement is still pending: it waited for the old run's backoff"; FAILED=1; fi
WORKER="$(pending | sed -nE 's/^(\[[^]]*\] )?([0-9]+): .*SystemJobService.*/\2/p' | head -1)"
[[ -n "$WORKER" ]] || { echo "FAIL no WorkManager job waits for the retry: $(pending)"; FAILED=1; }
drive "clock $(($(date +%s) * 1000 + 7200000))" 'jobs run 20' 'jobs run 21' 'jobs run 22' 'jobs run 23' > /dev/null
[[ -z "$WORKER" ]] || drive "jobs run $WORKER" > /dev/null
drive 'clock real' > /dev/null
retried "second runs" "retried: now 2, space 2, daily 2, work 2, cancel 1, replace 2, again 2, once 1, held Alps 1 + Alps 2"
sleep 0.5
for id in 20 21 23; do
  if pending | grep -qE "^(\[[^]]*\] )?$id: "; then echo "FAIL job $id is still pending after succeeding"; FAILED=1; fi
done
pending | grep -qE "^22: " || { echo "FAIL the periodic job 22 is gone"; FAILED=1; }
if pending | grep -q "SystemJobService"; then echo "FAIL a WorkManager job is still pending: $(pending)"; FAILED=1; fi
# jobFinished in onStartJob (FinishJobs.kt): a device (JobServiceEngine) posts it behind onStartJob's answer, so a job is
# kept only if it asked for true and onStartJob returned true, from any thread, as a JobService or not. Kept jobs are
# 112-115 and 128-131. Work may still be dequeued after jobFinished, and work enqueued then goes to the job's next run.
finishing() {
  for _ in $(seq 8); do
    drive nodes | grep -q "finishing: " && break
    drive 'swipe 411 1300 411 700 300' 'wait 700' > /dev/null
  done
  drive 'tap-text Finishing jobs' 'wait 1000' 'swipe 411 1300 411 700 300' 'wait 700' > /dev/null
  WANT="finishing: first 32; redelivered -; after Alps; next 133 Alps, 133 Tokyo, 134 Alps, 134 Tokyo"
  retried "jobFinished in onStartJob" "$WANT"
  KEPT="112 113 114 115 128 129 130 131 "
  for _ in $(seq 20); do  # the runs that are over may still be on their way out
    kept="$(pending | sed -nE 's/^(1[0-3][0-9]): .*/\1/p' | sort -n | tr '\n' ' ')"
    [[ "$kept" == "$KEPT" ]] && break
    sleep 0.5
  done
  if [[ "$kept" != "$KEPT" ]]; then
    echo "FAIL jobs kept after jobFinished in onStartJob: wanted 112-115 128-131, got: $kept"; FAILED=1
  else
    echo "ok   jobs kept after jobFinished in onStartJob: $kept"
  fi
  drive "clock $(($(date +%s) * 1000 + 14400000))" > /dev/null
  for id in $kept; do drive "jobs run $id" > /dev/null; done
  drive 'clock real' > /dev/null
  retried "kept work is delivered again" "redelivered 113 2, 115 2, 129 2, 131 2; after Alps"
}
finishing
# The ART engine has its own JobScheduler (art/src/dev/apksim/art/Jobs.java): the same jobs, in an instance of its own.
if [[ -f "$ROOT/work/art.jar" ]]; then
  drive quit > /dev/null 2>&1 || true
  wait
  "$ROOT/apksim" --engine art --headless --control "$PORT" "$APK" > "$LOG" 2>&1 &
  APP=$!
  for _ in $(seq 120); do grep -q "first-frame" "$LOG" && break; alive; sleep 0.5; done
  drive 'wait 1500' 'tap 515 1690' 'wait 1500' > /dev/null
  echo "--- on the ART engine"
  finishing
else
  echo "FAIL no work/art.jar for the ART engine's jobs: scripts/build-art.sh"; FAILED=1
fi
exit "${FAILED:-0}"
