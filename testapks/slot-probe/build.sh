#!/bin/bash
# Build disposable APKs with two unrelated debug signers and two target levels. No emulator or adb.
set -euo pipefail
SRC="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$SRC/../.." && pwd)"
source "$ROOT/scripts/jdk.sh"
export JAVA_HOME="$JDK" PATH="$JDK/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
TOOLS="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}"
ANDROID="$(ls "$SDK"/platforms/android-*/android.jar | sort -V | tail -1)"
cd "${1:?empty build directory}"
mkdir classes
mkdir -p lib/arm64-v8a
"$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang" -shared -fPIC "$SRC/density.c" -o lib/arm64-v8a/libdensity.so
javac --release 8 -classpath "$ANDROID" -d classes "$SRC/Probe.java"
"$TOOLS/d8" --min-api 28 --lib "$ANDROID" classes/dev/apksim/slotprobe/*.class
for k in a b; do
  keytool -genkeypair -keystore "$k.jks" -alias probe -storepass android -keypass android -dname "CN=Probe $k" -keyalg RSA -validity 30
done
for spec in one:a:37 two:b:37 three:a:37 legacy:a:28; do
  IFS=: read -r name key target <<< "$spec"
  cat > AndroidManifest.xml <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="dev.apksim.slotprobe.$name">
  <uses-sdk android:minSdkVersion="28" android:targetSdkVersion="$target"/>
  <uses-permission android:name="android.permission.READ_PHONE_STATE"/>
  <application android:name="dev.apksim.slotprobe.Probe\$App" android:theme="@android:style/Theme.Material.Light">
    <service android:name="dev.apksim.slotprobe.Probe\$Reader" android:process=":reader" android:exported="false"/>
    <activity android:name="dev.apksim.slotprobe.Probe" android:exported="true"
        android:configChanges="screenSize|smallestScreenSize|orientation|density|screenLayout|uiMode">
      <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
    </activity>
  </application>
</manifest>
XML
  "$TOOLS/aapt2" link -o raw.apk --manifest AndroidManifest.xml -I "$ANDROID"
  zip -q raw.apk classes.dex lib/arm64-v8a/libdensity.so
  "$TOOLS/apksigner" sign --ks "$key.jks" --ks-pass pass:android --out "$name.apk" raw.apk
done
