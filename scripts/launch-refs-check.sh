#!/bin/bash
# Launches testapks/launch-refs-fixture and reads what its weak references held: the host's part of dev.apksim.LaunchRefs
# (a launch starts it, the idle trim leaves it, its time ends it and what it held is then collected), which the translator fixture weak-refs.dex calls by
# hand. Takes about 20 s. Needs scripts/build.sh. docs/internals/translator-and-caches.md.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
APKSIM_STANDBY=0 APKSIM_APK_AOT_AUTO=0 APKSIM_LOGCAT=1 "$ROOT/apksim" --headless --audio mute --no-network \
  "$ROOT/testapks/launch-refs-fixture/launch-refs.apk" > "$OUT/log" 2>&1 &
pid=$!
(sleep 120; kill "$pid") >/dev/null 2>&1 &
watchdog=$!
wait "$pid" || true
pkill -P "$watchdog" 2>/dev/null || true
kill "$watchdog" 2>/dev/null || true
bad=0
for want in "at 1 s: held" "after the idle trim: held" "the early one after the launch: gone" \
    "one made after the launch: gone"; do
  if grep -q "launchrefs.*$want" "$OUT/log"; then echo "ok   $want"
  else echo "FAIL expected '$want'"; bad=1; fi
done
[[ $bad == 0 ]] || { grep -E "launchrefs|Exception|Error" "$OUT/log" | head -10; tail -5 "$OUT/log"; }
exit $bad
