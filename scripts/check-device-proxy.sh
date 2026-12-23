#!/bin/bash
# The network inspector of a device session, without a device (issue 707, docs/beam.md "The inspector on a device"):
#   dev.apksim.net.DeviceProxyCheck          the proxy itself, driven by the JDK's HTTP client as an app drives it through
#                                            a device's proxy setting: TLS answered with the inspector's CA, HTTP/1.1 and
#                                            HTTP/2, rules, other apps' traffic, a CA the app does not have, pinning
#   dev.apksim.serve.DeviceProxyGuardCheck   the device's proxy setting set and put back on every way a session ends,
#                                            against a stand-in adb (scripts/standin-adb.sh), and whose connection is whose
#   dev.apksim.UserCaTrustCheck APK...       (with APKs) whether each build trusts user-installed CAs
# Needs work/apksim.jar (scripts/build.sh). Exits 1 on any failure.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
FAKE="$(mktemp -d)"
# A run cut short leaves a stand-in watchdog, which ends by itself within 3 s once $FAKE, and with it the setting, is
# gone. Not ended by name here: every run on this machine has one (issue 1177).
trap 'rm -rf "$FAKE"' EXIT
echo "== the proxy"
"$JDK/bin/java" -Djava.io.tmpdir="$FAKE" -cp "$ROOT/work/apksim.jar" dev.apksim.net.DeviceProxyCheck
echo "== the device's proxy setting (stand-in adb)"
mkdir -p "$FAKE/bin"
ln -s "$ROOT/scripts/standin-adb.sh" "$FAKE/bin/adb"
STANDIN_ADB_STATE="$FAKE/device" PATH="$FAKE/bin:$PATH" "$JDK/bin/java" -Djava.io.tmpdir="$FAKE" -cp "$ROOT/work/apksim.jar" dev.apksim.serve.DeviceProxyGuardCheck
# A watchdog that outlives this run must not make $FAKE again once it is deleted.
if STANDIN_ADB_STATE="$FAKE/gone/device" "$FAKE/bin/adb" devices > /dev/null 2>&1 || [ -e "$FAKE/gone" ]; then
  echo "FAIL the stand-in adb made its deleted folder again"; exit 1
fi
echo "ok   the stand-in adb does not make a deleted folder again"
if [ $# -gt 0 ]; then
  echo "== user CAs"
  "$JDK/bin/java" -cp "$ROOT/work/apksim.jar" dev.apksim.UserCaTrustCheck "$@"
fi
