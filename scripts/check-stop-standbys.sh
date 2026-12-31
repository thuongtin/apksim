#!/bin/bash
# What `apksim --stop-standbys` ends: the standbys its .pid files name, and no other process. A standby that was killed
# leaves its .pid, and the system gives the number to another process in time. The launcher runs in a stand-in install
# with sockets in a temporary folder, a space in its path; the processes are this script's own.
set -euo pipefail
cd "$(dirname "$0")/.."
TOP="$(mktemp -d)"; TOP="$(cd "$TOP" && pwd -P)"
T="$TOP/a folder"
PIDS=""
trap '{ kill $PIDS; wait; } 2>/dev/null || true; rm -rf "$TOP"' EXIT
fails=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; fails=1; }

INST="$T/apksim-9.9.9"
mkdir -p "$INST/work/runtime" "$T/s" "$T/bin"
cp apksim "$INST/"
# apksim-client's `sock KEY FLAGS [N]`: the socket names, one for each slot.
cat > "$INST/work/runtime/apksim-client" <<CLIENT
#!/bin/bash
for ((i = 0; i < \${4:-1}; i++)); do echo "$T/s/apksim-standby-\${3:-none}-\$i.sock"; done
CLIENT
# A ps that says nothing of the process in the file "silent".
cat > "$T/bin/ps" <<PS
#!/bin/bash
[[ "\${!#}" == "\$(cat "$T/silent")" ]] && exit 1
exec /bin/ps "\$@"
PS
chmod +x "$INST/work/runtime/apksim-client" "$T/bin/ps"

# start PIDFILE SCRIPT ARG...: a process with that command line, which it has once its number is in the file. It runs
# until it is ended, however long a busy machine takes for the rest.
for name in apksim java other; do printf 'trap "exit 0" TERM\necho $$ > "$PIDFILE"\nwhile :; do sleep 0.2; done\n' > "$T/$name"; done
start() {
  PIDFILE="$1" bash "${@:2}" & PID=$!; PIDS="$PIDS $PID"
  until [[ -s "$1" ]]; do kill -0 "$PID"; sleep 0.05; done
}
# A standby as the launcher starts one, and as it is from then on: `bash APKSIM --standby SOCK`, then the JVM.
standby() { : > "$1"; start "$1.pid" "$T/apksim" --standby "$1" --no-network; }
jvm() { : > "$1"; start "$1.pid" "$T/java" -Xshare:auto "-Dapksim.standby=$1" dev.apksim.Main; }
artjvm() { : > "$1"; start "$1.pid" "$T/java" -Xshare:auto "-Dapksim.art.standby=$1" -jar art.jar; }
running() { kill -0 "$1" 2>/dev/null; }

standby "$T/s/apksim-standby-n-1.sock"; POOL=$PID
jvm "$T/s/apksim-standby-s-1.sock"; JVM=$PID
standby "$T/s/apksim-standby-nw3-0.sock"; WORKER=$PID
artjvm "$T/s/apksim-standby-a-0.sock"; ART=$PID
# The numbers of standbys that are gone, now those of processes that are none, one of them with the socket's name on its
# command line (its log is read), and of another socket's standby.
start "$T/other.pid" "$T/other"; OTHER=$PID
READ="$T/s/apksim-standby-nk-0.sock"
start "$READ.pid" "$T/other" -f "$READ.log"; READER=$PID
standby "$T/s/apksim-standby-elsewhere.sock"; ELSEWHERE=$PID
sleep 0 & GONE=$!; wait "$GONE"
echo "$OTHER" > "$T/s/apksim-standby-none-0.sock.pid"; echo "$OTHER" > "$T/s/apksim-standby-sw0-0.sock.pid"
echo "$ELSEWHERE" > "$T/s/apksim-standby-s-0.sock.pid"
echo "$GONE" > "$T/s/apksim-standby-b-0.sock.pid"; : > "$T/s/apksim-standby-k-0.sock.pid"
# One that ps does not answer for. Linux has /proc, and does not ask it.
SILENT="$T/s/apksim-standby-n-2.sock"
standby "$SILENT"; UNKNOWN=$PID; echo "$UNKNOWN" > "$T/silent"

rc=0; out="$(PATH="$T/bin:$PATH" APKSIM_HOME="$T/state" "$INST/apksim" --stop-standbys 2>&1)" || rc=$?
[[ $rc == 0 ]] && ok "exits 0" || bad "exit status $rc: $out"
stopped() { # WHAT PID: its number is said, and it ends, which can take a while on a busy machine
  if [[ $'\n'"$out"$'\n' != *$'\n'"stopped standby $2"$'\n'* ]]; then bad "$1 is not stopped: $out"; return; fi
  wait "$2" 2>/dev/null || true; ok "$1 is stopped"
}
stopped "a pool's standby" "$POOL"
stopped "one whose JVM runs" "$JVM"
stopped "a worker's standby" "$WORKER"
stopped "an ART engine's standby" "$ART"
running "$OTHER" && ok "a process that has a dead standby's number is left alone" || bad "a process that has a dead standby's number was ended"
running "$READER" && ok "so is one that reads the standby's log" || bad "a process that reads the standby's log was ended"
running "$ELSEWHERE" && ok "and the standby of another socket" || bad "the standby of another socket was ended"
lines=4 want=""
if [[ -r /proc/self/cmdline ]]; then
  stopped "a standby that ps does not know" "$UNKNOWN"; lines=5
else
  running "$UNKNOWN" && ok "a process that ps says nothing of is left alone" || bad "a process that ps says nothing of was ended"
  lines=5 want="apksim-standby-n-2.sock apksim-standby-n-2.sock.pid"
  [[ "$out" == *"not stopped: process $UNKNOWN "*"$SILENT"* ]] && ok "which is said" || bad "it does not say so: $out"
fi
[[ "$(wc -l <<< "$out")" -eq $lines ]] && ok "nothing else is said" || bad "it printed: $out"
left="$(cd "$T/s" && ls | grep -v elsewhere | tr '\n' ' ' || true)"
[[ "${left% }" == "$want" ]] && ok "of the sockets and .pid files only that one's stay" || bad "left: $left"
exit $fails
