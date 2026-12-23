#!/bin/bash
# Checks that a data slot stays its instance's until that instance ends, also when the app read or deleted the `.lock` in
# its data folder: dev.apksim.SlotLockCheck, on a plain JVM. Needs work/apksim.jar. Exits 1 on any failure.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
"$JDK/bin/java" -cp "$ROOT/work/apksim.jar" dev.apksim.SlotLockCheck "$T"
