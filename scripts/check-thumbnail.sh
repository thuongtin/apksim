#!/usr/bin/env bash
# `thumb`'s downscaling and answers (runtime/src/main/java/dev/apksim/Thumbnail.java), with no device.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
"$JDK/bin/javac" -d "$TMP" "$ROOT/runtime/src/main/java/dev/apksim/Thumbnail.java" "$ROOT/scripts/ThumbnailCheck.java"
"$JDK/bin/java" -cp "$TMP" dev.apksim.ThumbnailCheck
