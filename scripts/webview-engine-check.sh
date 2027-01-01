#!/bin/bash
# WebViews (docs/internals/browser.md "WebView"), for real: testapks/webview-fixture against a local site. Loading,
# callbacks and their order, the bridge, dialogs, errors, history, touch, scrolling, typing, the picture, cookies and
# storage per slot and over a restart, a crash of the page's process, a proxy, what a view does without its engine, and
# that --no-network lets neither the app nor an engine it starts out. Headless, about a minute. Needs a Mac, `apksim browser install webview`, and the Android SDK (platform 35, build-tools 36).
#   scripts/webview-engine-check.sh [--keep DIR]    # DIR keeps the logs, the pictures and the APK
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK" PATH="$JDK/bin:$PATH"
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
TOOLS="$SDK/build-tools/36.0.0" ANDROID="$SDK/platforms/android-35/android.jar"
"$ROOT/work/runtime/apksim-browser" status webview >/dev/null || { echo "webview-engine-check: run ./apksim browser install first" >&2; exit 2; }
if [[ "${1:-}" == --keep ]]; then tmp="$2"; mkdir -p "$tmp"; else tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT; fi
tmp="$(cd "$tmp" && pwd -P)"
rm -rf "$tmp"/{state,state2,state3,state4,state5,state6,state7,state8,state9,state10,state11,state12}  # a kept folder's last run
mkdir -p "$tmp/classes" "$tmp/state" "$tmp/state2" "$tmp/state3" "$tmp/state4" "$tmp/state5" "$tmp/state6" "$tmp/state7" "$tmp/state8" "$tmp/state9" "$tmp/config"
javac --release 8 -Xlint:-options -cp "$ANDROID" -d "$tmp/classes" "$ROOT"/testapks/webview-fixture/*.java
"$TOOLS/d8" --lib "$ANDROID" --output "$tmp" "$tmp"/classes/test/webview/*.class
mkdir -p "$tmp/assets"
printf '<title>Asset</title><link rel=stylesheet href=asset.css><p id=p>asset</p>' > "$tmp/assets/page.html"
printf 'p { color: rgb(1, 2, 3) }' > "$tmp/assets/asset.css"
"$TOOLS/aapt2" link -I "$ANDROID" -A "$tmp/assets" --manifest "$ROOT/testapks/webview-fixture/AndroidManifest.xml" -o "$tmp/test.apk"
(cd "$tmp" && zip -q test.apk classes.dex)
openssl req -x509 -newkey rsa:2048 -nodes -keyout "$tmp/key.pem" -out "$tmp/cert.pem" -days 2 -subj /CN=localhost \
  -addext subjectAltName=DNS:localhost -addext basicConstraints=critical,CA:FALSE 2>/dev/null
export APKSIM_HOME="$tmp/state" APKSIM_CONFIG_DIR="$tmp/config" APKSIM_STANDBY=0 APKSIM_NO_PIN=1 ADB="${ADB:-$SDK/platform-tools/adb}"
python3 "$ROOT/scripts/webview-engine-check.py" "$ROOT/apksim" "$tmp/test.apk" "$tmp"
