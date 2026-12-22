#!/bin/bash
# Rebuilds the three APKs from src/ (D8, aapt2; unsigned: apksim does not check): the same code under a manifest that
# names org.apache.http.legacy (declared), one that does not (undeclared), and one that targets SDK 27 and does not
# (old). The APKs are committed so scripts/legacy-http-check.sh needs no Android SDK.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
LEGACY_JAR="$SDK/platforms/android-36/optional/org.apache.http.legacy.jar"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac --release 11 -nowarn -cp "$ANDROID_JAR:$LEGACY_JAR" -d "$OUT/classes" $(find "$HERE/src" -name "*.java")
(cd "$OUT/classes" && jar cf "$OUT/in.jar" .)
mkdir -p "$OUT/dex"
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$ANDROID_JAR" --lib "$LEGACY_JAR" --output "$OUT/dex" "$OUT/in.jar"
manifest() {  # name, target SDK, a line for the application
  cat > "$OUT/$1.xml" <<XML
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.apksim.legacyhttp.$1">
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="$2" />
    <application android:label="legacy http fixture">
        $3
        <activity android:name="dev.apksim.legacyhttp.Main" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
XML
  "$BT/aapt2" link -o "$OUT/$1.apk" -I "$ANDROID_JAR" --manifest "$OUT/$1.xml"
  (cd "$OUT/dex" && zip -q -X "$OUT/$1.apk" classes.dex)
  cp "$OUT/$1.apk" "$HERE/legacy-http-$1.apk"
}
manifest declared 36 '<uses-library android:name="org.apache.http.legacy" android:required="false" />'
manifest undeclared 36 ''
manifest old 27 ''
echo "wrote legacy-http-{declared,undeclared,old}.apk, build-tools $(basename "$BT")"
