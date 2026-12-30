#!/bin/bash
# Rebuilds shell-fixture.apk with javac, D8 and aapt2; unsigned: apksim does not check. The APKs are committed so
# scripts/app-exec-check.py needs no Android SDK.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
mkdir -p "$OUT/classes" "$OUT/dex"
javac --release 11 -nowarn -cp "$ANDROID_JAR" -d "$OUT/classes" $(find "$HERE/src" -name "*.java")
(cd "$OUT/classes" && jar cf "$OUT/in.jar" .)
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 29 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/in.jar"
# shell-fixture-nonet.apk is the same app without the INTERNET permission: what ping says then.
grep -v android.permission.INTERNET "$HERE/AndroidManifest.xml" > "$OUT/nonet.xml"
for name in shell-fixture shell-fixture-nonet; do
  manifest="$HERE/AndroidManifest.xml"
  [ "$name" = shell-fixture ] || manifest="$OUT/nonet.xml"
  "$BT/aapt2" link -o "$OUT/$name.apk" -I "$ANDROID_JAR" --manifest "$manifest"
  (cd "$OUT/dex" && zip -q -X "$OUT/$name.apk" classes.dex)
  cp "$OUT/$name.apk" "$HERE/$name.apk"
  echo "wrote $name.apk, build-tools $(basename "$BT")"
done
