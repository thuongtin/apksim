#!/bin/bash
# Checks that MediaCodec's H.264 encoder (native/h264enc.m, nativeOpenYuv) gives key frames only when asked for, with
# many sessions encoding at once: a non-real-time VideoToolbox session put in its own then (docs/internals/media.md).
# A Mac only; needs work/apksim.jar (scripts/build.sh) and work/runtime (scripts/build-native.sh).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[[ "$(uname)" == Darwin ]] || { echo "check-h264-keyframes: only a Mac has VideoToolbox"; exit 0; }
source "$ROOT/scripts/jdk.sh"
OUT="$(mktemp -d "$ROOT/work/h264-keyframes.XXXXXX")"
trap 'rm -rf "$OUT"' EXIT
CP="$ROOT/work/apksim.jar:$ROOT/work/runtime/lib/*"
"$JDK/bin/javac" -cp "$CP" -d "$OUT" "$ROOT/scripts/H264KeyframesCheck.java"
"$JDK/bin/java" -Xmx512m --enable-native-access=ALL-UNNAMED -Dapksim.runtime="$ROOT/work/runtime" -cp "$CP:$OUT" \
  dev.apksim.video.H264KeyframesCheck
