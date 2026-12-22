#!/bin/bash
# Checks the shared library org.apache.http.legacy (Apache's HTTP client, out of the framework since Android 6), which a
# device gives an app whose manifest names it or that targets an SDK below 28 (testapks/legacy-http-fixture).
# Static: the jar build.sh puts in work/runtime/optional has the client and no class the
# framework has too, and all its code names is there (legacy-http.java check).
# With --launch (the Mac): the fixture's three APKs launched to their first frame. Named, or by its target, the
# library's classes answer, ahead of the app's own copy of one, and a request over loopback works; not named, the app
# sees none of them and its own copy answers. Then the first one with its per-APK AOT cache (ApkAot), in a state folder
# of its own: the launch that uses the cache must find the same classes as the one before it. --launch-only skips the static half (ci-smoke's legs have the image, with
# APKSIM="docker run ... IMAGE" and the APKs in its work folder, not a built checkout).
# Needs scripts/build.sh, and scripts/train.sh for --launch. docs/internals/translator-and-caches.md "Shared libraries".
#   scripts/legacy-http-check.sh [--launch | --launch-only]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
if [[ "${1:-}" != --launch-only ]]; then
  JAR="$ROOT/work/runtime/optional/org.apache.http.legacy.jar"
  [[ -f "$JAR" ]] || { echo "FAIL $JAR is missing: run scripts/setup.sh and scripts/build.sh"; exit 1; }
  classes() { python3 -c 'import sys, zipfile; print("\n".join(sorted(n for n in zipfile.ZipFile(sys.argv[1]).namelist() if n.endswith(".class"))))' "$1"; }
  classes "$JAR" > "$OUT/library"
  classes "$ROOT/work/runtime/android-all-flat.jar" > "$OUT/framework"
  comm -12 "$OUT/library" "$OUT/framework" > "$OUT/both"
  if [[ -s "$OUT/both" ]]; then
    echo "FAIL classes the framework has too (exclude them in build.gradle.kts):"; cat "$OUT/both"
    exit 1
  fi
  for c in org/apache/http/protocol/HttpRequestHandler org/apache/http/impl/client/DefaultHttpClient \
           org/apache/commons/logging/LogFactory org/apache/commons/codec/binary/Base64 android/net/http/AndroidHttpClient; do
    grep -qx "$c.class" "$OUT/library" || { echo "FAIL the library lacks $c"; exit 1; }
  done
  source "$ROOT/scripts/jdk.sh"
  "$JDK/bin/java" -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -cp "$(ls "$ROOT"/work/runtime/lib/asm*.jar | tr '\n' ':')" \
    "$ROOT/scripts/legacy-http.java" check "$JAR" "$ROOT/work/runtime/android-all-flat.jar" \
    "$(ls "$ROOT"/work/runtime/lib/android-all-instrumented-*.jar | sort -V | tail -1)" "$ROOT"/work/runtime/lib/junit-4*.jar
  echo "ok   the library's $(wc -l < "$OUT/library" | tr -d ' ') classes are none of the framework's"
fi
if [[ "${1:-}" == --launch || "${1:-}" == --launch-only ]]; then
  bad=0
  for name in declared undeclared old; do
    code=0
    if [[ -n "${APKSIM:-}" ]]; then $APKSIM --exit-after-first-frame "legacy-http-$name.apk" > "$OUT/$name.log" 2>&1 || code=$?
    else "$ROOT/apksim" --headless --exit-after-first-frame "$ROOT/testapks/legacy-http-fixture/legacy-http-$name.apk" > "$OUT/$name.log" 2>&1 || code=$?; fi
    if [[ "$code" == 0 ]]; then
      echo "ok   $name"
    else
      echo "FAIL $name did not reach its first frame (exit $code):"
      grep -m 3 -E "legacyhttp|Error|Exception" "$OUT/$name.log" || tail -5 "$OUT/$name.log"
      bad=1
    fi
  done
  [[ "$1" == --launch && $bad == 0 ]] || exit $bad
  STATE="${APKSIM_HOME:-$ROOT/work}"
  [[ -f "$STATE/app.aot" ]] || { echo "FAIL no startup cache in $STATE: run scripts/train.sh"; exit 1; }
  mkdir "$OUT/home"
  cp -p "$STATE"/app.aot* "$OUT/home/"
  cp "$ROOT/testapks/legacy-http-fixture/legacy-http-declared.apk" "$OUT/app.apk"
  export APKSIM_HOME="$OUT/home" APKSIM_STANDBY=0 APKSIM_APK_AOT_AUTO=0 APKSIM_LOGCAT=1
  for cache in null true; do
    code=0
    "$ROOT/apksim" --headless --exit-after-first-frame "$OUT/app.apk" > "$OUT/cache.log" 2>&1 || code=$?
    if [[ "$code" != 0 ]] || ! grep -q "legacyhttp: ok (.*), AOT cache: $cache" "$OUT/cache.log"; then
      echo "FAIL a launch with AOT cache: $cache (exit $code)"
      grep -m 3 -E "legacyhttp:|Error|Exception" "$OUT/cache.log" || tail -5 "$OUT/cache.log"
      bad=1
    fi
    [[ $cache == null ]] || break
    "$ROOT/apksim" --build-apk-aot "$OUT/app.apk" > "$OUT/build.log" 2>&1 || true
    JAR="$(ls "$OUT"/home/cache/cds/*.jar 2>/dev/null || true)"
    [[ -n "$JAR" ]] || { echo "FAIL no AOT cache was built:"; grep -m 3 -E "legacyhttp|Error|Exception" "$OUT/build.log" || tail -5 "$OUT/build.log"; exit 1; }
  done
  [[ $bad != 0 ]] || echo "ok   declared, launched without its AOT cache and with it"
  source "$ROOT/scripts/jdk.sh"
  "$JDK/bin/java" -XX:+UseSerialGC -cp "$(ls "$ROOT"/work/runtime/lib/asm*.jar | tr '\n' ':')" "$ROOT/scripts/legacy-http.java" verify "$JAR" \
    "$ROOT/work/apksim.jar:$ROOT/work/runtime/android-all-flat.jar:$(ls "$ROOT"/work/runtime/lib/*.jar | grep -v -e android-all-instrumented- | tr '\n' ':')$ROOT/work/runtime/optional/org.apache.http.legacy.jar" || bad=1
  exit $bad
fi
