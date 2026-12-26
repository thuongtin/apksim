#!/bin/bash
# Rebuilds launch-refs.apk from src/ (D8, aapt2; unsigned: apksim does not check). The APK is committed so
# scripts/launch-refs-check.sh needs no Android SDK.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac --release 11 -nowarn -cp "$ANDROID_JAR" -d "$OUT/classes" $(find "$HERE/src" -name "*.java")
(cd "$OUT/classes" && jar cf "$OUT/in.jar" .)
mkdir -p "$OUT/dex"
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" "$OUT/in.jar"
cat > "$OUT/AndroidManifest.xml" <<XML
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.apksim.launchrefs">
    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="36" />
    <application android:label="launch references fixture">
        <activity android:name="dev.apksim.launchrefs.Main" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
XML
"$BT/aapt2" link -o "$OUT/app.apk" -I "$ANDROID_JAR" --manifest "$OUT/AndroidManifest.xml"
(cd "$OUT/dex" && zip -q -X "$OUT/app.apk" classes.dex)
cp "$OUT/app.apk" "$HERE/launch-refs.apk"
echo "wrote launch-refs.apk, build-tools $(basename "$BT")"
