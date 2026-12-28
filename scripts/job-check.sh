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
# run. Run it by hand on the Mac after a change to jobs: no CI job runs it. docs/internals/control-commands.md, "Background
# work".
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
exit "${FAILED:-0}"
