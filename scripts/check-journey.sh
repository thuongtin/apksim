#!/bin/bash
# Checks recording-to-journey on a plain JVM (dev.apksim.JourneyCheck, a stand-in screen): which texts a journey may
# expect (times, durations, dates and sizes on any line left out) and how taps and presses become steps (double taps,
# taps on two controls, a crash with a finger down). Exits 1 if any check fails. Needs work/apksim.jar
# (scripts/build.sh).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT  # the JVM's temporary files: the check leaves them
CP="$ROOT/work/apksim.jar:$(ls "$ROOT"/work/runtime/lib/*.jar | tr '\n' ':')"
"$JDK/bin/java" -Djava.io.tmpdir="$T" -cp "$CP" dev.apksim.JourneyCheck
