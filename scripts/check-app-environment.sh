#!/bin/bash
# What of the launching shell's environment reaches an app: only the variables the launcher names (app_env_ok in
# `apksim`), whatever the way in (a cold launch, a standby's boot, a beamed instance), and those a launch passes with
# --env or APKSIM_PASS_ENV. An app reads its process's environment (System.getenv, environ, /proc/self/environ on
# Linux), so a token exported in a shell or a CI job would otherwise be every app's to read.
# The launcher runs as far as its exec of the JVM (APKSIM_SANDBOX_TEST runs `env` there instead), from a stand-in
# install in a temporary folder, with made-up variables. Also checks the list itself against what the code reads.
# Every variable here is a stand-in: nothing of the caller's environment is printed.
set -euo pipefail
cd "$(dirname "$0")/.."
T="$(mktemp -d)"; T="$(cd "$T" && pwd -P)"
trap 'rm -rf "$T"' EXIT
fails=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; fails=1; }
has() { if grep -qxF -- "$3" <<< "$2"; then ok "$1"; else bad "$1: no '$3' in: $(names "$2")"; fi; }
hasnt() { if grep -qF -- "$3" <<< "$2"; then bad "$1: '$3' got through"; else ok "$1"; fi; }
names() { sed -n 's/^\([^= ]*\)=.*/\1/p' <<< "$1" | tr '\n' ' '; }

# A folder the launcher runs as far as its sandbox: a library to link, an APK to name, and a client that finds no
# standby, so it hands a launch back to the launcher in the same process as apksim-client.c does (RELAUNCH_PROBE is what
# then runs in the JVM's place), and names the pool's slot and says so when asked to boot a standby.
INST="$T/apksim-9.9.9"
mkdir -p "$INST/scripts" "$INST/work/runtime/lib" "$INST/work/lib" "$T/home" "$T/tmp"
cp apksim "$INST/"; cp scripts/use.sh scripts/launch-config.sh "$INST/scripts/"
cat > "$INST/work/runtime/apksim-client" <<'CLIENT'
#!/bin/bash
case "${1:-}" in
  sock) echo "$TMPDIR/pool.sock" ;;
  detach) echo "a standby boots" ;;
  launch)
    launcher="$2"
    for part in options arguments; do while [[ "$1" != -- ]]; do shift; done; shift; done
    export APKSIM_STANDBY=cold APKSIM_SANDBOX_TEST="$RELAUNCH_PROBE"
    exec "$launcher" "$@" ;;
esac
CLIENT
chmod +x "$INST/work/runtime/apksim-client"
: > "$INST/work/runtime/lib/stand-in.jar"; : > "$INST/work/apksim.jar"; : > "$T/app.apk"

# launch NAME=VALUE... -- ARGS...: `env` where the JVM would start, from a shell holding stand-ins of every kind: a
# plain token, apksim's own secrets, an agent's, names no shell can hold (npm's), and an exported bash function.
launch() {
  local vars=()
  rm -f "$T/s.sock.pid"  # a standby claims its slot with it: free for each call
  while [[ "$1" != -- ]]; do vars+=("$1"); shift; done; shift
  env -i PATH="$PATH" HOME="$T/home" TMPDIR="$T/tmp" LANG=en_US.UTF-8 TZ=Etc/UTC \
    APKSIM_HOME="$T/state" APKSIM_STANDBY=0 APKSIM_NO_DEFAULTS=1 APKSIM_HEAP_TRIM=0 \
    LEAK_TOKEN=canary0-plain AWS_SECRET_ACCESS_KEY=canary0-cloud CI=canary0-ci SSH_AUTH_SOCK=canary0-agent \
    APKSIM_SERVE_TOKEN=canary0-serve APKSIM_BRIDGE_TOKEN=canary0-bridge APKSIM_NOT_A_SWITCH=canary0-unknown-switch \
    'npm_config_//registry.example/:_authToken=canary0-npm' 'a.dotted-name=canary0-dotted' 'BASH_FUNC_leaky%%=() { echo canary0-function; }' \
    'LEAK_LINES=one
canary0-second-line=x' https_proxy=http://canary0-proxy.example:3128 \
    ${vars[@]+"${vars[@]}"} APKSIM_SANDBOX_TEST="${PROBE-env}" "$INST/apksim" "$@" 2>"$T/err" || echo "exit=$?"
}

ways() {
  if [[ "$1" == cold ]]; then launch -- "$T/app.apk"
  elif [[ "$1" == standby ]]; then launch -- --standby "$T/s.sock"
  elif [[ "$1" == beam-standby ]]; then launch APKSIM_BEAM_SANDBOX=1 APKSIM_BEAM_ENV='BEAM_VAR=beam value' -- --standby "$T/s.sock"
  elif [[ "$1" == no-sandbox ]]; then launch -- --no-sandbox "$T/app.apk"
  elif [[ "$1" == no-device-paths ]]; then launch APKSIM_DEVICE_PATHS=0 -- "$T/app.apk"
  else launch APKSIM_BEAM_SANDBOX=1 APKSIM_BEAM_ENV=$'BEAM_VAR=beam value\x1fSERVE=1' APKSIM_BEAM_ENV_TAG=12 -- "$T/app.apk"; fi
}
WAYS="cold standby no-sandbox no-device-paths"
[[ "$(uname -s)" == Darwin ]] && WAYS="$WAYS beam beam-standby"
for W in $WAYS; do
  out="$(ways "$W")"
  has "$W: HOME is still there" "$out" "HOME=$T/home"
  has "$W: the time zone is" "$out" "TZ=Etc/UTC"
  has "$W: the state folder is" "$out" "APKSIM_HOME=$T/state"
  has "$W: a switch the runtime reads is" "$out" "APKSIM_HEAP_TRIM=0"
  hasnt "$W: nothing else of the shell is" "$out" "canary0-"
  [[ "$W" == beam* ]] && has "$W: its owner's variables are" "$out" "BEAM_VAR=beam value"
  [[ "$W" == beam ]] && has "beam: whatever their names" "$out" "SERVE=1"
done

# Storage reads this by constant, not by a literal getenv the census below can see.
out="$(launch APKSIM_APK_AOT_SLOTS=apkaot-1/slots-2 -- --data-slots apkaot "$T/app.apk")"
has "a training launch receives its private slot directory" "$out" "APKSIM_APK_AOT_SLOTS=apkaot-1/slots-2"

# Variables a launch passes on purpose.
out="$(launch BASE=mine -- --env LEAK_TOKEN --env 'GIVEN=a b=c' --env GIVEN2=x --env GIVEN2=y "$T/app.apk")"
has "--env NAME passes the shell's value" "$out" "LEAK_TOKEN=canary0-plain"
has "--env NAME=VALUE passes that value" "$out" "GIVEN=a b=c"
has "the last --env of a name wins" "$out" "GIVEN2=y"
out="$(launch -- --env LEAK_TOKEN=saved --env LEAK_TOKEN --env NOT_SET_HERE=saved --env NOT_SET_HERE "$T/app.apk")"
has "a later --env NAME wins over an earlier value: the shell's" "$out" "LEAK_TOKEN=canary0-plain"
hasnt "or none, for a variable the shell has not" "$out" "NOT_SET_HERE"
hasnt "--env passes nothing else" "$out" "canary0-cloud"
out="$(launch APKSIM_PASS_ENV='LEAK_TOKEN, CI' -- "$T/app.apk")"
has "APKSIM_PASS_ENV passes the variables it names" "$out" "LEAK_TOKEN=canary0-plain"
has "APKSIM_PASS_ENV takes several" "$out" "CI=canary0-ci"
hasnt "APKSIM_PASS_ENV passes nothing else" "$out" "canary0-cloud"
out="$(launch APKSIM_PASS_ENV='LEAK_TOKEN' -- --env LEAK_TOKEN=typed "$T/app.apk")"
has "a value typed with --env wins over APKSIM_PASS_ENV" "$out" "LEAK_TOKEN=typed"
out="$(launch APKSIM_PASS_ENV=LEAK_TOKEN -- --standby "$T/s.sock")"
has "a standby boots with APKSIM_PASS_ENV set" "$out" "HOME=$T/home"
hasnt "a standby takes no APKSIM_PASS_ENV: any app may get it" "$out" "canary0-"
if [[ "$(uname -s)" == Darwin ]]; then
  out="$(launch APKSIM_PASS_ENV=LEAK_TOKEN APKSIM_BEAM_SANDBOX=1 -- "$T/app.apk")"
  hasnt "nor does a beamed instance" "$out" "canary0-"
fi
out="$(launch -- --env NOT_SET_HERE "$T/app.apk")"
has "--env of an unset variable launches" "$out" "HOME=$T/home"
if grep -q NOT_SET_HERE "$T/err"; then ok "and says so"; else bad "--env of an unset variable is silent"; fi
for V in APKSIM_HOME=/x DYLD_INSERT_LIBRARIES=/x LD_PRELOAD=/x JAVA_TOOL_OPTIONS=-Xmx1g 1BAD=x 'A B=x' '' '=x' 'X-Y'; do
  out="$(launch -- --env "$V" "$T/app.apk")"
  if [[ "$out" == exit=2 ]]; then ok "--env refuses '$V'"; else bad "--env took '$V'"; fi
done
# The launcher's own shell variables overwrite an exported one of the same name: refused, not passed with a wrong value.
out="$(launch BASE=mine -- --env ROOT "$T/app.apk")"
if [[ "$out" == exit=2 ]] && grep -q 'ROOT=VALUE' "$T/err"; then ok "--env ROOT (a name the launcher uses) asks for NAME=VALUE"; else bad "--env ROOT was taken"; fi
out="$(launch -- --env ROOT=mine "$T/app.apk")"
has "--env ROOT=VALUE is passed" "$out" "ROOT=mine"
out="$(launch -- --bundles "$T/bundles" --env GIVEN=canary0-typed "$T/app.apk")"
has "--env with --bundles launches" "$out" "GIVEN=canary0-typed"

# An APK from a URL: curl still gets the proxy, by a file only this user reads, which the JVM reads and deletes.
out="$(PROBE='env; for f in "$APKSIM_HOME"/tmp/*/download-env.*; do ls -l "$f"; sed "s/^/file: /" "$f"; done' launch -- https://example.invalid/app.apk)"
has "a URL launch hands the proxy to the download" "$out" "file: https_proxy=http://canary0-proxy.example:3128"
if grep -q '^-rw------- .*download-env' <<< "$out"; then ok "in a file only this user reads"; else bad "the download-env file's mode"; fi
hasnt "and not to the app" "$(grep -v '^file: ' <<< "$out")" "canary0-"

# With no standby the client starts the launcher again in the same process, so in the same scratch folder: the first
# round's file is not left there for the app.
out="$(PROBE='' launch APKSIM_STANDBY=1 RELAUNCH_PROBE='for f in "$APKSIM_HOME"/tmp/$$/download-env.*; do sed "s/^/file: /" "$f"; done' -- https://example.invalid/app.apk)"
if [[ "$(grep -c '^file: https_proxy=' <<< "$out")" == 1 ]]; then ok "a launch the client hands back leaves one such file, the one Main deletes"
else bad "a launch the client hands back: $(grep -c '^file: https_proxy=' <<< "$out" || true) download-env files, wanted 1"; fi

# With APKSIM_PASS_ENV every launch is cold: serve and `apksim os` ask for a standby all the same, and none boots.
out="$(launch -- --spawn-standby "" 1)"
has "a standby boots when asked for" "$out" "a standby boots"
out="$(launch APKSIM_PASS_ENV=LEAK_TOKEN -- --spawn-standby "" 1)"
hasnt "none with APKSIM_PASS_ENV, which no launch would take" "$out" "a standby boots"
out="$(launch APKSIM_PASS_ENV=LEAK_TOKEN -- --spawn-standby b 1)"
has "but beam's does, as its launches do not read it" "$out" "a standby boots"

# instrument.py keeps a value typed with --env off the command lines that last: its own (`ps` shows it for the whole
# suite) and each launcher's. The value travels in APKSIM_ENV_VALUE_<NAME>, which the launcher turns back into the pair.
out="$(launch APKSIM_ENV_VALUE_GIVEN='a b=c' -- --env GIVEN "$T/app.apk")"
has "--env NAME takes the value instrument.py carried" "$out" "GIVEN=a b=c"
hasnt "and the app does not get the carrier" "$out" "APKSIM_ENV_VALUE_"
RUNNER="$T/runner"
mkdir -p "$RUNNER/scripts"; cp scripts/*.py "$RUNNER/scripts/"
cat > "$RUNNER/apksim" <<'FAKE'
#!/bin/bash
# A launcher that only notes its parent's command line (instrument.py's), its own, and what it was carried.
{ echo "runner: $(ps -ww -o args= -p "$PPID")"; echo "launcher: $*"; echo "carried: ${APKSIM_ENV_VALUE_GIVEN-none}"; } >> "$SEEN"
exit 1
FAKE
chmod +x "$RUNNER/apksim"; : > "$T/test.apk"
# runner ARGS...: instrument.py against that launcher, its (failing) suite's output dropped.
runner() {
  : > "$T/seen"
  env -i PATH="$PATH" HOME="$T/home" TMPDIR="$T/tmp" SEEN="$T/seen" python3 "$RUNNER/scripts/instrument.py" \
    "$T/app.apk" "$T/test.apk" --prepare off "$@" >"$T/err" 2>&1 || true
  cat "$T/seen"
}
out="$(runner -- --env GIVEN=canary1-typed)"
has "instrument.py starts the launcher" "$out" "carried: canary1-typed"
hasnt "with no value on its own command line" "$(grep '^runner: ' <<< "$out")" "canary1-"
hasnt "nor on the launcher's" "$(grep '^launcher: ' <<< "$out")" "canary1-"
out="$(runner -- --env GIVEN=canary1-old --env GIVEN=canary1-new)"
has "the last --env of a name still wins" "$out" "carried: canary1-new"
out="$(runner -- --env GIVEN=canary1-old --env GIVEN)"
has "a later --env NAME is still the shell's" "$out" "carried: none"
hasnt "the earlier value is on no command line" "$out" "canary1-"
out="$(runner --apksim "$RUNNER/apksim" -- --env GIVEN=canary1-typed)"
has "another --apksim (a container's) gets NAME=VALUE, as before" "$(grep '^launcher: ' <<< "$out")" \
  "$(grep '^launcher: ' <<< "$out" | grep -F -- '--env GIVEN=canary1-typed' || echo 'no value')"
out="$(runner --ap="$RUNNER/apksim" -- --env GIVEN=canary1-typed)"
has "also when --apksim is abbreviated" "$(grep '^launcher: ' <<< "$out")" \
  "$(grep '^launcher: ' <<< "$out" | grep -F -- '--env GIVEN=canary1-typed' || echo 'no value')"

# --suites: the command line's options come first, so a suite's own --env wins, also a bare one (the shell's value).
printf 'shell: %s %s -- --env GIVEN\n' "$T/app.apk" "$T/test.apk" > "$T/suites.txt"
printf 'common: %s %s\n' "$T/app.apk" "$T/test.apk" >> "$T/suites.txt"
: > "$T/seen"
env -i PATH="$PATH" HOME="$T/home" TMPDIR="$T/tmp" SEEN="$T/seen" python3 "$RUNNER/scripts/instrument.py" \
  --suites "$T/suites.txt" --prepare off -- --env GIVEN=canary1-common >"$T/err" 2>&1 || true
out="$(cat "$T/seen")"
has "--suites: a suite's bare --env NAME is the shell's, over the common value" "$out" "carried: none"
has "and a suite without one has the common value" "$out" "carried: canary1-common"
hasnt "which is on no command line" "$(grep -e '^runner: ' -e '^launcher: ' <<< "$out")" "canary1-"
: > "$T/seen"
env -i PATH="$PATH" HOME="$T/home" TMPDIR="$T/tmp" SEEN="$T/seen" python3 "$RUNNER/scripts/instrument.py" \
  --suites "$T/suites.txt" --prepare off -- --env 'GIVEN=canary1-{suite}' >"$T/err" 2>&1 || true
has "--suites: {suite} in a common value is the suite's name" "$(cat "$T/seen")" "carried: canary1-common"

# droidsim's engine refuses --env by name, so it is handed no value: its process's arguments show in `ps` too.
mkdir -p "$T/bin"; printf '#!/bin/bash\necho "engine: $*"\n' > "$T/bin/python3"; chmod +x "$T/bin/python3"
out="$(launch PATH="$T/bin:$PATH" -- --engine droidsim --env GIVEN=canary1-typed "$T/app.apk")"
if grep -q '^engine: .*--env GIVEN ' <<< "$out"; then ok "droidsim's engine still sees --env"; else bad "droidsim's engine: no --env GIVEN"; fi
hasnt "but no value of it" "$out" "canary1-"

# The list against the code: each variable the runtime or its native libraries read is passed, or named here with why
# it is not. (serve's own process is not an app's: its launcher exec is before the filter.) Only names written out in
# the getenv call are found.
#   APKSIM_COLD_WHY_LOG, APKSIM_RESTART: the client's, before there is a JVM (the launcher unsets the second).
#   APKSIM_SECRETS_KEY_FILE: where the key is, not the app's to know (`apksim rec secrets` reads it). DYLD_INSERT_LIBRARIES, APKSIM_TMPFILE_DIR: the launcher sets its own after
#   the filter.
#   APKSIM_SHELLS: the client's, where a standby's app shell is (the launcher exports it just before the client).
#   CI, OPUSENC_MIN_SNR: read by checks, not by an instance.
#   DISPLAY: the Linux WebView's X server (native/linux/webview_linux.c), which starts an Xvfb of its own without one.
#   BROWSER: CrashReport's opening of an issue page, which this fork never reaches (fork/changes/no-crash-questions.md).
#   ANDROID_ROOT: the app's own native code asks for it, and the shim answers /system (bionic_common.c, a comment).
LIST=" $(sed -n '/^app_env_ok()/,/^}/p' apksim | sed 's/#.*//' | grep -oE '[A-Za-z_][A-Za-z0-9_]*[|)]' | tr -d '|)' | tr '\n' ' ') "
NOT_PASSED=" ANDROID_ROOT APKSIM_COLD_WHY_LOG BROWSER APKSIM_RESTART APKSIM_SECRETS_KEY_FILE APKSIM_SHELLS APKSIM_TMPFILE_DIR CI DISPLAY DYLD_INSERT_LIBRARIES OPUSENC_MIN_SNR "
missing=""
for V in $(grep -rhoE 'getenv\("[A-Za-z_0-9]+"\)' --include='*.java' --include='*.c' --include='*.m' --include='*.h' --include='*.cpp' --exclude-dir=serve runtime/src/main/java native \
    | sed 's/.*"\(.*\)".*/\1/' | sort -u); do
  [[ "$LIST" == *" $V "* || "$NOT_PASSED" == *" $V "* ]] || missing="$missing $V"
done
if [[ -z "$missing" ]]; then ok "every variable the runtime reads is on the launcher's list"
else bad "the runtime reads$missing: add to app_env_ok in apksim, or to NOT_PASSED here with why"; fi

[[ $fails -eq 0 ]] && echo "check-app-environment: all passed"
exit $fails
