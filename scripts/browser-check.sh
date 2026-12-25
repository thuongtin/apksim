#!/bin/bash
# An instance's own browser (docs/internals/browser.md), for real: two instances of testapks/browser-fixture against a
# local site. Cookies apart and kept over a restart, an OAuth sign-in (state and PKCE checked) back through a custom
# scheme and an https App Link, a closed page, a link opened for a result, and a proxy: every connection through it, and
# none when it is down. Headless, about 40 s. Needs a Mac, `apksim browser install`, and the Android SDK (platform 35, build-tools 36).
#   scripts/browser-check.sh [--keep DIR]    # DIR keeps the logs and the APK
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK" PATH="$JDK/bin:$PATH"
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
TOOLS="$SDK/build-tools/36.0.0" ANDROID="$SDK/platforms/android-35/android.jar"
"$ROOT/work/runtime/apksim-browser" status >/dev/null || { echo "browser-check: run ./apksim browser install first" >&2; exit 2; }
if [[ "${1:-}" == --keep ]]; then tmp="$2"; mkdir -p "$tmp"; else tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT; fi
tmp="$(cd "$tmp" && pwd -P)"
rm -rf "$tmp"/{state,state2,state3,state4,state5,state6,state7,state-window,state-webview,forged}  # a kept folder's last run
mkdir -p "$tmp/classes" "$tmp/state" "$tmp/state2" "$tmp/config"
javac --release 8 -Xlint:-options -cp "$ANDROID" -d "$tmp/classes" "$ROOT"/testapks/browser-fixture/*.java
"$TOOLS/d8" --lib "$ANDROID" --output "$tmp" "$tmp"/classes/test/browser/*.class
"$TOOLS/aapt2" link -I "$ANDROID" --manifest "$ROOT/testapks/browser-fixture/AndroidManifest.xml" -o "$tmp/test.apk"
(cd "$tmp" && zip -q test.apk classes.dex)
export APKSIM_HOME="$tmp/state" APKSIM_CONFIG_DIR="$tmp/config" APKSIM_STANDBY=0 APKSIM_NO_PIN=1
# An app that starts the helper itself: its own state folder is taken (and only that), whatever it says.
mkdir -p "$tmp/forged/browser" "$tmp/state3"
inside() { APKSIM_HOME="$tmp/state3" APKSIM_SANDBOX_TEST="'$ROOT/work/runtime/apksim-browser' window '$1' test.browser s1 0123456789abcdef --headless </dev/null" "$ROOT/apksim" "$tmp/test.apk" 2>&1 | tail -3 || true; }
out="$(inside "$tmp/forged")"
[[ "$out" == *"not this instance's state folder"* && -z "$(ls "$tmp/forged/browser")" ]] || { echo "FAIL a forged state folder: $out"; exit 1; }
out="$(inside "$tmp/state3")"
[[ "$out" == *'"ready"'* ]] || { echo "FAIL the instance's state folder: $out"; exit 1; }
echo "PASS the helper takes only the state folder of the sandbox it is called from"
python3 "$ROOT/scripts/browser-check.py" "$ROOT/apksim" "$tmp/test.apk" "$tmp"
