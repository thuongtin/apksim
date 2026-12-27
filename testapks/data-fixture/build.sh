#!/bin/bash
# data-fixture.apk, signed with a key made for this build, into an empty directory. scripts/instance-import-check.py runs it.
set -euo pipefail
SRC="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$SRC/../.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK" PATH="$JDK/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
TOOLS="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
ANDROID="$(ls "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)"
cd "${1:?empty build directory}"
mkdir classes
javac --release 8 -classpath "$ANDROID" -d classes "$SRC/Data.java"
"$TOOLS/d8" --min-api 28 --lib "$ANDROID" classes/dev/apksim/datafixture/*.class
keytool -genkeypair -keystore k.jks -alias data -storepass android -keypass android -dname "CN=Data" -keyalg RSA -validity 30
cat > AndroidManifest.xml <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.apksim.datafixture">
  <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="36"/>
  <application android:label="Data" android:theme="@android:style/Theme.Material.Light">
    <activity android:name=".Data" android:exported="true">
      <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
  </application>
</manifest>
XML
"$TOOLS/aapt2" link -o raw.apk --manifest AndroidManifest.xml -I "$ANDROID"
zip -q raw.apk classes.dex
"$TOOLS/apksigner" sign --ks k.jks --ks-pass pass:android --out data-fixture.apk raw.apk
