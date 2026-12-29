#!/bin/bash
# An app in apksim's sandbox must not get macOS to run a program, or open a file, outside it (macOS only: the launcher's
# sandbox-exec profile, through APKSIM_SANDBOX_TEST), in the ordinary, the --no-network and the beam profile. What apksim
# itself hands to the Mac goes through one helper, apksim-open (native/open.m, compiled here as build-native.sh does),
# which takes web and mail links and the instance's own screenshots folder, and nothing else.
# The bait is a background-only app of the test's own that notes it ran. Nothing opens a window, sends an Apple event or visits a page: the helper is asked with `check`, which
# does everything but open.
set -euo pipefail
unset CDPATH
[[ "$(uname -s)" == Darwin ]] || { echo "check-sandbox-open: macOS only, skipped"; exit 0; }
cd "$(dirname "$0")/.."
# Check mktemp separately: cd "" can succeed and make the current directory the cleanup target.
T="$(mktemp -d)"
T="$(cd -P -- "${T:?}" && pwd -P)"
LSREGISTER=/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister
cleanup() {
  # The bait's registrations with LaunchServices, which only this run's folder had.
  find "$T" -name '*.app' -prune -exec "$LSREGISTER" -u {} \; >/dev/null 2>&1 || true
  # The launcher's link to the stand-in install's libraries, which is not in $T.
  find "${TMPDIR:-/tmp}/" -maxdepth 1 -name "apksim-rt-*" -lname "$T/*" -delete 2>/dev/null || true
  [[ -z "${H:-}" ]] || { find "$H" -name '*.app' -prune -exec "$LSREGISTER" -u {} \; >/dev/null 2>&1 || true; rm -rf "$H"; }
  rm -rf "$T"
}
trap cleanup EXIT
# The made-up HOME is not under the temporary folder: LaunchServices registers no app there.
mkdir -p work
H="$(mktemp -d "$PWD/work/check-sandbox-open.XXXXXX")"
H="$(cd -P -- "${H:?}" && pwd -P)"
export HOME="$H" APKSIM_HOME="$T/state" APKSIM_CONFIG_DIR="$T/config"
unset APKSIM_NO_PIN APKSIM_SANDBOXED APKSIM_NOCACHE APKSIM_BEAM_SANDBOX
mkdir -p "$HOME/.ssh" "$APKSIM_HOME" "$APKSIM_CONFIG_DIR"
fails=0
check() { if [[ "$2" == *"$3"* ]]; then echo "ok   $1"; else echo "FAIL $1: wanted '$3' in: $2"; fails=1; fi; }

# A folder the launcher runs as far as its sandbox (check-sandbox-writes.sh), with the helper.
INST="$T/inst"
mkdir -p "$INST/scripts" "$INST/work/runtime/lib" "$INST/work/lib" "$INST/work/jdk-24/Contents/Home/bin"
# The stand-in JVM is also the probe of what the sandbox lets a process do (`java --may OPERATION...`), and does nothing
# otherwise: the JVM is the one program of this test's that the beam profile starts, so no interpreter would run there.
cat > "$T/java.c" <<'C'
#include <stdio.h>
#include <string.h>
#include <unistd.h>
extern int sandbox_check(pid_t, const char *, int, ...);
int main(int argc, char **argv) {
  if (argc < 2 || strcmp(argv[1], "--may")) return 0;
  for (int i = 2; i < argc; i++) printf("may %s: %s\n", argv[i], sandbox_check(getpid(), argv[i], 0) ? "refused" : "allowed");
  return 0;
}
C
JAVA="$INST/work/jdk-24/Contents/Home/bin/java"
clang -O2 -Wall -Werror -o "$JAVA" "$T/java.c"
cp scripts/use.sh "$INST/scripts/"
# The test's script runs without the launcher's preloads: where DYLD_* variables reach a system command (no System
# Integrity Protection, as on CI's Macs), dyld aborts /bin/sh, which is arm64e, on --no-network's arm64 library.
hook='"${ENVP[@]+"${ENVP[@]}"}" /bin/sh -c "$APKSIM_SANDBOX_TEST"'
grep -qF "$hook" apksim || { echo "FAIL check-sandbox-open: the launcher's test hook changed; update this script"; exit 1; }
python3 - "$hook" apksim "$INST/apksim" <<'PY'
import sys
hook, source, to = sys.argv[1:]
open(to, "w").write(open(source).read().replace(hook, '/bin/sh -c "$APKSIM_SANDBOX_TEST"'))
PY
chmod +x "$INST/apksim"
printf '#!/bin/sh\n' > "$INST/work/runtime/apksim-client"; chmod +x "$INST/work/runtime/apksim-client"
: > "$INST/work/runtime/lib/stand-in.jar"; : > "$INST/work/apksim.jar"; : > "$T/app.apk"
clang -O2 -dynamiclib -o "$INST/work/runtime/libloopback.dylib" native/loopback.c  # --no-network starts only with it
OPENER="$INST/work/runtime/apksim-open"
RESTRICT="-Wl,-sectcreate,__RESTRICT,__restrict,/dev/null"  # as build-native.sh links it
if [[ -f native/open.m ]]; then
  clang -O2 -fobjc-arc -Wall -Werror "$RESTRICT" -framework AppKit -o "$OPENER" native/open.m
  codesign -f -s - -o runtime -i dev.apksim.open "$OPENER" 2>/dev/null
fi

# The bait: writes where it is told that it ran, then ends. A background-only app. It writes in $T and reads nothing:
# the Mac opens it outside the sandbox, and an app it starts that way, touching a file in this checkout on an external
# volume, would have macOS ask the person at the screen whether it may.
cat > "$T/bait.c" <<'C'
#include <stdio.h>
int main(void) {
  FILE *m = fopen(MARKER, "w");
  if (m) fputs("ran\n", m);
  return 0;
}
C
bait() {  # bait NAME: NAME.app in $BAITDIR (or $T), which notes into $T/NAME.ran
  local app="${BAITDIR:-$T}/$1.app"
  mkdir -p "$app/Contents/MacOS"
  clang -DMARKER="\"$T/$1.ran\"" -o "$app/Contents/MacOS/bait" "$T/bait.c"
  cat > "$app/Contents/Info.plist" <<P
<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
<key>CFBundleIdentifier</key><string>dev.apksim.check.open.$$.$1</string>
<key>CFBundleExecutable</key><string>bait</string>
<key>CFBundlePackageType</key><string>APPL</string>
<key>LSBackgroundOnly</key><true/>
<key>CFBundleDocumentTypes</key><array><dict><key>CFBundleTypeExtensions</key><array><string>apksimbait$$</string></array>
<key>CFBundleTypeRole</key><string>Viewer</string></dict></array>
</dict></plist>
P
}
: > "$T/doc.apksimbait$$"

# inside SCRIPT: runs it in the profile of a launch from the stand-in install.
inside() { APKSIM_STANDBY=0 APKSIM_SANDBOX_TEST="$1" "$INST/apksim" ${FLAGS[@]+"${FLAGS[@]}"} "$T/app.apk" 2>&1 || true; }
# The bait ran (it takes a moment after `open` returns) or did not (open refused: nothing to wait for).
ran() {
  if [[ "$1" == *"$2: asked"* ]]; then for _ in $(seq 1 100); do [[ -s "$T/$2.ran" ]] && break; sleep 0.1; done; fi
  if [[ -s "$T/$2.ran" ]]; then cat "$T/$2.ran"; else echo "did not run"; fi
}
helper() {  # helper LABEL ARGS...: a line of script that reports the helper's answer
  local label="$1" args=""; shift
  for a in "$@"; do args+=" $(printf '%q' "$a")"; done
  echo "if /usr/bin/env -i \"$OPENER\" $args >/dev/null 2>&1; then echo \"$label: ok\"; else echo \"$label: refused\"; fi"
}

for profile in default no-network beam; do
  FLAGS=()
  unset APKSIM_BEAM_SANDBOX
  [[ $profile == no-network ]] && FLAGS=(--no-network)
  [[ $profile == beam ]] && export APKSIM_BEAM_SANDBOX=1
  bait "$profile-app"; bait "$profile-doc"
  BAITDIR="$H" bait "$profile-register"
  out="$(inside "open -g -j \"$T/$profile-app.app\" 2>/dev/null && echo \"$profile-app: asked\"
open -g -j -a \"$T/$profile-doc.app\" \"$T/doc.apksimbait$$\" 2>/dev/null && echo \"$profile-doc: asked\"
if \"$LSREGISTER\" -f \"$H/$profile-register.app\" >/dev/null 2>&1; then echo \"register: done\"; else echo \"register: refused\"; fi
\"$JAVA\" --may lsopen appleevent-send job-creation")"
  check "$profile: nor is an app registered for the Mac to open later" "$out" "register: refused"
  check "$profile: an app is not opened outside the sandbox" "$(ran "$out" "$profile-app")" "did not run"
  check "$profile: nor by opening a document with it" "$(ran "$out" "$profile-doc")" "did not run"
  check "$profile: no LaunchServices" "$out" "may lsopen: refused"
  check "$profile: no Apple events" "$out" "may appleevent-send: refused"
  check "$profile: no launchd jobs" "$out" "may job-creation: refused"
done
unset APKSIM_BEAM_SANDBOX

STATE="$(cd -P "$APKSIM_HOME" && pwd -P)"
mkdir -p "$STATE/screenshots" "$STATE/tmp" "$T/elsewhere/screenshots"
FLAGS=()
out="$(inside "$(
  helper web check url https://example.com/a?b=c
  helper plain check url http://127.0.0.1:8080/
  helper mail check url 'mailto:a@example.com?subject=Hi'
  helper file check url file:///System/Applications/Calculator.app
  helper path check url /System/Applications/Calculator.app
  helper relative check url example.com
  helper script check url 'javascript:alert(1)'
  helper scheme check url x-apple.systempreferences:root
  helper hostless check url http:///tmp/x
  helper line check url $'https://example.com/\nfile:///x'
  helper attach check url 'mailto:a@example.com?attach=/etc/hosts'
  helper attachcode check url 'mailto:a@example.com?subject=x&%41ttachment=/etc/hosts'
  helper option check url -a
  helper extra check url https://example.com/ /System/Applications/Calculator.app
  helper bare https://example.com/
  helper system check app /System/Applications/Calculator.app
  helper planted check app "$T/default-app.app"
  helper folder check reveal "$STATE"
  helper other check reveal "$T/elsewhere"
)")"
for c in web plain mail system folder; do check "the helper takes: $c" "$out" "$c: ok"; done
for c in file path relative script scheme hostless line attach attachcode option extra bare planted other; do
  check "the helper refuses: $c" "$out" "$c: refused"
done
# The caller's environment does not reach the helper's frameworks: it takes a start with none and refuses any variable.
# Nor does it start itself again with a clean one: the path it was started by may be a link of the caller's, which the
# caller can point at a program of its own meanwhile, and that would run outside the sandbox.
ln -s "$OPENER" "$STATE/tmp/link-to-helper"
printf '#include <stdio.h>\n__attribute__((constructor)) static void in(void) { puts("injected"); }\n' > "$T/inject.c"
clang -dynamiclib -o "$T/inject.dylib" "$T/inject.c"
start() {  # start LABEL PROGRAM [VAR=VALUE...]: a line of script that reports whether the helper takes this start
  local label="$1" program="$2" vars=""; shift 2
  for v in "$@"; do vars+=" $(printf '%q' "$v")"; done
  echo "if /usr/bin/env -i$vars \"$program\" check env - 2>&1; then echo \"$label: ok\"; else echo \"$label: refused\"; fi"
}
out="$(inside "$(
  start empty "$OPENER"
  start home "$OPENER" "HOME=$T"
  start fixed "$OPENER" "CFFIXED_USER_HOME=$T"
  start mark "$OPENER" APKSIM_OPEN_CLEAN=1
  start library "$OPENER" "DYLD_INSERT_LIBRARIES=$T/inject.dylib"
  start link "$STATE/tmp/link-to-helper" APKSIM_PLANTED=1
)")"
check "the helper takes a start with no variables" "$out" "empty: ok"
for c in home fixed mark link; do check "the helper refuses a caller's variable: $c" "$out" "$c: refused"; done
# dyld drops its own variables for a hardened program, so that start may be taken: what matters is what was loaded.
if [[ "$out" == *injected* ]]; then echo "FAIL the caller's library was loaded into the helper"; fails=1; else echo "ok   no library of the caller's is loaded"; fi
# The opening itself, from inside the sandbox, without a browser: a copy of the helper that also takes a scheme of this
# run's own, which the bait claims. The bait is in the home folder, which the app cannot write; a copy the app could have
# written is not handed the link.
sed 's|BOOL web = \[lower hasPrefix:@"http://"\]|if ([lower hasPrefix:@"apksimcheck'"$$"':"]) return [NSURL URLWithString:text];\
  &|' native/open.m > "$T/open-check.m"
grep -q "apksimcheck$$" "$T/open-check.m" || { echo "FAIL check-sandbox-open: native/open.m changed; update the sed"; exit 1; }
clang -O2 -fobjc-arc "$RESTRICT" -framework AppKit -o "$OPENER" "$T/open-check.m"
claim() {  # claim NAME: NAME's bait claims this run's scheme and LaunchServices learns of it
  plutil -insert CFBundleURLTypes -json "[{\"CFBundleURLName\":\"dev.apksim.check\",\"CFBundleURLSchemes\":[\"apksimcheck$$\"]}]" "${BAITDIR:-$T}/$1.app/Contents/Info.plist"
  "$LSREGISTER" -f "${BAITDIR:-$T}/$1.app"
}
bait planted-link; claim planted-link
out="$(inside "$(helper planted url "apksimcheck$$://x")")"
check "a link is not handed to an app the caller could have written" "$out" "planted: refused"
"$LSREGISTER" -u "$T/planted-link.app"
BAITDIR="$HOME" bait handler; BAITDIR="$HOME" claim handler
out="$(inside "$(helper opened url "apksimcheck$$://x")")"
check "the helper hands a link to the Mac from inside the sandbox" "$out" "opened: ok"
for _ in $(seq 1 100); do [[ -s "$T/handler.ran" ]] && break; sleep 0.1; done
check "and the Mac opens it" "$(cat "$T/handler.ran" 2>/dev/null || echo "did not run")" "ran"
# The folder to show is a folder, not a link the app put in its place.
rmdir "$STATE/screenshots"; ln -s "$T/elsewhere" "$STATE/screenshots"
out="$(inside "$(helper linked check reveal "$STATE")")"
check "the helper refuses: a link for the screenshots folder" "$out" "linked: refused"
# Under --no-network and in the beam profile the helper has no way out.
FLAGS=(--no-network)
out="$(inside "$(helper web check url https://example.com/)")"
check "--no-network: the helper opens nothing" "$out" "web: refused"
FLAGS=()
out="$(APKSIM_BEAM_SANDBOX=1 inside "$(helper web check url https://example.com/)")"
check "beam: the helper opens nothing" "$out" "web: refused"
exit $fails
