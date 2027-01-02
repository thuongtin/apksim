#!/bin/bash
# Rebuilds the APKs scripts/component-state-check.sh launches (D8, aapt2; unsigned: apksim does not check). They are
# committed so the check needs no Android SDK. component-fixture-update.apk is a later version without the Gone activity.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
mkdir -p "$OUT/classes" "$OUT/dex"
javac --release 17 -nowarn -cp "$ANDROID_JAR" -d "$OUT/classes" "$HERE"/src/dev/apksim/componentfixture/*.java
(cd "$OUT/classes" && jar cf "$OUT/in.jar" .)
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 34 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/in.jar"
package() {  # NAME MANIFEST
  "$BT/aapt2" link -o "$OUT/$1.apk" -I "$ANDROID_JAR" --manifest "$2"
  (cd "$OUT/dex" && zip -q -X "$OUT/$1.apk" classes.dex)
  cp "$OUT/$1.apk" "$HERE/$1.apk"
}
package component-fixture "$HERE/AndroidManifest.xml"
sed '/\.Gone/d; s/versionCode="1"/versionCode="2"/' "$HERE/AndroidManifest.xml" > "$OUT/update.xml"
package component-fixture-update "$OUT/update.xml"
echo "wrote component-fixture*.apk, build-tools $(basename "$BT")"
