#!/bin/bash
# Looks up in the built runtime every member the shared-JVM plugin (scripts/shared-jvm) reaches by reflection, so a
# signature that changed in runtime/ fails here and not when a second app first opens an activity
# (scripts/shared-jvm-signatures.java). Needs work/apksim.jar (scripts/build.sh).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
cd "$ROOT"
LIBS="$(ls work/runtime/lib/*.jar | tr '\n' ':')"
exec "$JDK/bin/java" -XX:+UseSerialGC -XX:TieredStopAtLevel=1 scripts/shared-jvm-signatures.java \
  "work/apksim.jar:work/runtime/android-all-flat.jar:$LIBS" \
  "work/plugin-api.jar:work/runtime/android-all-flat.jar:$LIBS" \
  scripts/shared-jvm/*.java
