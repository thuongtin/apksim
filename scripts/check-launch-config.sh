#!/bin/bash
# Saved launch options: the loader block of the launcher (between its two marker comments) and scripts/launch-config.sh,
# in a temporary config folder. Nothing is launched.
set -euo pipefail
cd "$(dirname "$0")/.."
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
export APKSIM_CONFIG_DIR="$T/c" HOME="$T/h"
fail() { echo "FAIL: $*" >&2; exit 1; }
C=scripts/launch-config.sh
$C "$T/c" set --anim-scale 0.5 --window "hidden x" >/dev/null
$C "$T/c" set fast --appearance dark --window front >/dev/null
$C "$T/c" set 'bad name' --x 2>/dev/null && fail "bad name accepted"
$C "$T/c" set --config x 2>/dev/null && fail "--config saved"
[[ "$($C "$T/c" list | tr '\n' ' ')" == "defaults fast " ]] || fail list
# The launcher's loader, run as a function over the real text.
{ echo 'STANDBY_SOCK=""; load() {'; sed -n '/^# Saved launch options (docs/,/^# A team.s default device/p' apksim | sed '$d'; echo 'printf "%s|" "$@"; echo; }'; echo 'load "$@"'; } > "$T/load.sh"
run() { bash "$T/load.sh" "$@"; }
[[ "$(run --activity A "path with space.apk")" == "--anim-scale|0.5|--window|hidden x|--activity|A|path with space.apk|" ]] || fail "defaults first"
[[ "$(run --config fast --window back a.apk)" == "--anim-scale|0.5|--window|hidden x|--appearance|dark|--window|front|--window|back|a.apk|" ]] || fail "config then command line"
[[ "$(run --no-defaults a.apk)" == "a.apk|" ]] || fail "--no-defaults"
run --config nope a.apk 2>/dev/null && fail "missing config accepted"
[[ "$(run a.apk)" == "--anim-scale|0.5|--window|hidden x|a.apk|" ]] || fail "one argument"
printf -- "--headless \r\n" >> "$T/c/defaults.conf"
[[ "$(run a.apk)" == *"--headless|a.apk|" ]] || fail "trailing whitespace"
APKSIM_NO_DEFAULTS=1 bash "$T/load.sh" a.apk | grep -qx "a.apk|" || fail "APKSIM_NO_DEFAULTS"
$C "$T/c" set fast --plugin service.jar 2>/dev/null && fail "--plugin saved"
echo "--plugin service.jar" >> "$T/c/defaults.conf"
run a.apk 2>/dev/null && fail "plugin from defaults"
# The launcher itself: a plugin's property is refused wherever it is not --plugin on the command line. The APK does not exist.
no_plugin() {
  local out
  out="$("$@" "$T/none.apk" 2>&1)" && fail "a plugin was accepted: $*"
  [[ "$out" == *"cannot select a plugin"* ]] || fail "not refused as a plugin: $*: $out"
}
P=-Dapksim.plugin.0=/x.jar
no_plugin ./apksim --no-defaults --jvm "$P"
for V in JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS; do
  no_plugin env "$V=-Xmx1g $P" ./apksim --no-defaults
  no_plugin env "$V=$P" ./apksim --standby "$T/sock"
done
echo "--jvm $P" > "$T/c/defaults.conf"
no_plugin ./apksim --headless
echo "launch-config: ok"
