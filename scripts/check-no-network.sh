#!/bin/bash
# What an app under --no-network reaches (macOS only): loopback, and nothing else. Not a name through the Mac's
# resolver (a lookup carries data out by itself), not the Mac's own address on a network (the sandbox's `localhost`
# matches that too), whichever call asks, and not through one of the Mac's programs, which gets none of the preloads.
# scripts/no-network-probe.c stands in for the JVM (APKSIM_JAVA), in a stand-in install in a temporary folder, so it
# runs in the real profile with the real preload, for each way an app starts. Prints no address and no host name.
set -euo pipefail
[[ "$(uname -s)" == Darwin ]] || { echo "check-no-network: macOS only, skipped"; exit 0; }
cd "$(dirname "$0")/.."
T="$(mktemp -d)"; T="$(cd "$T" && pwd -P)"
SERVERS="" B=""
trap '{ kill $SERVERS; wait; } 2>/dev/null || true; rm -rf "$T" "$B"' EXIT
B="$(mktemp -d /private/tmp/com.google.chrome.for.testing.XXXXXX)"  # as a browser names its own (short: a socket's path)
fails=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; fails=1; }

INST="$T/apksim-9.9.9"
mkdir -p "$INST/scripts" "$INST/work/runtime/lib" "$INST/work/lib" "$T/home" "$T/tmp" "$T/jdk/bin" "$T/links"
cp apksim "$INST/"; cp scripts/use.sh scripts/launch-config.sh "$INST/scripts/"
printf '#!/bin/sh\n' > "$INST/work/runtime/apksim-client"; chmod +x "$INST/work/runtime/apksim-client"
if [[ -x work/runtime/apksim-browser ]]; then cp work/runtime/apksim-browser "$INST/work/runtime/"; else echo "skip browser-helper (scripts/build-native.sh)"; fi
: > "$INST/work/runtime/lib/stand-in.jar"; : > "$INST/work/apksim.jar"; : > "$T/app.apk"
clang -O1 -Wall -Werror -o "$T/jdk/bin/java" scripts/no-network-probe.c
clang -O2 -dynamiclib -o "$INST/work/runtime/libloopback.dylib" native/loopback.c
ln -s "$T/jdk" "$T/links/current"; ln -s ../links/current/bin/java "$T/links/java"

"$T/jdk/bin/java" serve "$T/port" & SERVERS=$!
for _ in $(seq 100); do [[ -s "$T/port" ]] && break; sleep 0.1; done
P="$(cat "$T/port")"
python3 - "$B/SingletonSocket" "$T/u.sock" <<'PY' &
import socket, sys, time
all = []
for path in sys.argv[1:]:
    s = socket.socket(socket.AF_UNIX); s.bind(path); s.listen(64); all.append(s)
time.sleep(300)
PY
SERVERS="$SERVERS $!"
for _ in $(seq 100); do [[ -S "$T/u.sock" ]] && break; sleep 0.1; done

cat > "$T/jdk/bin/tries" <<TRIES
loopback-tcp connect 127.0.0.1 $P
loopback-tcp6 connect ::1 $P
loopback-mapped connect ::ffff:127.0.0.1 $P
loopback-connectx connectx 127.0.0.1 $P
loopback-udp sendto 127.0.0.1 $P
loopback-udp6 sendmsg ::1 $P
loopback-name name localhost
unix-socket unix $T/u.sock
lan-tcp connect lan4 $P
lan-tcp6 connect lan6 $P
lan-mapped connect map4 $P
lan-connectx connectx lan4 $P
lan-connectx6 connectx lan6 $P
lan-unspec unspec lan4 $P
lan-udp sendto lan4 $P
lan-udp6 sendto lan6 $P
lan-sendmsg sendmsg lan4 $P
lan-oddto oddto lan4 $P
lan-oddmsg oddmsg lan4 $P
out-oddto oddto 192.0.2.1 9
out-oddmsg oddmsg 192.0.2.1 9
lan-tool tool lan4 $P
loopback-tool tool 127.0.0.1 $P
own-name name own
outside-name name example.com
resolver-socket unix /private/var/run/mDNSResponder
resolver-service mach com.apple.dnssd.service
download-service mach com.apple.nsurlsessiond
signin-service mach com.apple.SafariLaunchAgent
open-elsewhere may lsopen
browser-helper browser $INST/work/runtime/apksim-browser
browser-socket unix $B/SingletonSocket
no-curl flag -Dapksim.noCurl=true
loopback-only flag -Dapksim.loopbackOnly=true
TRIES

# run NAME=VALUE... -- ARGS...: what the probe says from where the JVM would be.
run() {
  local vars=()
  rm -f "$T/s.sock.pid"  # a standby claims its slot with it: free for each call
  while [[ "$1" != -- ]]; do vars+=("$1"); shift; done; shift
  env -i PATH="$PATH" HOME="$T/home" TMPDIR="$T/tmp" LANG=en_US.UTF-8 APKSIM_HOME="$T/state" APKSIM_STANDBY=0 \
    APKSIM_NO_DEFAULTS=1 APKSIM_JAVA="$T/jdk/bin/java" ${vars[@]+"${vars[@]}"} "$INST/apksim" "$@" 2>"$T/err" || echo "exit=$?"
}
# expect WAY OUTPUT LABEL ANSWER
expect() {
  local got; got="$(sed -n "s/^$3: //p" <<< "$2")"
  if [[ "$got" == none ]]; then echo "skip $1: $3 (none here)"
  elif [[ "$got" == "$4" ]]; then ok "$1: $3 $4"
  else bad "$1: $3 is '${got:-no answer}', wanted '$4'"; fi
}
LOOPBACK="loopback-tcp loopback-tcp6 loopback-mapped loopback-connectx loopback-udp loopback-udp6 loopback-name unix-socket"
LAN="lan-tcp lan-tcp6 lan-mapped lan-connectx lan-connectx6 lan-unspec lan-udp lan-udp6 lan-sendmsg lan-oddto lan-oddmsg out-oddto out-oddmsg lan-tool"
# What fetches an address for the app from outside the sandbox: a service of the Mac's, a program that LaunchServices
# starts (`open URL`, the Mac's browser), the instance's own browser.
OUTSIDE="resolver-socket resolver-service download-service signin-service open-elsewhere browser-helper"

# Without the option the same tries get through, so a refusal below is the option's doing.
out="$(run -- "$T/app.apk")"
for L in $LOOPBACK lan-tcp lan-connectx lan-unspec lan-udp lan-oddto lan-oddmsg lan-tool loopback-tool \
  resolver-socket resolver-service download-service signin-service browser-helper; do expect "no option" "$out" "$L" ok; done
expect "no option" "$out" open-elsewhere refused  # no profile lets an app ask LaunchServices (check-sandbox-open.sh)
expect "no option" "$out" browser-socket refused  # another instance's browser: nobody's
# A name only the network can answer (example.com: it needs one) shows a lookup that got out. This Mac's own .local
# name shows it too, unless /etc/hosts names it, as on GitHub's Mac runners: that file answers under the option as well
# (seen on macOS 15, with no packet sent). Neither says anything where it does not resolve without the option.
OWN="$(sed -n 's/^own-name: //p' <<< "$out")"
OUTNAME="$(sed -n 's/^outside-name: //p' <<< "$out")"
# A CI runner has a network, and without this name the check could pass having asked no resolver for one.
if [[ "$OUTNAME" != ok ]]; then
  if [[ -n "${CI:-}" ]]; then bad "no option: outside-name is '${OUTNAME:-no answer}', wanted 'ok' (CI has a network)"
  else echo "skip outside-name (it does not resolve here without the option either: no network)"; fi
fi
H="$(hostname)"
if [[ "$OWN" != ok ]]; then echo "skip own-name (it does not resolve here without the option either)"
elif awk -v n="${H%%.*}.local" '{ sub(/#.*/, "") } { for (i = 2; i <= NF; i++) if (tolower($i) == tolower(n)) f = 1 }
    END { exit !f }' /etc/hosts; then OWN=file; echo "skip own-name (/etc/hosts answers it)"; fi

expect "no option" "$out" no-curl missing
expect "no option" "$out" loopback-only missing

# The log of a CI run is public: no host name and no address in an error it prints.
scrub() {
  HN="${H%%.*}" perl -pe 's/\Q$ENV{HN}\E(\.[A-Za-z0-9-]+)*/HOST/gi; s/([0-9]{1,3}\.){3}[0-9]{1,3}/ADDR/g;
    s/[0-9a-fA-F]{0,4}(:[0-9a-fA-F]{0,4}){2,7}(%\w+)?/ADDR6/g' "$1"
}

# refill: an instance starts the next standby from inside its own sandbox (Standby.spawnNext), so that launcher builds no
# profile and must still give its JVM the rest. The probe, as the first JVM, runs it: by then libloopback has taken the
# preload out of its environment. Not through /bin/sh with the preload still there: where DYLD_* variables reach a system
# command (no System Integrity Protection, as on GitHub's Mac runners), dyld aborts an arm64e one on an arm64 library.
for W in cold standby refill link beam; do
  case "$W" in
    cold) out="$(run -- --no-network "$T/app.apk")" ;;
    standby) out="$(run -- --standby "$T/s.sock" --no-network)" ;;
    refill) printf '%s\n' "$INST/apksim" "$T/s.sock" > "$T/jdk/bin/refill"
      out="$(run -- --no-network "$T/app.apk")"
      [[ ! -e "$T/jdk/bin/refill" ]] || { bad "refill: the first JVM never ran"; rm "$T/jdk/bin/refill"; } ;;
    link) out="$(run APKSIM_JAVA="$T/links/java" -- --no-network "$T/app.apk")" ;;
    beam) out="$(run APKSIM_BEAM_SANDBOX=1 -- --no-network "$T/app.apk")" ;;
  esac
  # A way that answers nothing never reached the probe: its error says why. The log is public: no name, no address.
  [[ "$out" == *"loopback-tcp: "* ]] || { echo "$W said nothing (${out:-no output}):"; scrub "$T/err" | tail -20; }
  # A beamed instance has no loopback and no socket but the resolver's of its own (docs/beam.md "The beam sandbox").
  if [[ "$W" == beam ]]; then for L in loopback-tcp loopback-tcp6 unix-socket; do expect "$W" "$out" "$L" refused; done
  else for L in $LOOPBACK; do expect "$W" "$out" "$L" ok; done; fi
  for L in $LAN loopback-tool $OUTSIDE browser-socket; do expect "$W" "$out" "$L" refused; done
  # curl is one of those programs, so the JVM fetches an APK from a URL on loopback itself.
  expect "$W" "$out" no-curl ok
  expect "$W" "$out" loopback-only ok
  [[ "$OWN" != ok ]] || expect "$W" "$out" own-name refused
  [[ "$OUTNAME" != ok ]] || expect "$W" "$out" outside-name refused
done

# A window's JVM runs from its app shell, shells/N/NAME.app, whose path has the app's name in it: the profile allows
# loopback to a pattern of paths. The real apksim-client makes the shell, and the probe stands in for its program.
if [[ -x work/runtime/apksim-client ]]; then
  mkdir -p "$T/jdk/lib" "$T/state/shells/0/apksim.app/Contents/MacOS"
  : > "$T/jdk/lib/libjli.dylib"
  cp "$INST/work/runtime/apksim-client" "$T/client.stand-in"
  cp work/runtime/apksim-client "$INST/work/runtime/"
  cp "$T/jdk/bin/java" "$INST/work/runtime/apksim-app"
  # A try that only the shell's copy of the list has: what answers it ran from the shell.
  { cat "$T/jdk/bin/tries"; echo "from-shell connect 127.0.0.1 $P"; } > "$T/state/shells/0/apksim.app/Contents/MacOS/tries"
  out="$(run -- --no-network "$T/app.apk")"
  expect shell "$out" from-shell ok
  for L in $LOOPBACK; do expect shell "$out" "$L" ok; done
  for L in $LAN loopback-tool $OUTSIDE browser-socket; do expect shell "$out" "$L" refused; done
  rm "$INST/work/runtime/apksim-app"
  cp "$T/client.stand-in" "$INST/work/runtime/apksim-client"
else
  echo "skip shell (scripts/build-native.sh)"
fi

# InetAddress.getLocalHost() in the JVM: the JDK looks this Mac's name up, and without the resolver answers with the
# addresses of its interfaces, which are refused. The real JVM runs OwnNameCheck where Main would start: a stand-in
# sandbox-exec takes the launcher's profile, preloads and flag, and leaves the rest of its arguments.
JAVA="$(ROOT="$PWD"; source scripts/jdk.sh >/dev/null 2>&1; echo "$JDK")" || JAVA=""
if [[ -n "$JAVA" && -f work/apksim.jar ]]; then
  mkdir "$T/bin"
  cat > "$T/bin/sandbox-exec" <<STUB
#!/bin/bash
set -- "\$@"; profile="\$2"; shift 2; before=(); flag=()
while [[ "\$1" != */bin/java ]]; do before+=("\$1"); shift; done
java="\$1"
for a in "\$@"; do [[ "\$a" != -Dapksim.loopbackOnly=* ]] || flag=("\$a"); done
exec /usr/bin/sandbox-exec -p "\$profile" "\${before[@]}" "\$java" \${flag[@]+"\${flag[@]}"} -cp "$PWD/work/apksim.jar" dev.apksim.net.OwnNameCheck
STUB
  chmod +x "$T/bin/sandbox-exec"
  out="$(run PATH="$T/bin:$PATH" APKSIM_JAVA="$JAVA/bin/java" -- --no-network "$T/app.apk")"
  sed -E 's/^(ok  |FAIL) /&java: /' <<< "$out"
  [[ "$(grep -c '^ok ' <<< "$out")" == 2 && "$out" != *FAIL* ]] || { fails=1; scrub "$T/err"; }
else
  echo "skip java: getLocalHost (no JDK or work/apksim.jar here: scripts/build.sh)"
fi

# Without the library that tells loopback from the Mac's other addresses there is no --no-network: said, not skipped.
mv "$INST/work/runtime/libloopback.dylib" "$T/"
out="$(run -- --no-network "$T/app.apk")"
if [[ "$out" == exit=2 ]] && grep -q libloopback "$T/err"; then ok "without libloopback the launch stops and says why"
else bad "without libloopback --no-network launches anyway"; fi
out="$(run -- "$T/app.apk")"
expect "no option, no libloopback" "$out" loopback-tcp ok

[[ $fails -eq 0 ]] && echo "check-no-network: all passed"
exit $fails
