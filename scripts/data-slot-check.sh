#!/bin/bash
# Checks `--data-slot NAME` (Storage.namedSlot): the launch takes that data slot and no other. A bad name, and
# --data-slots beside it, stop the launch with 2; a slot a running instance holds ends it with 12, its data untouched
# (--fresh too) and the instance that holds it still running; two names run side by side with data of their own; the
# data is there at the next launch, and an app that restarts its own process comes back in its slot.
#   scripts/data-slot-check.sh STATE_DIR APK [APKSIM]    (STATE_DIR: a checkout's work/; the image's /opt/apksim/work)
# Runs headless in slots dscheck-*, which it removes. On a Mac the launches are cold, then from a standby.
set -uo pipefail
STATE="$(cd "$1" && pwd)" APK="$2" APKSIM="${3:-$(cd "$(dirname "$0")/.." && pwd)/apksim}"
DATA="$STATE/cache/data/dev.apksim.composeapp"
PORT_A="${DATASLOTCHECK_PORT:-7466}" PORT_B=$((${DATASLOTCHECK_PORT:-7466} + 1))
OUT="$(mktemp -d "${TMPDIR:-/tmp}/data-slot-check.XXXXXX")"
fail=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1" >&2; [[ -n "${2:-}" ]] && tail -20 "$OUT/$2" >&2; fail=1; }

# ctl PORT COMMAND: its one-line answer, empty when the instance hung up instead, as at quit; 1 when COMMAND was not sent
# (bash only: the image has no scripts of ours to spare). A subshell, which has no children: bash's connect() fails with
# "Interrupted system call" when a child of the same shell ends during it, as the instance that was asked to quit just
# before does, and bash does not try again.
ctl() (
  line=""
  exec 3<>"/dev/tcp/127.0.0.1/$1" && printf '%s\n' "$2" >&3 || { echo "ctl: '$2' was not sent to port $1" >&2; exit 1; }
  IFS= read -r -t 20 line <&3
  printf '%s\n' "$line"
)
# unasked PORT PID LOG: a quit that was not sent fails the check, and ends the instance by its PID: a `wait` for it would
# not end.
unasked() { bad "$mode: quit did not reach the instance on port $1" "$3"; kill "$2" 2>/dev/null; }
a="" b=""  # the instances' PIDs, while they run
cleanup() {
  [[ -z "$a" ]] || ctl "$PORT_A" quit >/dev/null 2>&1 || kill "$a" 2>/dev/null
  [[ -z "$b" ]] || ctl "$PORT_B" quit >/dev/null 2>&1 || kill "$b" 2>/dev/null
  wait
  rm -rf "$OUT" "$DATA"/dscheck-*
}
trap cleanup EXIT

up() {  # up PORT: waits for its app's first activity
  local i
  for i in $(seq 1 480); do
    [[ "$(ctl "$1" activity 2>/dev/null)" == *Activity* ]] && return 0
    sleep 0.25
  done
  return 1
}
slot_of() { ctl "$1" stats | sed -n 's/.* data=\([^ ]*\).*/\1/p' | sed 's|.*/||'; }

for port in "$PORT_A" "$PORT_B"; do
  [[ -z "$(ctl "$port" ping 2>/dev/null)" ]] || { echo "port $port already has an instance on it: set DATASLOTCHECK_PORT" >&2; rm -rf "$OUT"; trap - EXIT; exit 1; }
done

long="$(printf 'a%.0s' $(seq 1 41))" stopped=1
for name in "" A a/b ../a .. a--b a- -a a.b "a b" 1a "$long"; do
  code=0; "$APKSIM" --headless --data-slot "$name" "$APK" > "$OUT/name.log" 2>&1 || code=$?
  [[ "$code" == 2 ]] && grep -q -- '--data-slot takes a name' "$OUT/name.log" || { bad "the name '$name' ended with $code" name.log; stopped=; }
done
[[ -z "$stopped" ]] || ok "names that are not a slot's stop the launch"
code=0; "$APKSIM" --headless --data-slot dscheck-a --data-slots dscheck "$APK" > "$OUT/both.log" 2>&1 || code=$?
[[ "$code" == 2 ]] && ok "--data-slot with --data-slots stops the launch" || bad "--data-slot with --data-slots ended with $code" both.log

modes=cold
[[ "$(uname)" == Darwin ]] && modes="cold warm"
for mode in $modes; do
  if [[ "$mode" == cold ]]; then export APKSIM_STANDBY=0; else unset APKSIM_STANDBY; fi
  "$APKSIM" --headless --control "$PORT_A" --data-slot dscheck-a "$APK" > "$OUT/a.log" 2>&1 &
  a=$!
  "$APKSIM" --headless --control "$PORT_B" --data-slot dscheck-b --fresh "$APK" > "$OUT/b.log" 2>&1 &
  b=$!
  up "$PORT_A" || { bad "$mode: no app in dscheck-a" a.log; break; }
  up "$PORT_B" || { bad "$mode: no app in dscheck-b" b.log; break; }
  sa="$(slot_of "$PORT_A")" sb="$(slot_of "$PORT_B")"
  [[ "$sa $sb" == "dscheck-a dscheck-b" ]] && ok "$mode: two instances, each in the slot it names" || bad "$mode: the slots are '$sa' and '$sb'"
  grep -q "^\[apksim\] data slot .*/dscheck-a pid [0-9]*$" "$OUT/a.log" || bad "$mode: no 'data slot' line" a.log
  if [[ "$mode" == cold ]]; then echo kept > "$DATA/dscheck-a/files/marker"; fi
  [[ "$(cat "$DATA/dscheck-a/files/marker" 2>/dev/null)" == kept && ! -e "$DATA/dscheck-b/files/marker" ]] \
    && ok "$mode: the slot's data is its own, and there at the next launch" || bad "$mode: the marker file is not in dscheck-a alone"

  code=0; "$APKSIM" --headless --data-slot dscheck-a --fresh "$APK" > "$OUT/held.log" 2>&1 || code=$?
  [[ "$code" == 12 ]] && grep -q '^\[apksim\] exit 12: the data slot dscheck-a of dev.apksim.composeapp is in use' "$OUT/held.log" \
    && ok "$mode: a slot in use ends the launch with 12" || bad "$mode: a launch on a held slot ended with $code" held.log
  [[ "$(cat "$DATA/dscheck-a/files/marker" 2>/dev/null)" == kept && "$(ctl "$PORT_A" ping)" == *pong* ]] \
    && ok "$mode: and leaves its data and its instance alone" || bad "$mode: the refused launch touched the slot or its instance" a.log

  ctl "$PORT_A" 'open apksim://exit?kind=restart' >/dev/null
  for _ in $(seq 1 120); do grep -q 'restart: the app started' "$OUT/a.log" && break; sleep 0.25; done
  sleep 1
  up "$PORT_A" && [[ "$(slot_of "$PORT_A")" == dscheck-a && -e "$DATA/dscheck-a/files/marker" ]] && grep -q 'restart: the app started' "$OUT/a.log" \
    && ok "$mode: an app that restarts itself comes back in its slot" || bad "$mode: the restarted app is in '$(slot_of "$PORT_A")'" a.log

  # Back to back: the first one's end interrupts whatever this shell is doing when it asks the second.
  ctl "$PORT_A" quit >/dev/null || unasked "$PORT_A" "$a" a.log
  ctl "$PORT_B" quit >/dev/null || unasked "$PORT_B" "$b" b.log
  wait "$a" "$b"
  a="" b=""
done
((fail)) && { echo "data slot check FAILED" >&2; exit 1; }
echo "data slot check passed"
