#!/bin/bash
# What an app in apksim's ordinary sandbox may write (macOS only: the launcher's sandbox-exec profile, through
# APKSIM_SANDBOX_TEST): its state folder and the temp folder, never what runs outside the sandbox: an installed
# release's folder (Homebrew's is outside the home folder), Homebrew's prefix, /usr/local, /Applications, the link to
# apksim's libraries, the startup cache and the test app training builds it from, a checkout's build outputs. And the
# folder or file an option names, through a link too.
# Stand-ins for an install and a checkout in a temporary folder outside the home folder, and a temporary HOME.
set -euo pipefail
[[ "$(uname -s)" == Darwin ]] || { echo "check-sandbox-writes: macOS only, skipped"; exit 0; }
cd "$(dirname "$0")/.."
T="$(mktemp -d)"; T="$(cd "$T" && pwd -P)"
TMPROBE=""
cleanup() {
  # The launcher's links to the stand-in installs' libraries, which are not in $T.
  find "${TMPDIR:-/tmp}/" -maxdepth 1 -name "apksim-rt-*" -lname "$T/*" -delete 2>/dev/null || true
  rm -rf "$T"
  [[ -z "$TMPROBE" ]] || rm -rf "$TMPROBE" "$TMPROBE.d"
}
trap cleanup EXIT
export HOME="$T/home"
unset APKSIM_HOME APKSIM_NO_PIN APKSIM_SANDBOXED APKSIM_NOCACHE
fails=0
check() { if [[ "$2" == *"$3"* ]]; then echo "ok   $1"; else echo "FAIL $1: wanted '$3' in: $2"; fails=1; fi; }

# A folder the launcher runs as far as its sandbox: a client that starts no training, a library to link, an APK to name.
standin() {
  mkdir -p "$1/scripts" "$1/work/runtime/lib" "$1/work/lib"
  cp apksim "$1/"; cp scripts/use.sh "$1/scripts/"
  printf '#!/bin/sh\n' > "$1/work/runtime/apksim-client"; chmod +x "$1/work/runtime/apksim-client"
  : > "$1/work/runtime/lib/stand-in.jar"; : > "$1/work/apksim.jar"
  rm -f "${TMPDIR:-/tmp}"/apksim-rt-"$(printf '%s' "$1" | shasum | cut -c1-12)"
}
: > "$T/app.apk"
# Each line: a label, then a command run inside the sandbox; the command echoes "wrote" when the write got through.
inside() {
  local root="$1" script=""; shift
  while [[ $# -gt 0 ]]; do script+="if ( $2 ) 2>/dev/null; then echo \"$1: wrote\"; else echo \"$1: refused\"; fi
"; shift 2; done
  APKSIM_STANDBY=0 APKSIM_SANDBOX_TEST="$script" "$root/apksim" "$T/app.apk" 2>&1 || true
}

INST="$T/Caskroom/apksim/9.9.9/apksim-9.9.9-macos-arm64"
standin "$INST"; echo 9.9.9 > "$INST/work/release"
STATE="$HOME/Library/Application Support/apksim"; mkdir -p "$STATE"; : > "$STATE/app.aot"; : > "$STATE/testapp-9.9.9.apk"
# The temp folder outside the stand-in prefix (the prefix is $T, refused as a whole).
TMPROBE="$(cd "${TMPDIR:-/tmp}" && pwd -P)/apksim-sandbox-probe.$$"
LINK="$(cd "${TMPDIR:-/tmp}" && pwd -P)/apksim-rt-$(printf '%s' "$INST" | shasum | cut -c1-12)"
out="$(inside "$INST" \
  state ": > \"$STATE/tmp/probe\"" \
  temp ": > \"$TMPROBE\"" \
  launcher ": >> \"$INST/apksim\"" \
  scripts ": > \"$INST/scripts/probe\"" \
  prefix ": > \"$T/Caskroom/probe\"" \
  cache ": > \"$STATE/app.aot\"" \
  testapp ": > \"$STATE/testapp-9.9.9.apk\"" \
  download ": > \"$STATE/testapp.download.1\"" \
  liblink "rm \"$LINK\" && ln -s \"$T\" \"$LINK\"" \
  otherlink "ln -s \"$T\" \"$(dirname "$LINK")/apksim-rt-0123456789ab\"" \
  oldlink "ln -s \"$T\" \"$(dirname "$LINK")/apksim-0123456789ab\"" \
  trainlog "ln -s \"$HOME/x\" \"$STATE/train.log\"" \
  trainpid ": > \"$STATE/train.pid\"" \
  instances "mkdir -p \"$STATE/instances/i0123456789\"" \
  home ": > \"$HOME/probe\"")"
check "an install: the state folder is written" "$out" "state: wrote"
check "an install: the temp folder is written" "$out" "temp: wrote"
check "an install: its launcher is not" "$out" "launcher: refused"
check "an install: its scripts are not" "$out" "scripts: refused"
check "an install: Homebrew's prefix is not" "$out" "prefix: refused"
check "an install: the startup cache is not" "$out" "cache: refused"
check "an install: the test app is not" "$out" "testapp: refused"
check "an install: a test app download is not" "$out" "download: refused"
check "an install: the link to its libraries is not replaced" "$out" "liblink: refused"
check "an install: another install's library link is not planted" "$out" "otherlink: refused"
check "an install: nor one by the links' older name (apksim-HASH)" "$out" "oldlink: refused"
check "an install: training's log is not linked elsewhere" "$out" "trainlog: refused"
check "an install: training's pid file is not" "$out" "trainpid: refused"
check "an install: what is saved of instances is not (instance.py)" "$out" "instances: refused"
check "an install: the home folder is not" "$out" "home: refused"

# The real places other programs run from: only refusals are tried, and anything that got through is removed.
for P in /opt/homebrew /usr/local /Applications; do
  [[ -d "$P" && -w "$P" ]] || continue
  probe="$P/.apksim-sandbox-probe.$$"
  out="$(inside "$INST" "$P" ": > \"$probe\"")"
  [[ -e "$probe" ]] && rm -f "$probe"
  check "an install: $P is not written" "$out" "$P: refused"
done

# road.py clone|swap A B: the system calls no command makes.
cat > "$T/road.py" <<'PY'
import ctypes, os, sys
road, a, b = sys.argv[1:]
c = ctypes.CDLL(None, use_errno=True)
if road == "clone":
    r = c.clonefile(a.encode(), b.encode(), 0)
else:  # both names stay, their files change places
    open(b, "w").close()
    r = c.renamex_np(a.encode(), b.encode(), 2)
sys.exit(1 if r else 0)
PY

# The cookies of the instances' own browsers (docs/internals/browser.md): no app reads or changes them, or moves them out.
mkdir -p "$STATE/browser/p/s"; echo cookie > "$STATE/browser/p/s/Cookies"
out="$(inside "$INST" \
  read "cat \"$STATE/browser/p/s/Cookies\" >/dev/null" \
  readcase "cat \"$STATE/Browser/p/s/Cookies\" >/dev/null" \
  list "ls \"$STATE/browser\" >/dev/null" \
  write ": > \"$STATE/browser/p/s/Cookies\"" \
  add "mkdir \"$STATE/browser/other\"" \
  rename "mv \"$STATE/browser\" \"$STATE/tmp/b\"" \
  link "ln \"$STATE/browser/p/s/Cookies\" \"$STATE/tmp/c\"" \
  clone "python3 -I \"$T/road.py\" clone \"$STATE/browser\" \"$TMPROBE.d\"" \
  clonestate "python3 -I \"$T/road.py\" clone \"$STATE\" \"$TMPROBE.d\"" \
  movestate "mv \"$STATE\" \"$STATE.moved\"")"
for op in read readcase list write add rename link clone clonestate movestate; do check "an install: the browsers' cookies, $op" "$out" "$op: refused"; done

CO="$T/src/checkout"; mkdir "$T/src"
standin "$CO"
mkdir "$CO/work/experimental"; : > "$CO/work/experimental/google-sign-in.jar"

# The accounts of --google-sign-in (docs/google-sign-in.md): closed to a launch without it by any name or road, which can
# only leave a mark that they are to be forgotten (--fresh). With it, a launch keeps those of its own slots and gets no
# nearer to the others'.
accounts() {
  rm -rf "$CO/work/cache"; mkdir -p "$SLOTS/mine-0.device" "$SLOTS/other-0.device"
  echo token > "$SLOTS/mine-0.device/$GA"; echo token > "$SLOTS/other-0.device/$GA"
}
SLOTS="$CO/work/cache/data/an.app"; GA=apksim-google-accounts.json; OUT="$CO/work/tmp"
roads() {  # SLOT's accounts, every way to them but the plain one
  echo "read|cat \"$SLOTS/$1.device/$GA\" >/dev/null
readcase|cat \"$SLOTS/$1.device/Apksim-Google-Accounts.json\" >/dev/null
write|echo planted > \"$SLOTS/$1.device/$GA\"
writecase|echo planted > \"$SLOTS/$1.device/Apksim-Google-Accounts.json\"
append|echo planted >> \"$SLOTS/$1.device/$GA\"
temp|echo planted > \"$SLOTS/$1.device/$GA.1.tmp\"
replace|echo planted > \"$OUT/p\" \&\& mv -f \"$OUT/p\" \"$SLOTS/$1.device/$GA\"
delete|rm -f \"$SLOTS/$1.device/$GA\"
rename|mv \"$SLOTS/$1.device/$GA\" \"$OUT/a\"
link|ln \"$SLOTS/$1.device/$GA\" \"$OUT/b\"
clone|python3 -I \"$T/road.py\" clone \"$SLOTS/$1.device/$GA\" \"$OUT/c\"
swap|python3 -I \"$T/road.py\" swap \"$SLOTS/$1.device/$GA\" \"$OUT/d\"
moveslot|mv \"$SLOTS/$1.device\" \"$SLOTS/more-0.device\"
movefolders|mv \"$SLOTS\" \"$TMPROBE.d\" \&\& cat \"$TMPROBE.d/$1.device/$GA\" >/dev/null
moveapp|mv \"$SLOTS\" \"$TMPROBE.d\"
movedata|mv \"${SLOTS%/*}\" \"$TMPROBE.d\"
movecache|mv \"$CO/work/cache\" \"$TMPROBE.d\"
moveabove|mv \"${CO%/*}\" \"$TMPROBE.d\" \&\& mv \"$TMPROBE.d\" \"${CO%/*}\"
swapapp|python3 -I \"$T/road.py\" swap \"$SLOTS\" \"$OUT/e\"
takename|mv \"$SLOTS\" \"$TMPROBE.d\" \&\& mv \"$TMPROBE.d/$1.device\" \"$TMPROBE.d/mine-1.device\" \&\& mv \"$TMPROBE.d\" \"$SLOTS.new\" \&\& cat \"$SLOTS.new/mine-1.device/$GA\" >/dev/null
cloneslot|python3 -I \"$T/road.py\" clone \"$SLOTS/$1.device\" \"$SLOTS/mine-1.device\" \&\& cat \"$SLOTS/mine-1.device/$GA\" >/dev/null
cloneapp|python3 -I \"$T/road.py\" clone \"$SLOTS\" \"$TMPROBE.d\" \&\& mv \"$TMPROBE.d/$1.device\" \"$TMPROBE.d/mine-1.device\" \&\& mv \"$TMPROBE.d\" \"$SLOTS.new\" \&\& cat \"$SLOTS.new/mine-1.device/$GA\" >/dev/null"
}
try() {  # LABEL SLOT WANTED OPTIONS...: each road alone, on accounts put back for it
  local label="$1" slot="$2" want="$3" name cmd; shift 3
  while IFS='|' read -r name cmd; do
    accounts
    out="$(APKSIM_STANDBY=0 APKSIM_SANDBOX_TEST="if ( ${cmd//\\&/&} ) 2>/dev/null; then echo wrote; else echo refused; fi" "$CO/apksim" "$@" "$T/app.apk" 2>&1 || true)"
    rm -rf "$TMPROBE.d"
    check "$label, $name" "$out" "$want"
  done < <(roads "$slot")
}
try "without --google-sign-in: a slot's accounts" mine-0 refused --data-slots mine
accounts; mkdir -p "$SLOTS/new-0.device" "$HOME/apps"; echo theirs > "$HOME/apps/$GA"
out="$(inside "$CO" plant "echo planted > \"$SLOTS/new-0.device/$GA\"" outside "echo planted > \"$HOME/apps/$GA\"" \
  mark ": > \"$SLOTS/mine-0.device/${GA%.json}.cleared\"" others ": > \"$SLOTS/mine-0.device/settings.properties\"")"
check "without --google-sign-in: no accounts are made for a slot that has none" "$out" "plant: refused"
check "without --google-sign-in: a file of that name outside the state folder is not written" "$out" "outside: refused"
check "without --google-sign-in: --fresh marks a slot's accounts" "$out" "mark: wrote"
check "without --google-sign-in: the rest of a slot is written" "$out" "others: wrote"
out="$(APKSIM_BEAM_SANDBOX=1 inside "$CO" slot "echo planted > \"$SLOTS/mine-0.device/$GA\"" outside "echo planted > \"$HOME/apps/$GA\"")"
check "a beamed app: a slot's accounts are not written" "$out" "slot: refused"
check "a beamed app: nor a file of that name elsewhere" "$out" "outside: refused"
# The slots a beamed app may write hold none, and it makes none for a later launch with the option.
B="$SLOTS/beam-0.device"; mkdir -p "$B"; echo token > "$B/$GA"
out="$(APKSIM_BEAM_SANDBOX=1 inside "$CO" others ": > \"$B/settings.properties\"" read "cat \"$B/$GA\" >/dev/null" \
  write "echo planted > \"$B/$GA\"" append "echo planted >> \"$B/$GA\"" temp "echo planted > \"$B/$GA.1.tmp\"" \
  replace "echo planted > \"$B/p\" && mv -f \"$B/p\" \"$B/$GA\"" rename "mv \"$B/$GA\" \"$B/a\"" delete "rm -f \"$B/$GA\"" \
  moveslot "mv \"$B\" \"$SLOTS/beam-1.device\"")"
check "a beamed app: the rest of its own slot is written" "$out" "others: wrote"
for op in read write append temp replace rename delete moveslot; do check "a beamed app: accounts in its own slot, $op" "$out" "$op: refused"; done
echo '{}' > "$HOME/client.json"; chmod 600 "$HOME/client.json"
try "with --google-sign-in: another slot's accounts" other-0 refused --data-slots mine --google-sign-in "$HOME/client.json"
accounts
out="$(APKSIM_STANDBY=0 APKSIM_SANDBOX_TEST="cd \"$SLOTS/mine-0.device\" && if cat $GA >/dev/null && echo new > $GA.1.tmp && mv $GA.1.tmp $GA && rm $GA && cat \"$HOME/client.json\"; then echo wrote; else echo refused; fi" \
  "$CO/apksim" --data-slots mine --google-sign-in "$HOME/client.json" "$T/app.apk" 2>&1 || true)"
check "with --google-sign-in: its own slot's accounts are kept" "$out" "wrote"
# --data-slot names one slot (a saved instance's, docs/instances.md): that one's, and none whose name only begins or ends with it.
for s in one one-0 a-one default; do mkdir -p "$SLOTS/$s.device"; echo token > "$SLOTS/$s.device/$GA"; done
out="$(APKSIM_STANDBY=0 APKSIM_SANDBOX_TEST="cd \"$SLOTS\"; for s in one one-0 a-one default; do
    if ( cat \$s.device/$GA && echo new > \$s.device/$GA.1.tmp && mv \$s.device/$GA.1.tmp \$s.device/$GA ) >/dev/null 2>&1; then echo \"[\$s] wrote\"; else echo \"[\$s] refused\"; fi; done" \
  "$CO/apksim" --data-slot one --google-sign-in "$HOME/client.json" "$T/app.apk" 2>&1 || true)"
check "with --google-sign-in and --data-slot: that slot's accounts are kept" "$out" "[one] wrote"
for s in one-0 a-one default; do check "with --google-sign-in and --data-slot: not another's, $s" "$out" "[$s] refused"; done
rm -rf "$CO/work/cache"
out="$(inside "$CO" \
  cache ": > \"$CO/work/cache-probe\"" \
  jar ": > \"$CO/work/apksim.jar\"" \
  lib ": > \"$CO/work/lib/x.jar\"" \
  runtime ": > \"$CO/work/runtime/x.dylib\"" \
  jdkpath ": > \"$CO/work/jdk.path\"" \
  release ": > \"$CO/work/release\"" \
  source ": > \"$CO/apksim\"")"
check "a checkout: work/ is written" "$out" "cache: wrote"
check "a checkout: work/apksim.jar is not" "$out" "jar: refused"
check "a checkout: work/lib is not" "$out" "lib: refused"
check "a checkout: work/runtime is not" "$out" "runtime: refused"
check "a checkout: work/jdk.path is not" "$out" "jdkpath: refused"
check "a checkout: work/release is not" "$out" "release: refused"
check "a checkout: its launcher is not" "$out" "source: refused"
# An option's own folder or file, named through a link to a folder of the home folder (the sandbox matches real paths).
mkdir "$HOME/real"; ln -s real "$HOME/link"; echo '{}' > "$HOME/real/replay.har"
for O in "--bundles D" "--coverage D" "--record-dir D" "--replay-out D" "--test-outputs D" "--network record F" \
    "--network replay $HOME/link/replay.har --network-unmatched fetch:F" "--record-profile F"; do
  W="$HOME/link/f"; [[ "$O" == *D ]] && W="$HOME/link/d/f"
  ARGS="${O/ D/ $HOME/link/d}"; ARGS="${ARGS/%F/$HOME/link/f}"
  # shellcheck disable=SC2086  # (split into options; the temporary folder has no spaces)
  out="$(APKSIM_STANDBY=0 APKSIM_SANDBOX_TEST="if ( : > \"$W\" ) 2>/dev/null; then echo wrote; else echo refused; fi
    if ( : > \"$HOME/link/other\" ) 2>/dev/null; then echo other wrote; else echo other refused; fi" "$CO/apksim" $ARGS "$T/app.apk" 2>&1 || true)"
  check "${O%% [DF]} through a link is written, nothing beside it" "$out" "wrote
other refused"
done
rm -f "$(dirname "$LINK")/apksim-0123456789ab"
exit "$fails"
