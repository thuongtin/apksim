#!/bin/bash
# The default engine stays the default: nothing but an explicit --engine art runs an APK in upstream's ART interpreter
# (docs/art.md), which is not apksim's sandbox. Also what a launch that asks for it is told, and refused.
# The launcher runs from a stand-in install in a temporary folder: the default engine as far as its sandbox
# (APKSIM_SANDBOX_TEST runs `echo` there), the ART engine into a stand-in java that prints what it was given. With
# work/art.jar built and a JDK for it, the engine's own refusals are checked too.
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$(pwd -P)"
T="$(mktemp -d)"; T="$(cd "$T" && pwd -P)"
trap 'rm -rf "$T"' EXIT
fails=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; fails=1; }
has() { if grep -qF -- "$3" <<< "$2"; then ok "$1"; else bad "$1: no '$3' in: $2"; fi; }
hasnt() { if grep -qF -- "$3" <<< "$2"; then bad "$1: '$3' in: $2"; else ok "$1"; fi; }

INST="$T/apksim-9.9.9"
mkdir -p "$INST/scripts" "$INST/work/runtime/lib" "$INST/work/lib" "$INST/art" "$T/home" "$T/tmp" "$T/config"
cp apksim "$INST/"; cp scripts/use.sh scripts/launch-config.sh scripts/art-sandbox.sh "$INST/scripts/"
cp art/jvm*.options "$INST/art/"
: > "$INST/work/runtime/lib/stand-in.jar"; : > "$INST/work/apksim.jar"; : > "$INST/work/art.jar"; : > "$T/app.apk"
mkdir -p "$T/jdk/bin" "$T/jdk/lib"; : > "$T/jdk/lib/modules"  # the ART sandbox asks for a JDK's java
cat > "$T/jdk/bin/java" <<'JAVA'
#!/bin/sh
echo "ART-JAVA $*"
/usr/bin/env
JAVA
chmod +x "$T/jdk/bin/java"

# run NAME=VALUE... -- ARGS...: both streams of the launcher, and `exit=N` when it refused.
run() {
  local vars=()
  while [[ "$1" != -- ]]; do vars+=("$1"); shift; done; shift
  env -i PATH="$PATH" HOME="$T/home" TMPDIR="$T/tmp" LANG=en_US.UTF-8 TZ=Etc/UTC APKSIM_HOME="$T/state" \
    APKSIM_CONFIG_DIR="$T/config" APKSIM_STANDBY=0 APKSIM_HEAP_TRIM=0 APKSIM_JAVA="$T/jdk/bin/java" LEAK_TOKEN=canary0-plain \
    APKSIM_SANDBOX_TEST='echo default-engine' ${vars[@]+"${vars[@]}"} "$INST/apksim" "$@" 2>&1 || echo "exit=$?"
}
# The ART engine runs APKSIM_SANDBOX_TEST in place of its java too: its launches go without it.
art() { run APKSIM_SANDBOX_TEST= "$@"; }
default() {  # LABEL RUN-ARGS...
  local label="$1" out; shift
  out="$(run "$@")"
  has "$label: the default engine" "$out" "default-engine"
  hasnt "$label: not the ART engine" "$out" "ART-JAVA"
}
refused() {  # LABEL WORDS RUN-ARGS...
  local label="$1" words="$2" out; shift 2
  out="$(run "$@")"
  has "$label is refused" "$out" "$words"
  has "$label stops the launch" "$out" "exit=2"
  hasnt "$label runs nothing" "$out" "ART-JAVA"
  hasnt "$label runs nothing else" "$out" "default-engine"
}

default "a plain launch" -- "$T/app.apk"
default "ENGINE in the environment" ENGINE=art -- "$T/app.apk"
default "APKSIM_ENGINE in the environment" APKSIM_ENGINE=art -- "$T/app.apk"
default "--engine apksim" -- --engine apksim "$T/app.apk"
default "the last --engine" -- --engine art --engine apksim "$T/app.apk"
printf -- '--headless\n' > "$T/config/defaults.conf"
default "saved defaults" -- "$T/app.apk"
mkdir -p "$T/config/configs"; printf -- '--headless\n' > "$T/config/configs/plain.conf"
default "a named config without an engine" -- --config plain "$T/app.apk"

printf -- '--engine art\n' > "$T/config/defaults.conf"
refused "--engine in the saved defaults" "not allowed in the defaults" -- "$T/app.apk"
rm "$T/config/defaults.conf"
refused "saving --engine in the defaults" "not in the defaults" -- config set --engine art
for opt in '--ez key true' '--webview offline' '--allow-native' '--translate-arm64'; do
  # shellcheck disable=SC2086
  refused "$opt without --engine art" "--engine art" -- $opt "$T/app.apk"
done
for sub in instance; do
  refused "apksim $sub --engine art" "not supported by the droidsim engine or the art engine" -- "$sub" --engine art x "$T/app.apk"
  has "apksim $sub --engine art says where --engine goes" "$(run -- "$sub" --engine art x "$T/app.apk")" \
    "--engine goes with a plain launch: apksim --engine droidsim APP.apk, or --engine art"
done
# serve, os and beam take --engine art from their own command line (docs/serve.md, docs/beam.md): never droidsim, and
# never from a saved default.
refused "apksim serve --engine droidsim" "not supported by the droidsim engine" -- serve --engine droidsim "$T/app.apk"
refused "apksim os --engine droidsim" "not supported by the droidsim engine" -- os --engine droidsim "$T/app.apk"
printf -- '--engine art\n' > "$T/config/defaults.conf"
out="$(run -- serve --apps "$T/app.apk")"
has "serve with --engine art in the saved defaults: serve runs" "$out" "dev.apksim.serve.Serve"
hasnt "serve with --engine art in the saved defaults: not ART" "$out" "--engine"
rm "$T/config/defaults.conf"
refused "a beamed ART instance that asks for native code" "ART requires a cold launch" APKSIM_BEAM_SANDBOX=1 -- --engine art --allow-native "$T/app.apk"

out="$(art APKSIM_OWNER=someone -- --engine art --headless "$T/app.apk")"
has "--engine art: the ART engine" "$out" "ART-JAVA"
hasnt "--engine art: not the default engine" "$out" "default-engine"
if [[ "$(uname)" == Darwin ]]; then
  has "--engine art says its sandbox is not apksim's" "$out" "in its own sandbox, not apksim's"
  has "--engine art: the Mac sandbox is on" "$out" "-Dapksim.sandbox=true"
  out="$(art APKSIM_OWNER=someone -- --engine art --no-sandbox --headless "$T/app.apk")"
  has "--engine art --no-sandbox typed says there is none" "$out" "outside any sandbox"
  hasnt "--engine art --no-sandbox typed: no sandbox" "$out" "-Dapksim.sandbox=true"
  out="$(art APKSIM_OWNER=someone -- --engine art --headless "$T/app.apk")"
else
  has "--engine art says it has no sandbox" "$out" "outside any sandbox"
fi
has "--engine art: what the engine reads stays" "$out" "APKSIM_OWNER=someone"
hasnt "--engine art: the shell's other variables do not" "$out" "canary0-"
hasnt "--engine art: no names of passed variables without any" "$out" "apksim.env.given"
hasnt "--engine art: nothing about --device without it" "$out" "--device sets"
out="$(art APKSIM_PASS_ENV=LEAK_TOKEN -- --engine art --device pixel-9 "$T/app.apk")"
has "--engine art --device says what it does not set" "$out" "--device sets the screen only"
has "--engine art: APKSIM_PASS_ENV passes what it names" "$out" "LEAK_TOKEN=canary0-"
has "--engine art: and tells the engine the name" "$out" "-Dapksim.env.given=LEAK_TOKEN"
out="$(art APKSIM_OWNER=someone -- --engine art --env TYPED=a --env LEAK_TOKEN "$T/app.apk")"
has "--engine art --env NAME=VALUE passes the value" "$out" "TYPED=a"
has "--engine art --env NAME passes the shell's value" "$out" "LEAK_TOKEN=canary0-"
has "--engine art --env: both names" "$out" "-Dapksim.env.given=TYPED,LEAK_TOKEN"
has "--engine art --env: what the engine reads stays" "$out" "APKSIM_OWNER=someone"
hasnt "--engine art --env: nothing else of the shell" "$out" "canary0-cloud"
out="$(art -- --engine art --env 'TYPED=two words' --env LEAK_TOKEN --ez 'a key' true "$T/app.apk")"
line="$(grep '^ART-JAVA' <<< "$out")"
hasnt "--engine art --env: no value on the engine's command line" "$line" "two words"
hasnt "--engine art --env: no pair on the engine's command line" "$line" "--env "
has "--engine art --env: the other arguments stay" "$line" "--engine art --ez a key true $T/app.apk"
has "--engine art --env: and the app's value is in its environment" "$out" "TYPED=two words"
hasnt "--engine art: nothing about a proxy without one" "$out" "APKSIM_BROWSER_PROXY"
out="$(art APKSIM_BROWSER_PROXY=http://127.0.0.1:9 -- --engine art "$T/app.apk")"
has "--engine art says APKSIM_BROWSER_PROXY is ignored" "$out" "APKSIM_BROWSER_PROXY is ignored"
refused "--engine art --webview on with APKSIM_BROWSER_PROXY" "would connect past it" \
  APKSIM_SANDBOX_TEST= APKSIM_BROWSER_PROXY=http://127.0.0.1:9 -- --engine art --webview on "$T/app.apk"
for opts in '--webview offline' '--webview on --no-network'; do
  # shellcheck disable=SC2086
  has "--engine art $opts starts with APKSIM_BROWSER_PROXY" \
    "$(art APKSIM_BROWSER_PROXY=http://127.0.0.1:9 -- --engine art $opts "$T/app.apk")" "ART-JAVA"
done

# Nothing that opens an app for the user names another engine: instances, the manager app, Finder.
if out="$(grep -rnE -- '--engine|art\.jar' scripts/instance.py scripts/finder.sh manager/Sources)"; then
  bad "an app-opening path names an engine: $out"
else
  ok "instances, the manager and Finder name no engine"
fi

# The commands that take --engine themselves (the launcher refuses one before their names) start on apksim's own.
for cmd in mcp instrument maestro; do
  lines="$(grep -F 'add_argument("--engine"' "scripts/$cmd.py" || true)"
  if [[ -n "$lines" ]] && ! grep -qvF 'default="apksim"' <<< "$lines"; then
    ok "apksim $cmd: the default engine unless --engine says otherwise"
  else
    bad "apksim $cmd: --engine does not default to apksim: $lines"
  fi
done

# The engine's own refusals: what the launcher hands it and it does not do.
JAVA=""
source scripts/art-jdk.sh
if [[ -r work/art.jar ]] && find_art_jdk "$ROOT" 2>/dev/null; then
  JAVA="${ART_JDK:+$ART_JDK/bin/}java"
  for opt in --data-slot --phone --no-sim --identity-seed --proc-maps --translate-library --google-sign-in \
             --lock-display --window-cascade; do
    out="$("$JAVA" @art/jvm.options "-Dapksim.state=$T/state" -jar work/art.jar --headless "$opt" x "$T/app.apk" 2>&1)" && out="$out (exit 0)"
    has "the ART engine refuses $opt" "$out" "$opt: not supported by the art engine"
  done
  out="$("$JAVA" @art/jvm.options "-Dapksim.state=$T/state" -jar work/art.jar --headless --env A=b "$T/app.apk" 2>&1)" && out="$out (exit 0)"
  has "the ART engine takes --env only from the launcher" "$out" "--env is read by the apksim launcher"
else
  echo "skip the ART engine's own refusals: no work/art.jar or JDK for it (scripts/build-art.sh)"
fi
exit "$fails"
