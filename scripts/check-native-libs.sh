#!/bin/bash
# Checks which of an APK's native libraries are put in the app's library folder, and that an entry's name does not lead
# out of it (dev.apksim.NativeLibsCheck, on a plain JVM). Needs work/apksim.jar. Exits 1 on any failure.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
source "$ROOT/scripts/java-check.sh"
LIBS="$(ls "$ROOT"/work/runtime/lib/*.jar | tr "\n" ":")"
java_check -cp "$ROOT/work/apksim.jar:$LIBS" dev.apksim.NativeLibsCheck "$T"
