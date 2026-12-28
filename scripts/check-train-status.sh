#!/bin/bash
# The exit statuses of `apksim --build-apk-aot APK` and `apksim --train` (scripts/train.sh) when the startup cache of the
# app itself is not there at the end (issue 1176): not 0, with a line saying why, while --background, which launches
# use, stays quiet. A stand-in install whose `java` writes a cache, or fails as dev.apksim.ApkAot does; no JVM. Then the
# training of an installed release: which test app it takes, what it keeps of a failure (a full disk, killed) for the
# next launches to say and what of that they ignore, and which files it removes from the state folder.
# About ten seconds. Usage: scripts/check-train-status.sh
set -euo pipefail
unset CDPATH
cd "$(dirname "$0")/.."
# Check mktemp separately: cd "" can succeed and make the current directory the cleanup target.
T="$(mktemp -d)"
T="$(cd -P -- "${T:?}" && pwd -P)"
FIRST=""; TRAINER=""; OUT="$T/out"
trap '[[ -z "$FIRST" ]] || kill "$FIRST" 2>/dev/null || true; [[ -z "$TRAINER" ]] || kill -KILL -- "-$TRAINER" 2>/dev/null || true; chmod -R u+w "$T"; rm -rf "$T"' EXIT
fails=0
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; fails=1; }
# run WHAT STATUS TEXT COMMAND...: the command's status, and TEXT in its output ("" for: it prints nothing).
run() {
  local what="$1" want="$2" text="$3" rc=0; shift 3
  "$@" > "$OUT" 2>&1 < /dev/null || rc=$?
  if [[ $rc -eq $want ]] && if [[ -n "$text" ]]; then grep -qF -- "$text" "$OUT"; else [[ ! -s "$OUT" ]]; fi; then ok "$what: exit $rc"
  else bad "$what: exit $rc, not $want with '$text': $(cat "$OUT")"; fi
}
export HOME="$T/home" TMPDIR="$T/tmp"
unset APKSIM_HOME APKSIM_NOCACHE APKSIM_APK_AOT APKSIM_FLAT_FRAMEWORK
mkdir -p "$HOME" "$TMPDIR"
echo apk > "$T/app.apk"; echo zip > "$T/app.zip"

# 1. The launcher's --build-apk-aot, which waits for a while, beside the rest ----------------------------------------------
(
OUT="$T/first.out"; OTHER=""
trap '[[ -z "$OTHER" ]] || kill "$OTHER" 2>/dev/null || true' EXIT
trap 'exit 143' TERM
I="$T/inst"; S="$I/work"; CDS="$S/cache/cds"
mkdir -p "$S/runtime/lib"
cp apksim "$I/"
for f in apksim.jar runtime/android-all-flat.jar runtime/lib/stand-in.jar app.aot; do echo x > "$S/$f"; done
printf '%s' "$I" > "$S/app.aot.root"
cat > "$T/java" <<'STUB'
#!/bin/bash
# As dev.apksim.ApkAot: APK CDS_DIR KEY ROOT STATE RT_STAT CP after the class; a failed build says why and exits 0.
with=""
while [[ "${1:-dev.apksim.ApkAot}" != dev.apksim.ApkAot ]]; do
  case "$1" in
    -Dapksim.gles=*) with+=" gles ${1#*=}" ;;
    -Dapksim.skipLibraries=*) with+=" skip ${1#*=}" ;;
    -Dapksim.moveSharedData=true) with+=" move" ;;
  esac
  shift
done
[[ $# -gt 0 ]] || exit 0  # (a launch)
echo x >> "${0%/*}/builds"
[[ ! -e "${0%/*}/failing" ]] || { printf '%s\nfailed\n' "$7$with" > "$3/$4.failed"; echo "[apksim] apk-aot: record failed (rc=1)" >&2; exit 0; }
touch "$3/$4.jar" "$3/$4.aot"
printf '%s\n' "$5" "$7" "$8" > "$3/$4.stamp"
STUB
chmod +x "$T/java"
export APKSIM_JAVA="$T/java"
build() { "$I/apksim" --build-apk-aot "$@"; }
builds() { if [[ -e "$T/builds" ]]; then wc -l < "$T/builds" | tr -d ' '; else echo 0; fi; }

run "no such APK" 2 "$T/none.apk" build "$T/none.apk"
run "not an .apk" 2 "$T/app.zip" build "$T/app.zip"
run "no such test APK" 2 "$T/none.apk" build --test "$T/none.apk" "$T/app.apk"
run "no such APK, in the background" 0 "" build --background "$T/none.apk"
mv "$S/app.aot" "$S/app.aot.away"
run "no framework cache yet" 1 "--train" build "$T/app.apk"
run "no framework cache yet, in the background" 0 "" build --background "$T/app.apk"
mv "$S/app.aot.away" "$S/app.aot"
mv "$S/runtime/android-all-flat.jar" "$S/runtime/away"
run "a runtime file missing" 1 "android-all-flat.jar" build "$T/app.apk"
mv "$S/runtime/away" "$S/runtime/android-all-flat.jar"
if [[ "$(id -u)" != 0 ]]; then  # (root writes anywhere)
  mkdir -p "$CDS"; chmod 555 "$CDS"
  run "a cache folder that cannot be written" 1 "cannot write $CDS" build "$T/app.apk"
  run "a cache folder that cannot be written, in the background" 0 "" build --background "$T/app.apk"
  chmod 755 "$CDS"
fi
if [[ "$(builds)" == 0 ]]; then ok "none of these started a build"; else bad "$(builds) of these started a build"; fi

touch "$T/failing"
run "a build that fails" 1 "record failed" build "$T/app.apk"
if [[ ! -e "$CDS/build.pid" ]]; then ok "  and leaves no build.pid"; else bad "  and leaves build.pid"; fi
run "a build that fails, in the background" 0 "record failed" build --background "$T/app.apk"
rm "$T/failing"

# Another build running (as the one after a first launch): waited for, unless in the background.
mkdir -p "$CDS"
sleep 2 & OTHER=$!
echo "$OTHER" > "$CDS/build.pid"
was="$(builds)"
run "another build running, in the background" 0 "" build --background "$T/app.apk"
if [[ "$(builds)" == "$was" ]]; then ok "  and it built nothing"; else bad "  and it built beside it"; fi
run "another build running" 0 "$OTHER" build "$T/app.apk"
if [[ "$(builds)" == $((was + 1)) ]] && ls "$CDS"/*.stamp > /dev/null 2>&1; then ok "  waited for, then built"; else bad "  not built after it: $(ls "$CDS")"; fi
wait "$OTHER" || true
# One that takes 12 minutes, as a pair of APKs may on a busy Mac (ApkAot's own limits add up to that): a `sleep` that
# returns at once counts the seconds and ends that build after 720.
rm "$CDS"/*.stamp
sleep 600 & OTHER=$!; disown
echo "$OTHER" > "$CDS/build.pid"
mkdir "$T/bin"
cat > "$T/bin/sleep" <<STUB
#!/bin/bash
n=0; read -r n < "$T/slept"; echo \$((n + 1)) > "$T/slept"
[[ \$n -lt 719 ]] || rm -f "$CDS/build.pid"
STUB
chmod +x "$T/bin/sleep"; echo 0 > "$T/slept"
run "another build running for 12 minutes" 0 "$OTHER" env PATH="$T/bin:$PATH" "$I/apksim" --build-apk-aot "$T/app.apk"
kill "$OTHER" 2>/dev/null || true
# A cache that is current is all that was asked for, whoever builds another one.
sleep 60 & OTHER=$!; disown
echo "$OTHER" > "$CDS/build.pid"
was="$(builds)"
run "a current cache, another build running" 0 "" build "$T/app.apk"
if [[ "$(builds)" == "$was" ]]; then ok "  and it built nothing"; else bad "  and it was built again"; fi
kill "$OTHER" 2>/dev/null || true
rm -rf "$CDS"

# The build records with the --gles, --skip-library and --move-shared-data of the launch it is for: an app that needs one crashes
# without, and got no cache. The launch's half, with a stand-in client that notes what would run in the background...
cat > "$S/runtime/apksim-client" <<STUB
#!/bin/bash
[[ "\$1" != detach ]] || echo "\$*" >> "$T/asked"
STUB
chmod +x "$S/runtime/apksim-client"
asked() {  # WHAT WANT OPTIONS...: what a launch asks for: the options as handed on, "plain", or "nothing"
  local what="$1" want="$2" got; shift 2
  : > "$T/asked"
  APKSIM_STANDBY=0 "$I/apksim" --no-defaults --headless "$@" "$T/app.apk" > "$OUT" 2>&1 < /dev/null || true
  got="$(sed -nE 's/.*--build-apk-aot --background (--wait-pid [0-9]+|--test [^ ]+) *(.*)\/.*/\2/p' "$T/asked" | sed "s#$T##;s# *\$##")"
  if [[ ! -s "$T/asked" ]]; then got=nothing; elif [[ -z "$got" ]]; then got=plain; fi
  if [[ "$got" == "$want" ]]; then ok "$what: $got"; else bad "$what: $got, not $want: $(cat "$OUT")"; fi
}
asked "a launch asks for its cache" plain
asked "a launch with --gles on" "--gles on" --gles on
asked "a launch with --gles on, then off" "--gles off" --gles on --gles off
asked "a launch that skips two libraries" "--skip-library a,b" --skip-library a --skip-library b
asked "a launch that moves shared data" "--move-shared-data" --move-shared-data
asked "a launch with all three" "--gles on --skip-library a --move-shared-data" --move-shared-data --skip-library a --gles on
touch "$T/failing"
run "a build that fails without --gles" 1 "record failed" build "$T/app.apk"
asked "the next launch" nothing
asked "the next launch with --gles on" "--gles on" --gles on
asked "the next launch with --gles off" "--gles off" --gles off
asked "the next launch that skips a library" "--skip-library a" --skip-library a
asked "the next launch that moves shared data" "--move-shared-data" --move-shared-data
run "a build that fails with --gles on" 1 "record failed" build --gles on "$T/app.apk"
asked "the next launch with --gles on" nothing --gles on
run "a build that fails with --gles off" 1 "record failed" build --gles off "$T/app.apk"
asked "the next launch with --gles off" nothing --gles off
asked "the next launch without --gles" plain
run "a build that fails with all three" 1 "record failed" build --gles on --skip-library a --skip-library b --move-shared-data "$T/app.apk"
asked "the next launch with all three" nothing --gles on --skip-library a,b --move-shared-data
asked "the next launch with one of the libraries" "--gles on --skip-library a --move-shared-data" --gles on --skip-library a --move-shared-data
# A test run has OpenGL ES without the option, so --gles on is no other run than one without; --gles off is.
echo apk > "$T/test.apk"
run "a pair's build that fails" 1 "record failed" build --test "$T/test.apk" "$T/app.apk"
KEY="$(cd "$CDS" && ls ./*-*.failed)"; KEY="${KEY#./}"
mkdir -p "$S/cache/test-classes/${KEY%.failed}"; echo x > "$S/cache/test-classes/${KEY%.failed}/list"
export APKSIM_TEST_AOT=1
asked "the next test run with --gles on" nothing --gles on --instrument "$T/test.apk"
asked "the next test run with --gles off" "--gles off" --gles off --instrument "$T/test.apk"
unset APKSIM_TEST_AOT
rm "$T/failing"
run "--gles with neither on nor off" 2 "on or off" build --gles maybe "$T/app.apk"
# ... and ApkAot's own, with a stand-in launcher that notes its options and fails.
APK=""
for f in testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk work/testapp.apk; do [[ ! -f "$f" ]] || { APK="$PWD/$f"; break; }; done
# (build.sh writes work/jdk.path on a Mac only: elsewhere the JDK it built with, as scripts/jdk.sh, before an older one on the PATH.)
JDK="$(cat work/jdk.path 2>/dev/null || true)"; JDK="${JDK:-${APKSIM_JDK:-${JAVA_HOME:-}}}"
[[ -z "$JDK" || "$JDK" == /* ]] || JDK="$PWD/$JDK"
REAL="$JDK/bin/java"; [[ -x "$REAL" ]] || REAL="$(command -v java || true)"
if [[ -n "$APK" && -x "$REAL" && -f work/apksim.jar ]]; then
  mkdir -p "$T/aot-root" "$T/aot-state"
  printf '#!/bin/bash\necho "$*" > "%s/recorded"; exit 1\n' "$T" > "$T/aot-root/apksim"; chmod +x "$T/aot-root/apksim"
  for on in "" true false; do
    want="--gles on"; [[ "$on" == true ]] || want="--gles off"
    "$REAL" ${on:+-Dapksim.gles=$on -Dapksim.skipLibraries=a,b -Dapksim.moveSharedData=true} -Dapksim.cacheRoot="$T/aot-state/cache" -Dapksim.runtime="$PWD/work/runtime" -cp "work/apksim.jar:work/runtime/lib/*" dev.apksim.ApkAot \
      "$APK" "$T/cds" key "$T/aot-root" "$T/aot-state" stat cp > "$OUT" 2>&1 || true
    got="$(grep -oE -- '--gles (on|off) --skip-library a,b --move-shared-data' "$T/recorded" || true)|$(head -1 "$T/cds/key.failed" 2>/dev/null || true)"
    if [[ "$got" == "${on:+$want --skip-library a,b --move-shared-data}|stat${on:+ gles $on skip a,b move}" ]]; then ok "ApkAot's launch${on:+ with all three}: $got"
    else bad "ApkAot's launch${on:+ with all three}: $got: $(cat "$OUT")"; fi
  done
else echo "skip ApkAot's launch: no built apksim, test app or java here"; fi
exit $fails
) > "$T/first" 2>&1 & FIRST=$!

# 2. scripts/train.sh, with a stand-in launcher whose --build-apk-aot ends with the status in the file `status` ----------------
R="$T/checkout"
mkdir -p "$R/scripts" "$R/work"
cp scripts/train.sh "$R/scripts/"
cat > "$R/apksim" <<'STUB'
#!/bin/bash
[[ "$1" != --build-apk-aot ]] || { echo x > "${0%/*}/asked"; exit "$(cat "${0%/*}/status")"; }
[[ ! -e "${0%/*}/failing" ]] || { echo "what the stage says"; exit 1; }
for a; do case "$a" in -XX:AOTCache=*) echo aot > "${a#-XX:AOTCache=}" ;; esac; done
cp "$a" "${0%/*}/trained"
STUB
chmod +x "$R/apksim"
# train WHAT STATUS TEXT ASKED CACHE [ENV...] -- ARG...: also whether the app's cache was asked for, and the framework's is there.
train() {
  local what="$1" want="$2" text="$3" asked="$4" cache="$5" e=(); shift 5
  while [[ "$1" != -- ]]; do e+=("$1"); shift; done
  shift
  rm -f "$R/asked" "$R"/work/app.aot*
  run "$what" "$want" "$text" env ${e[@]+"${e[@]}"} "$R/scripts/train.sh" "$@" "$T/app.apk"
  if [[ "$([[ -e "$R/asked" ]] && echo asked)/$([[ -s "$R/work/app.aot" ]] && echo cache)" == "$asked/$cache" ]]; then ok "  asked for the app's cache: ${asked:-no}; the framework's: ${cache:-none}"
  else bad "  asked for the app's cache, framework's cache there: not '$asked/$cache': $(ls "$R" "$R/work" | tr '\n' ' ')"; fi
}
echo 0 > "$R/status"
train "training" 0 "app.aot" asked cache -- --headless
echo 1 > "$R/status"
train "training, the app's cache failing" 3 "not the one for $T/app.apk" asked cache -- --headless
train "training with APKSIM_APK_AOT=0" 0 "app.aot" "" cache APKSIM_APK_AOT=0 -- --headless
train "training with APKSIM_FLAT_FRAMEWORK=0, which uses no cache per app" 0 "app.aot" "" cache APKSIM_FLAT_FRAMEWORK=0 -- --headless
train "training in the background" 0 "app.aot" "" cache -- --headless --background
touch "$R/failing"
train "training, a stage failing" 1 "stage failed" "" "" -- --headless

# 3. An installed release: scripts/train.sh with the same stand-in launcher, its downloads from the folder `mirror` ----------
P="$T/installed"; H="$T/state"; M="$T/mirror"; KEPT="$H/testapp-9.9.9.apk"
export APKSIM_DOWNLOAD_URL="file://$M"
SUM="$(echo "the test app" | shasum -a 256 | cut -d' ' -f1)"
echo "the test app" > "$T/right.apk"; echo "another file" > "$T/wrong.apk"
mkdir -p "$P/scripts" "$P/work/runtime/lib" "$H" "$M"
cp scripts/train.sh "$P/scripts/"; cp "$R/apksim" "$P/"; cp apksim "$P/launcher"
echo 9.9.9 > "$P/work/release"; echo "$SUM" > "$P/work/testapp.sha256"
touch -t 202001010000 "$P/work/apksim.jar"
: > "$P/work/runtime/lib/stand-in.jar"; printf '#!/bin/sh\n' > "$P/work/runtime/apksim-client"; chmod +x "$P/work/runtime/apksim-client"
# installed WHAT STATUS TEXT TRAINED ARG...: also what the cache was trained on (right, wrong or app; "" for no cache).
FROM="$P"
installed() {
  local what="$1" want="$2" text="$3" on="$4" got="" f; shift 4
  rm -f "$FROM/trained" "$H"/app.aot*
  if [[ -n "${INTERRUPTED:-}" ]]; then
    # A partial cache could leave the next training too little space. Keep other writers' files.
    echo partial > "$H/app.aot.new.$INTERRUPTED"
    echo busy > "$H/app.aot.new.$$"
    echo other > "$H/app.aot.new.mine"
    echo other > "$H/app.aot.new.mine.$INTERRUPTED"
  fi
  run "$what" "$want" "$text" env APKSIM_HOME="$H" APKSIM_APK_AOT=0 "$FROM/scripts/train.sh" --headless "$@"
  if [[ -s "$H/app.aot" ]]; then for f in right wrong app; do if cmp -s "$FROM/trained" "$T/$f.apk"; then got=$f; fi; done; fi
  if [[ "$got" == "$on" ]]; then ok "  trained on: ${on:-nothing}"; else bad "  trained on '$got', not '$on'"; fi
}
# reason TEXT: train.failed says why, for the next launches ("": no such file, after a training that built the cache).
reason() {
  if [[ -z "$1" ]]; then if [[ ! -e "$H/train.failed" ]]; then ok "  no reason is left"; else bad "  a reason is left: $(cat "$H/train.failed")"; fi
  elif grep -qF -- "$1" "$H/train.failed" 2>/dev/null; then ok "  the reason is kept"; else bad "  '$1' is not in train.failed: $(cat "$H/train.failed" 2>&1)"; fi
}
# launch WHAT TEXT [NOT]: what a launch says of the cache (TEXT "": nothing), and what it does not. Only on a Mac:
# elsewhere no launch starts a training.
launch() {
  [[ "$(uname -s)" == Darwin ]] || return 0
  rm -f "$H"/app.aot*
  run "$1" 0 "$2" env -u APKSIM_JAVA APKSIM_HOME="$H" APKSIM_STANDBY=0 APKSIM_SANDBOX_TEST=: "$P/launcher" "$T/app.apk"
  if [[ -n "${3:-}" ]] && grep -qF -- "$3" "$OUT"; then bad "  and it says '$3': $(cat "$OUT")"; fi
}
kept() { local f; for f in "$@"; do if [[ -e "$H/$f" ]]; then ok "  $f is still there"; else bad "  $f was removed"; fi; done; }
gone() { local f; for f in "$@"; do if [[ ! -e "$H/$f" ]]; then ok "  $f is removed"; else bad "  $f is still there"; fi; done; }

launch "a launch before the first training" "downloading"
installed "no test app to download" 1 "could not download" "" --background
reason "could not download file://$M/apksim-testapp-9.9.9.apk"
installed "  again within the hour" 0 "could not download file://$M/apksim-testapp-9.9.9.apk" "" --background
cp "$T/wrong.apk" "$M/apksim-testapp-9.9.9.apk"
installed "another file downloaded" 1 "checksum mismatch" ""
reason "checksum mismatch"
launch "a launch after a failed training" "checksum mismatch" "train.log"
launch "  and how to build the cache" "--train"
installed "training on an APK that is not there" 1 "does not exist" "" "$T/none.apk"
reason "checksum mismatch"
cp "$T/right.apk" "$M/apksim-testapp-9.9.9.apk"
rm "$H/train.failed"; touch "$P/failing"
installed "a stage failing in the background" 1 "stage failed" "" --background
reason "$H/train-failed.log"
installed "a stage failing by hand" 1 "stage failed" "" "$T/app.apk"
reason "stage failed"
rm "$P/failing"
launch "a launch after that one" "stage failed"
installed "  it holds back no training on another app" 0 "app.aot" right --background
reason ""
if grep -qF "what the stage says" "$H/train-failed.log"; then ok "  nor does that write over the log the reason named"; else bad "  the log the reason named is gone"; fi

# What an older release, another install or another build left says nothing about this one's next training.
P2="$T/installed too"
cp -R "$P" "$P2"
fail() { touch "$1/failing"; env APKSIM_HOME="$H" "$1/scripts/train.sh" --headless --background > /dev/null 2>&1 || true; rm "$1/failing"; }
for was in "an older apksim, with no reason" "an older apksim" "another install" "the release before an upgrade" "an older build of the release"; do
  case "$was" in
    *"no reason") : > "$H/train.failed" ;;
    "an older apksim") echo "could not download file://$M/apksim-testapp-9.9.8.apk" > "$H/train.failed" ;;
    another*) fail "$P2" ;;
    *upgrade) echo 9.9.8 > "$P/work/release"; fail "$P"; echo 9.9.9 > "$P/work/release" ;;
    *build*) fail "$P"; touch -t 203001010000 "$P/work/apksim.jar" ;;
  esac
  launch "a launch after a failed training of $was" "in the background" "failed"
  installed "a training after a failed one of $was" 0 "app.aot" right --background
  reason ""
done
touch -t 202001010000 "$P/work/apksim.jar"

# However a training ends, it leaves a reason. `fail/` stands in for the tools that write, `hang/` for a slow download.
mkdir "$T/fail" "$T/hang"
cat > "$T/fail/cp" <<'STUB'
#!/bin/bash
[[ "${0##*/} $*" != $FAIL_ON ]] || { echo "${0##*/}: No space left on device" >&2; exit 1; }
PATH=/usr/bin:/bin exec "${0##*/}" "$@"
STUB
chmod +x "$T/fail/cp"; ln "$T/fail/cp" "$T/fail/mv"; ln "$T/fail/cp" "$T/fail/mktemp"
unwritten() {  # WHAT PATTERN TEXT
  rm -f "$H/train.failed"
  PATH="$T/fail:$PATH" FAIL_ON="$2" installed "$1" 1 "$3" ""
  reason "$3"
}
unwritten "the cache that cannot be moved into place" "mv *app.aot" "could not put the startup cache in $H"
if [[ "$(uname -s)" == Darwin ]]; then  # (elsewhere the stages use STATE itself)
  unwritten "the cache that cannot be copied" "cp *app.aot.new*" "could not copy the startup cache into $H"
  unwritten "the test app that cannot be copied" "cp *train.apk" "could not copy $KEPT"
  unwritten "no folder to train in" "mktemp *" "could not make a folder to train in"
fi
printf '#!/bin/bash\necho x > "%s"\nexec /bin/sleep 60\n' "$T/hanging" > "$T/hang/curl"; chmod +x "$T/hang/curl"
for sig in TERM KILL; do
  rm -f "$T/hanging" "$H/train.failed" "$KEPT"*
  set -m
  env PATH="$T/hang:$PATH" APKSIM_HOME="$H" "$P/scripts/train.sh" --headless --background > /dev/null 2>&1 < /dev/null & TRAINER=$!
  set +m
  for _ in {1..100}; do [[ ! -e "$T/hanging" ]] || break; sleep 0.1; done
  launch "a launch during a training" ""
  installed "another training during it" 1 "already training" "" --background
  if [[ "$sig" == KILL ]]; then dead=$TRAINER; fi
  { kill -"$sig" -- "-$TRAINER"; wait "$TRAINER" || true; } 2>/dev/null; TRAINER=""
  reason "did not finish"
  launch "a launch after a training ended by SIG$sig" "did not finish"
  installed "a training within the hour" 0 "did not finish" "" --background
done
touch -t 202001010000 "$H/train.failed" "$P/work/apksim.jar"
INTERRUPTED="$dead" installed "a training after the hour" 0 "app.aot" right --background
gone "app.aot.new.$dead"
kept "app.aot.new.$$" app.aot.new.mine "app.aot.new.mine.$dead"
reason ""

# What is in the state folder: only what a training downloaded is removed, once no install is at that release.
echo mine > "$H/testapp-mine.apk"; echo old > "$H/testapp-1.0.0.apk"
printf '%s\n' "$SUM" "/Volumes/not connected, apksim check/apksim" > "$H/testapp-9.9.5.apk.installs"; cp "$T/right.apk" "$H/testapp-9.9.5.apk"
for v in 9.9.6 9.9.7 9.9.8; do
  cp "$T/right.apk" "$M/apksim-testapp-$v.apk"
  echo $v > "$P/work/release"; installed "release $v" 0 "app.aot" right
  if [[ $v == 9.9.7 ]]; then echo $v > "$P2/work/release"; FROM="$P2" installed "  and another install of it" 0 "app.aot" right; fi
  if [[ $v == 9.9.8 ]]; then echo "changed since" >> "$H/testapp-$v.apk"; fi
done
echo 9.9.9 > "$P/work/release"
installed "the next release, the test app downloaded before" 0 "app.aot" right
kept testapp-mine.apk testapp-1.0.0.apk testapp-9.9.5.apk testapp-9.9.7.apk testapp-9.9.8.apk testapp-9.9.9.apk
gone testapp-9.9.6.apk testapp-9.9.6.apk.installs
echo 9.9.9 > "$P2/work/release"
installed "training on an APK, the other install upgraded too" 0 "app.aot" app "$T/app.apk"
kept testapp-mine.apk testapp-1.0.0.apk testapp-9.9.5.apk testapp-9.9.8.apk testapp-9.9.9.apk
gone testapp-9.9.7.apk
rm "$KEPT"*; cp "$T/wrong.apk" "$KEPT"
installed "another file where the test app goes" 0 "does not match" right
if cmp -s "$T/wrong.apk" "$KEPT".2*; then ok "  it is kept under another name"; else bad "  it is gone: $(ls "$H")"; fi

# An installed release trains on its own test app, by the hash it carries, and on nothing else.
cp "$T/wrong.apk" "$P/work/testapp.apk"; rm "$KEPT"*
installed "a test app in the install that is not the release's" 0 "does not match" right
mkdir -p "$P/testapks/composeapp/app/build/outputs/apk/debug"; cp "$T/wrong.apk" "$P/testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk"
: > "$P/work/testapp.sha256"
installed "a release with an empty hash" 1 "testapp.sha256 is missing or empty" "" --background
reason "testapp.sha256 is missing or empty"
rm "$P/work/testapp.sha256" "$H/train.failed"
installed "a release with no hash" 1 "testapp.sha256 is missing or empty" ""
echo "$SUM" > "$P/work/testapp.sha256"; cp "$T/right.apk" "$P/work/testapp.apk"; rm -f "$KEPT"* "$M"/* "$H/train.failed"
launch "a launch before the first training, the test app in the install" "in the background" "downloading"
installed "the test app in the install, nothing to download" 0 "app.aot" right --background
gone testapp-9.9.9.apk
wait "$FIRST" || fails=1
FIRST=""; cat "$T/first"
exit $fails
