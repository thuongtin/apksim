#!/bin/bash
# Checks that the jobs an app scheduled with setPersisted(true) are still there when it is closed and opened again on the
# same data (PersistedJobs), as after a restart of a phone, and that the others are not: each launch is a real process
# that ends with `quit`. Then a later version of the app without one job's service, a damaged file, a file of another
# version (each kept until new jobs are saved, then as jobs.unreadable), --fresh, and an app without
# RECEIVE_BOOT_COMPLETED. Also a process killed right after it scheduled, `adb install`, which restarts the process and
# keeps the jobs, and `am force-stop`, which cancels them unless it is refused (both over apksim's own adb port, spoken from Python). In an APKSIM_HOME of its own, so no saved data is touched.
# Last, the override deadline of JobInfo, live, restored from the file, and on the ART engine.
#   scripts/job-persist-check.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APKS="$ROOT/testapks/job-fixture"
PORT="${PORT:-7433}"
ADB=$((PORT + 1))
for p in "$PORT" "$ADB"; do
  if nc -z 127.0.0.1 "$p" 2>/dev/null; then echo "job-persist-check: port $p is in use (PORT=...)" >&2; exit 2; fi
done
TMP="$(mktemp -d)"
export APKSIM_HOME="$TMP/state" APKSIM_CONFIG_DIR="$TMP/config"
LOG="$TMP/log"
FILE="$APKSIM_HOME/cache/data/dev.apksim.jobfixture/default.device/jobs"
export APKSIM_STANDBY=0  # or a standby of the temporary APKSIM_HOME would outlive the check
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
launch() {  # APK (a name in testapks/job-fixture, or a path) [OPTION...]
  quit
  local apk="$1"; shift
  [[ "$apk" == /* ]] || apk="$APKS/$apk"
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
says_not() {  # WHAT, text
  if grep -qF "$2" "$LOG"; then fail "$1: not wanted \"$2\""; else echo "ok   $1"; fi
}

device() {  # SERVICE [FILE]: what `adb shell` or `adb install` asks of the instance's adb port
  python3 - "$ADB" "$@" <<'PY'
import os, socket, struct, sys

def packet(cmd, a0, a1, data=b""):
    c = struct.unpack("<I", cmd)[0]
    return struct.pack("<IIIIII", c, a0, a1, len(data), sum(data) & 0xffffffff, c ^ 0xffffffff) + data

with socket.create_connection(("127.0.0.1", int(sys.argv[1])), timeout=20) as s:
    stream = s.makefile("rb")

    def read():
        head = stream.read(24)
        if len(head) < 24:  # the process that served the stream is gone, as after a restart
            sys.exit(0)
        cmd, a0, _, size, _, _ = struct.unpack("<IIIIII", head)
        return struct.pack("<I", cmd), a0, stream.read(size)

    s.sendall(packet(b"CNXN", 0x01000001, 256 * 1024, b"host::\0"))
    read()
    service, send = sys.argv[2], b""
    if len(sys.argv) > 3:
        with open(sys.argv[3], "rb") as f:
            send = f.read()
        service += f" -S {os.path.getsize(sys.argv[3])}"
    s.sendall(packet(b"OPEN", 1, 0, f"{service}\0".encode()))
    sent = 0
    while True:
        cmd, remote, data = read()
        if cmd == b"OKAY" and sent < len(send):  # the stream is open, or took the last piece
            s.sendall(packet(b"WRTE", 1, remote, send[sent:sent + 65536]))
            sent += 65536
        elif cmd == b"WRTE":
            sys.stdout.write(data.decode(errors="replace"))
            s.sendall(packet(b"OKAY", 1, remote))
        elif cmd == b"CLSE":
            break
PY
}
same() {  # WHAT, FILE, FILE
  if cmp -s "$2" "$3"; then echo "ok   $1"; else fail "$1: $(ls -l "$(dirname "$FILE")" 2>&1 | tr '\n' ' ')"; fi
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

# A file that cannot be read stays as it is while there is nothing to save, and is set aside, not overwritten, when
# there is: one copy.
ignored() {  # WHAT: with an unreadable file in place
  cp "$FILE" "$TMP/unreadable"
  launch job-fixture.apk
  says "$1 is ignored and the app opens" "jobfixture: pending [ ]"
  quit
  same "$1 is still there after the app was closed" "$TMP/unreadable" "$FILE"
  launch job-fixture.apk --env JOBS=schedule
  says "scheduled over $1" "jobfixture: scheduled"
  quit
  same "$1 is kept aside when new jobs are saved" "$TMP/unreadable" "$FILE.unreadable"
  local n
  n=$(find "$(dirname "$FILE")" -name 'jobs*' | wc -l | tr -d ' ')
  if [[ "$n" == 2 ]]; then echo "ok   one file set aside"; else fail "one file set aside: $n files named jobs*"; fi
}

printf 'not a jobs file' > "$FILE"
ignored "a file of garbage"

SIZE=$(wc -c < "$FILE")
head -c $((SIZE - 7)) "$FILE" > "$TMP/short" && cp "$TMP/short" "$FILE"
ignored "a file cut short"

# The version is the int after the four bytes that name the file.
printf '\000\000\000\143' | dd of="$FILE" bs=1 seek=4 conv=notrunc 2> /dev/null
ignored "a file of another version"
launch job-fixture.apk
# Job 7, which has no constraint, may still be there: it goes once it has run.
says "the jobs saved after it come back" "jobfixture: pending [ $ONE $TWO $FIVE "

launch job-fixture.apk --fresh
says "--fresh starts without jobs" "jobfixture: pending [ ]"

# Killed, so nothing is written on the way out: what a change wrote is what is left.
launch job-fixture.apk --env JOBS=schedule
says "scheduled before a kill" "jobfixture: scheduled"
last= now= steady=0
for _ in $(seq 100); do  # until the file is there and no longer changes
  now=$(cksum "$FILE" 2>/dev/null || true)
  if [[ -n "$now" && "$now" == "$last" ]]; then steady=$((steady + 1)); else steady=0; fi
  [[ "$steady" -ge 5 ]] && break
  last="$now"
  sleep 0.2
done
kill -9 "$APP"
wait "$APP" 2>/dev/null || true
APP=
launch job-fixture.apk
says "the jobs of a killed process are there" "jobfixture: pending [ $ONE $TWO $FIVE "

says "job 7 ran" "jobfixture: run 7"
drive 'wait 500' > /dev/null
: > "$LOG"
launch job-fixture.apk --adb "$ADB"
says "pending before adb install" "jobfixture: pending [ $ONE $TWO $FIVE $GONE ]"
drive 'wait 500' > /dev/null
: > "$LOG"
# Another build of the app, which lacks GoneJob: the same one again restarts nothing.
device "exec:cmd package 'install'" "$APKS/job-fixture-update.apk" > /dev/null || true
says "adb install restarts the process and keeps the jobs" "jobfixture: pending [ $ONE $TWO $FIVE ]"
seen "first-frame" || fail "no activity after adb install"
drive 'wait 500' > /dev/null
: > "$LOG"
device "shell:am force-stop dev.apksim.jobfixture" > /dev/null || true
says "am force-stop cancels the app's jobs" "jobfixture: pending [ ]"
if [[ ! -e "$FILE" ]]; then echo "ok   and their file"; else fail "am force-stop left the jobs file"; fi
quit
launch job-fixture.apk
says "they do not come back" "jobfixture: pending [ ]"

# Refused, because the file the instance was launched from is another by now: the app is not stopped, so its jobs stay.
cp "$APKS/job-fixture.apk" "$TMP/app.apk"
launch "$TMP/app.apk" --adb "$ADB" --env JOBS=schedule
says "scheduled before a refused force-stop" "jobfixture: scheduled"
cp "$APKS/job-fixture-update.apk" "$TMP/app.apk"
said=$(device "shell:am force-stop dev.apksim.jobfixture" || true)
if [[ "$said" == *"what it was launched from has changed"* ]]; then echo "ok   am force-stop is refused"
else fail "am force-stop was not refused: $said"; fi
quit
launch job-fixture.apk
says "a refused am force-stop keeps the jobs" "jobfixture: pending [ $ONE $TWO $FIVE "

launch job-fixture-noboot.apk --env JOBS=noboot
says "persisting needs RECEIVE_BOOT_COMPLETED" "jobfixture: no permission refused: Requested job cannot be persisted without holding android.permission.RECEIVE_BOOT_COMPLETED permission"
quit

runs() { grep -cF "jobfixture: run $1 " "$LOG" || true; }  # JOB
once() {  # WHAT, JOB, how many runs
  if [[ "$(runs "$2")" == "$3" ]]; then echo "ok   $1"; else fail "$1: job $2 ran $(runs "$2") times, not $3"; fi
}
long_times() {  # PREFIX: jobs 39 to 42, scheduled with times as large as a long holds
  says "${1}a deadline of Long.MAX_VALUE does not hold a job" "jobfixture: run 39 in time"
  says "${1}a latency of Long.MAX_VALUE does not hold the deadline" "jobfixture: run 40 expired"
  says "${1}a job with a period of Long.MAX_VALUE runs" "jobfixture: run 41 in time"
  says "${1}a job with a backoff of Long.MAX_VALUE runs" "jobfixture: run 42 in time"
  drive 'jobs run 42' 'wait 1500' > /dev/null
  once "${1}and waits for its second backoff" 42 2
  once "${1}the next period of Long.MAX_VALUE has not come" 41 1
}

# setOverrideDeadline: at its deadline a job runs although its constraints or its latency are not met, and is told so.
# Job 36 has no constraint and a latency longer than 35's backoff: once it has run, 35 has had its chance to run again.
launch job-fixture.apk --fresh --env JOBS=deadline
says "scheduled with deadlines" "jobfixture: scheduled"
says "a deadline overrides charging" "jobfixture: run 30 expired"
says "a deadline overrides the minimum latency" "jobfixture: run 31 expired"
says "a deadline overrides device idle" "jobfixture: run 32 expired"
says "a job run before its deadline is not told it expired" "jobfixture: run 33 in time"
says "a job that asks to run again" "jobfixture: run 35 expired"
says "time passes its backoff" "jobfixture: run 36 in time"
says_not "without a deadline, charging holds a job" "jobfixture: run 34"
if [[ "$(grep -c "jobfixture: run 35" "$LOG")" == 1 ]]; then echo "ok   a job backed off has no deadline any more"
else fail "job 35 ran again: $(grep "run 35" "$LOG" | tr '\n' ' ')"; fi
drive 'jobs run 35' > /dev/null
says "nor is it told one expired" "jobfixture: run 35 in time"
says_not "a persisted job waits for its deadline" "jobfixture: run 37"
long_times ""
parceled() {  # PREFIX: jobs 44 to 47 went through a Parcel before they were scheduled
  says "${1}a parceled job with a deadline of 0 runs at once" "jobfixture: run 47 expired"
  says_not "${1}a parceled job without a deadline waits for its latency" "jobfixture: run 45"
}
parceled ""
says_not "a parceled job without a deadline waits for charging" "jobfixture: run 44"
quit
# Opened again three hours later by the wall clock: the two hour deadline has passed, the ten hour one has not.
launch job-fixture.apk --clock "$(($(date +%s) * 1000 + 10800000))"
says "a restored job whose deadline passed meanwhile runs" "jobfixture: run 37 expired"
drive 'wait 1500' > /dev/null
says_not "one whose deadline is still ahead waits" "jobfixture: run 38"
quit

# The same times where apksim adds to them: the next run after a backoff, and what the file keeps for the next launch.
launch job-fixture.apk --fresh --env JOBS=huge
says "scheduled with huge times" "jobfixture: scheduled"
says "a job with a period of Long.MAX_VALUE runs once" "jobfixture: run 52 in time"
says "a job with a huge backoff runs" "jobfixture: run 53 in time"
says "a periodic job asks to run again" "jobfixture: run 55 in time"
drive 'jobs run 53' 'jobs run 54' > /dev/null
retried() {  # WHAT, JOB: its second run comes by itself, ten seconds later
  for _ in $(seq 150); do
    [[ "$(runs "$2")" -ge 2 ]] && break
    sleep 0.2
  done
  once "$1" "$2" 2
}
retried "a latency of Long.MAX_VALUE does not hold a backed off job" 54
retried "a period of Long.MAX_VALUE does not hold a backed off job" 55
once "a second backoff of twice Long.MAX_VALUE is still ahead" 53 2
quit
launch job-fixture.apk
drive 'wait 2000' > /dev/null
says_not "a restored latency of Long.MAX_VALUE has not passed" "jobfixture: run 50"
says_not "nor has a restored deadline of Long.MAX_VALUE" "jobfixture: run 51"
says_not "a restored period of Long.MAX_VALUE has not come" "jobfixture: run 52"
says_not "a restored huge backoff has not passed" "jobfixture: run 53"
quit

# The ART engine schedules jobs of its own (art/src/dev/apksim/art/Jobs.java); it counts charging as met.
if [[ -f "$ROOT/work/art.jar" ]]; then
  launch job-fixture.apk --engine art --fresh --env JOBS=deadline
  says "ART: a deadline overrides the minimum latency" "jobfixture: run 31 expired"
  says "ART: a deadline overrides device idle" "jobfixture: run 32 expired"
  says "ART: a job run before its deadline is not told it expired" "jobfixture: run 33 in time"
  long_times "ART: "
  parceled "ART: "  # job 44 runs there: that engine counts charging as met
  says_not "ART: a parceled job without a deadline waits for its content" "jobfixture: run 46"  # the default engine has no content triggers
  says_not "ART: a content delay of Long.MAX_VALUE is waited for" "jobfixture: run 43"
  quit
else
  fail "no work/art.jar for the ART engine's jobs: scripts/build-art.sh"
fi
exit "$FAILED"
