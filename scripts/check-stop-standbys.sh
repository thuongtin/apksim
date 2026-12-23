#!/bin/bash
# What `apksim --stop-standbys` ends: the standbys its .pid files name, and no other process. A standby that was killed
# leaves its .pid, and the system gives the number to another process in time. The launcher runs in a stand-in install
# with sockets in a temporary folder; the processes are this script's own.
set -euo pipefail
cd "$(dirname "$0")/.."
T="$(cd "$(mktemp -d)" && pwd -P)"
PIDS=""
trap '{ kill $PIDS; wait; } 2>/dev/null || true; rm -rf "$T"' EXIT
fails=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; fails=1; }

INST="$T/apksim-9.9.9"
mkdir -p "$INST/work/runtime" "$T/s"
cp apksim "$INST/"
# apksim-client's `sock KEY FLAGS [N]`: the socket names, one for each slot.
cat > "$INST/work/runtime/apksim-client" <<CLIENT
#!/bin/bash
for ((i = 0; i < \${4:-1}; i++)); do echo "$T/s/apksim-standby-\${3:-none}-\$i.sock"; done
CLIENT
chmod +x "$INST/work/runtime/apksim-client"

# A standby as the launcher starts one, by its command line: `bash APKSIM --standby SOCK`.
printf 'while :; do sleep 0.2; done\n' > "$T/apksim"
standby() { bash "$T/apksim" --standby "$1" & PID=$!; PIDS="$PIDS $PID"; echo "$PID" > "$1.pid"; : > "$1"; }
running() { kill -0 "$1" 2>/dev/null; }

POOL="$T/s/apksim-standby-n-1.sock" WORKER="$T/s/apksim-standby-nw3-0.sock"
standby "$POOL"; POOL_PID=$PID
standby "$WORKER"; WORKER_PID=$PID
# The numbers of two standbys that are gone, now those of a process that is none, and of another socket's standby.
sleep 60 & OTHER=$!; PIDS="$PIDS $OTHER"
standby "$T/s/apksim-standby-elsewhere.sock"; ELSEWHERE=$PID
sleep 0 & GONE=$!; wait "$GONE"
REUSED="$T/s/apksim-standby-none-0.sock" REUSED_WORKER="$T/s/apksim-standby-sw0-0.sock"
FOREIGN="$T/s/apksim-standby-s-0.sock" DEAD="$T/s/apksim-standby-b-0.sock" EMPTY="$T/s/apksim-standby-k-0.sock"
echo "$OTHER" > "$REUSED.pid"; echo "$OTHER" > "$REUSED_WORKER.pid"; echo "$ELSEWHERE" > "$FOREIGN.pid"
echo "$GONE" > "$DEAD.pid"; : > "$EMPTY.pid"

rc=0; out="$(APKSIM_HOME="$T/state" "$INST/apksim" --stop-standbys 2>&1)" || rc=$?
{ wait "$POOL_PID" "$WORKER_PID"; } 2>/dev/null || true
[[ $rc == 0 ]] && ok "exits 0" || bad "exit status $rc: $out"
running "$POOL_PID" && bad "a pool's standby still runs" || ok "a pool's standby is stopped"
running "$WORKER_PID" && bad "a worker's standby still runs" || ok "a worker's standby is stopped"
running "$OTHER" && ok "a process that has a dead standby's number is left alone" || bad "a process that has a dead standby's number was ended"
running "$ELSEWHERE" && ok "so is the standby of another socket" || bad "the standby of another socket was ended"
want="$(printf 'stopped standby %s\n' "$POOL_PID" "$WORKER_PID")"
[[ "$out" == "$want" ]] && ok "names the two it stopped" || bad "it printed: $out"
left="$(cd "$T/s" && ls | grep -v elsewhere || true)"
[[ -z "$left" ]] && ok "no socket or .pid of this folder is left" || bad "left: $left"
exit $fails
