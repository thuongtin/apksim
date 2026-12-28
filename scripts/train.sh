#!/bin/bash
# Records which classes a launch touches and builds the JVM ahead-of-time cache from them.
# The cache holds the framework only, so it works for every APK. Rebuild it after changing the runtime.
# Usage: train.sh [--headless] [APK]. --headless trains without opening a window (an installed release trains in the
# background on its first launch, see the launcher). Exits 1 when the cache was not built, 3 when only the trained
# APK's own is missing (at the end).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# This install's own cache: a pin set while it trains must not hand its stages to another release (apksim use).
export APKSIM_NO_PIN=1
HEADLESS=()
if [[ "${1:-}" == --headless ]]; then HEADLESS=(--headless); shift; fi
# --background: started by the launcher on a launch (see there), which may happen at every launch while offline.
BACKGROUND=""
if [[ "${1:-}" == --background ]]; then BACKGROUND=1; shift; fi
# Where the launcher keeps its state (see "STATE" there): work/ in a checkout; for an installed release ~/Library/Application
# Support/apksim on a Mac (a space in it: every use below is quoted), $XDG_STATE_HOME/apksim (else ~/.local/state/apksim) elsewhere.
if [[ -n "${APKSIM_HOME:-}" ]]; then STATE="$APKSIM_HOME"
elif [[ -f "$ROOT/work/release" ]]; then
  if [[ "$(uname -s)" == Darwin ]]; then STATE="$HOME/Library/Application Support/apksim"
  else STATE="${XDG_STATE_HOME:-$HOME/.local/state}/apksim"; fi
else STATE="$ROOT/work"; fi
mkdir -p "$STATE"
# The version of an installed release (work/release), "" in a checkout.
INSTALLED=""; RELEASE=""
if [[ -f "$ROOT/work/release" ]]; then INSTALLED=1; read -r RELEASE < "$ROOT/work/release" || true; fi
GIVEN=""; [[ $# -eq 0 ]] || GIVEN=given
# A file's hash, "" when it cannot be read.
# A minimal Linux has coreutils' sha256sum and no shasum (Perl's); a Mac has shasum.
sha256() { { if command -v shasum >/dev/null; then shasum -a 256 "$1"; else sha256sum "$1"; fi; } 2>/dev/null | cut -d' ' -f1; }
# put FILE LINE...: FILE with these lines, by rename: never through a link, and what was there stays when the disk is full.
put() {
  local to="$1"; shift
  { printf '%s\n' "$@" > "$to.$$" && mv -f "$to.$$" "$to"; } 2>/dev/null || { rm -f "$to.$$"; return 1; }
}
# train.failed holds why the last training failed, for the launches until one succeeds to say (start_training in the
# launcher; train.log is started over by each of them): the reason, then the install it is about (its folder and
# release: a state folder outlives an upgrade, and installs share it), then `given` for a training on an APK that was
# passed.
failed() { put "$STATE/train.failed" "$1" "$ROOT" "$RELEASE" "$GIVEN"; }
die() { echo "train.sh: $1" >&2; failed "$1" || true; exit 1; }
training() { local pid=""; { read -r pid < "$STATE/train.pid"; } 2>/dev/null || true; [[ -n "$pid" ]] && kill -0 "$pid" 2>/dev/null; }
# A failed training is tried again from a launch at most once an hour; apksim --train always. Not held back by a failure
# of another install or an older build, nor by one on an APK that was passed, which this training is not on. The
# training that is running has a reason in there too (below), so whether one is comes after reading it.
held_back() {
  local root="" release="" given=""
  WHY=""
  { { read -r WHY; read -r root; read -r release; read -r given; } < "$STATE/train.failed"; } 2>/dev/null || true
  [[ -n "$WHY" && "$root" == "$ROOT" && "$release" == "$RELEASE" && -z "$given" ]] || return 1
  [[ ! "$ROOT/work/apksim.jar" -nt "$STATE/train.failed" && -n "$(find "$STATE/train.failed" -mmin -60 2>/dev/null)" ]] || return 1
  ! training
}
if [[ -n "$BACKGROUND" ]] && held_back; then
  echo "train.sh: the training failed less than an hour ago ($WHY); not trying again yet (apksim --train does)" >&2
  exit 0
fi
HOW="build the test app (./gradlew :app:assembleDebug in testapks/composeapp), run scripts/fetch-testapp.sh, or pass an APK: train.sh [--headless] APP.apk"
# WANT: the hash of the release's test app (work/testapp.sha256), when this is an install that trains on that: no other
# file is trained on, wherever it was found, because training runs it outside the sandbox.
WANT=""; RELEASE_APK=""
if [[ -n "$GIVEN" ]]; then
  APK="$1"
  # A wrong name is no failed training: the reason of an earlier one stays.
  [[ -f "$APK" ]] || { echo "train.sh: no APK to train on: $APK does not exist" >&2; echo "train.sh: $HOW" >&2; exit 1; }
elif [[ -n "$INSTALLED" ]]; then
  WANT="$({ tr -d ' \n' < "$ROOT/work/testapp.sha256"; } 2>/dev/null || true)"
  # Its own test app, when it has one (package-release.sh), else the one the first training downloads into STATE, once.
  APK="$ROOT/work/testapp.apk"
  if [[ -z "$WANT" || "$(sha256 "$APK")" != "$WANT" ]]; then
    [[ ! -e "$APK" ]] || echo "train.sh: $APK does not match the release's test app; not used" >&2
    RELEASE_APK="$STATE/testapp-$RELEASE.apk"; APK="$RELEASE_APK"
  fi
else
  # A checkout: the test app as built here, else the released one (scripts/setup.sh fetches it).
  APK="$ROOT/testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk"
  [[ -f "$APK" || ! -f "$ROOT/work/testapp.apk" ]] || APK="$ROOT/work/testapp.apk"
  # A git worktree has no build outputs of its own: the test app the main checkout built or fetched does as well (the
  # cache holds the framework only).
  if [[ ! -f "$APK" ]]; then
    COMMON="$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)"
    MAIN="${COMMON%/.git}"
    if [[ -n "$COMMON" && "$MAIN" != "$COMMON" && "$MAIN" != "$ROOT" ]]; then
      for f in "$MAIN/testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk" "$MAIN/work/testapp.apk"; do
        [[ -f "$f" ]] && { APK="$f"; break; }
      done
    fi
  fi
fi
# Training runs its launches outside the sandbox (the record stage writes where an app may not), so nothing it reads
# or writes may be a file an app could have put there: a link planted in STATE is removed before it is written through.
for f in "$STATE/train.pid" "$STATE"/train-{prewarm,record,create}.log; do [[ -L "$f" ]] && rm -f "$f"; done
unwritable() { echo "train.sh: cannot write in $STATE; the startup cache is not built" >&2; exit 1; }
# SIGKILL skips the exit trap. Reclaim the partial cache before even writing train.pid: it may
# itself be why the disk is full. Another install may still be training in the same state folder.
for partial in "$STATE"/app.aot.new.*; do
  owner="${partial#"$STATE"/app.aot.new.}"
  if [[ "$owner" =~ ^[1-9][0-9]{0,6}$ && -f "$partial" && -O "$partial" && ! -L "$partial" ]] &&
      ! kill -0 "$owner" 2>/dev/null; then
    rm -f "$partial" || true
  fi
done
# One training at a time per state folder: the launcher reads train.pid before starting one.
if ! (set -C; echo $$ > "$STATE/train.pid") 2>/dev/null; then
  if training; then echo "train.sh: already training (pid $(cat "$STATE/train.pid" 2>/dev/null || true))" >&2; exit 1; fi
  { echo $$ > "$STATE/train.pid"; } 2>/dev/null || unwritable
fi
# This trainer's own files, so that two trainers (a stale train.pid taken over by two launches at once) cannot
# clobber or delete each other's output: each builds a whole cache and renames it into place. The pid file is
# removed only by its owner.
CONF="$STATE/app.aotconf.$$"
NEW="$STATE/app.aot.new.$$"
REL="$STATE/app.aot.release.$$"
DL="$STATE/testapp.download.$$"
trap 'rm -f "$CONF" "$NEW" "$REL" "$DL" "$STATE"/{app.aot.root,train.failed}.$$; [[ "$(cat "$STATE/train.pid" 2>/dev/null)" == "$$" ]] && rm -f "$STATE/train.pid"; true' EXIT
# From here until the cache is in place this is the reason, whatever ends the training on the way (killed, a full disk,
# the Mac going down); one that knows better replaces it. After train.pid, which says that the training is still running.
# Where not even this can be written, a cache cannot be either.
failed "the last training did not finish" || unwritable
[[ -z "$INSTALLED" || -n "$GIVEN" || -n "$WANT" ]] || die "this install does not say which test app it trains on: $ROOT/work/testapp.sha256 is missing or empty"
# A published release does not ship the test app (22 MB of its download): the first training fetches it from the
# release, checked against the hash the release carries (work/testapp.sha256), and keeps it in STATE. A package folder
# made to go into another app has it (package-release.sh), because nothing is published for that build to fetch.
# APKSIM_DOWNLOAD_URL points at a mirror or a local folder (file://), as for install.sh.
# A kept one is checked too, each time: training runs it outside the sandbox, so one an app replaced is fetched again.
# FILE.installs, beside a downloaded one, has its hash and the folders of the installs that train on it: what is not
# recorded there (a file of the user's, one an older apksim fetched) is never removed, here or at the end.
downloaded() { local sum=""; { read -r sum < "$1.installs"; } 2>/dev/null || true; [[ -n "$sum" && "$(sha256 "$1")" == "$sum" ]]; }
if [[ -n "$RELEASE_APK" && "$(sha256 "$RELEASE_APK")" == "$WANT" ]]; then
  if downloaded "$RELEASE_APK" && ! grep -qxF -- "$ROOT" "$RELEASE_APK.installs"; then
    put "$RELEASE_APK.installs" "$(cat "$RELEASE_APK.installs")" "$ROOT" || true
  fi
elif [[ -n "$RELEASE_APK" ]]; then
  [[ ! -e "$RELEASE_APK" ]] || echo "train.sh: $RELEASE_APK does not match the release's test app; fetching it again" >&2
  URL="${APKSIM_DOWNLOAD_URL:-https://github.com/aglose/apksim/releases/download/v$RELEASE}/apksim-testapp-$RELEASE.apk"
  echo "train.sh: downloading the test app the startup cache is trained on (once): $URL" >&2
  if ! curl -fsSL --connect-timeout 10 --max-time 600 -o "$DL" "$URL"; then
    echo "train.sh: could not download the test app; the startup cache is not built. apksim works without it." >&2
    echo "train.sh: a launch tries again in an hour, or run apksim --train (apksim --train APP.apk trains offline on any APK)" >&2
    failed "could not download $URL" || true; exit 1
  fi
  GOT="$(sha256 "$DL")"
  if [[ "$GOT" != "$WANT" ]]; then
    echo "train.sh: checksum mismatch for the downloaded test app (got $GOT, expected $WANT); not used" >&2
    failed "checksum mismatch for $URL" || true; exit 1
  fi
  if [[ -e "$RELEASE_APK" ]] && ! downloaded "$RELEASE_APK"; then
    ASIDE="$RELEASE_APK.$(date +%Y%m%d%H%M%S).$$"
    mv "$RELEASE_APK" "$ASIDE" || die "could not move $RELEASE_APK, which is not the release's test app"
    echo "train.sh: what was in its place is now $ASIDE" >&2
  fi
  mv -f "$DL" "$RELEASE_APK" || die "could not put the test app in $STATE"
  put "$RELEASE_APK.installs" "$WANT" "$ROOT" || true
fi
if [[ ! -f "$APK" ]]; then echo "train.sh: $HOW" >&2; die "no APK to train on: $APK does not exist"; fi
# On macOS the stages run in a folder of their own in the home folder, which apps' sandboxes may not write (they may
# write STATE): its own copy of the APK (checked again, for a release), and a class cache, extracted libraries and
# resource table made fresh, not ones an app could have planted in STATE/cache. Its class cache and resource table go
# to STATE after, as before. Elsewhere (Linux: no sandbox) the stages use STATE as they always did.
ORIG_APK="$APK"
TS="$STATE"
if [[ "$(uname -s)" == Darwin ]]; then
  # A training killed outright (SIGKILL, power loss) leaves its folder: those over a day old go.
  find "$HOME" -maxdepth 1 -type d -name '.apksim-train.??????' -mmin +1440 -exec rm -rf {} + 2>/dev/null || true
  TS="$(mktemp -d "$HOME/.apksim-train.XXXXXX")" || die "could not make a folder to train in, in $HOME"
  trap 'rm -f "$CONF" "$NEW" "$REL" "$DL" "$STATE"/{app.aot.new,app.aot.root,train.failed}.$$; rm -rf "$TS"; [[ "$(cat "$STATE/train.pid" 2>/dev/null)" == "$$" ]] && rm -f "$STATE/train.pid"; true' EXIT
  cp "$APK" "$TS/train.apk" || die "could not copy $APK into $HOME"
  APK="$TS/train.apk"
  [[ -z "$WANT" || "$(sha256 "$APK")" == "$WANT" ]] || die "the test app changed while training started; not used"
  CONF="$TS/app.aotconf"; NEW="$TS/app.aot.new"
fi
# Each stage keeps its output, and a failure says which stage and where to look, rather than ending silently. That
# output goes to a name of its own: the next training starts the stages' logs over, right after a launch named one.
stage() {
  local name="$1" log="$STATE/train-$1.log" kept="$STATE/train-failed.log"; shift
  if ! APKSIM_NOCACHE=1 APKSIM_HOME="$TS" "$ROOT/apksim" "$@" > "$log" 2>&1 || [[ "$name" == create && ! -s "$NEW" ]]; then
    if mv -f "$log" "$kept" 2>/dev/null; then log="$kept"; fi
    tail -5 "$log" >&2 || true
    die "the $name stage failed, see $log"
  fi
}
# Where launches map the cache (the launcher's -XX:ArchiveRelocationMode=0: mapped there, its pages need no rewriting
# and stay shared file pages; anywhere else costs each process ~45 MB). The JDK's default, 32 GB, is inside the range
# macOS spreads malloc's regions and the Java heap over, and was taken in most launches; nothing is placed near 16 TB
# (64 of 64 launches mapped there, macOS 26.1). On Linux the default stands: the JVM puts the heap below it and the
# kernel everything else near the top of the address space (60 of 60 launches in the two images). APKSIM_AOT_BASE overrides.
AOT_BASE="${APKSIM_AOT_BASE:-}"
[[ -z "$AOT_BASE" && "$(uname -s)" == Darwin ]] && AOT_BASE=0x100000000000
# Seed the temp cache's translated class packs and fontmap from STATE when present, then run a pre-warm pass so
# `stage record` hits 100% cached classes and fontmap without archiving ASM/ClassTranslator/MethodTranslator/DexFile
# or fonts.xml XML/SharedMemory classes into every process's RW.
if [[ "$TS" != "$STATE" ]]; then
  mkdir -p "$TS/cache"
  for sub in classes framework; do
    if [[ -d "$STATE/cache/$sub" && ! -L "$STATE/cache/$sub" ]]; then
      /bin/cp -Rc "$STATE/cache/$sub" "$TS/cache/$sub" 2>/dev/null || cp -R "$STATE/cache/$sub" "$TS/cache/$sub" 2>/dev/null || true
    fi
  done
fi
stage prewarm --jvm -XX:TieredStopAtLevel=1 --jvm -Dapksim.mappedClassPath=false --jvm -Dapksim.exitAfterSettleMs=700 "${HEADLESS[@]+"${HEADLESS[@]}"}" "$APK"
stage record --jvm -XX:AOTMode=record --jvm "-XX:AOTConfiguration=$CONF" --jvm -XX:TieredStopAtLevel=1 --jvm -Dapksim.mappedClassPath=false "${HEADLESS[@]+"${HEADLESS[@]}"}" --exit-after-first-frame "$APK"
stage create --jvm -XX:AOTMode=create --jvm "-XX:AOTConfiguration=$CONF" --jvm "-XX:AOTCache=$NEW" --jvm -Dapksim.mappedClassPath=false ${AOT_BASE:+--jvm "-XX:SharedBaseAddress=$AOT_BASE"} "${HEADLESS[@]+"${HEADLESS[@]}"}" --exit-after-first-frame "$APK"
# Into place by rename, so running instances keep the cache they mapped; the root last, as launches check it. From the
# private folder, a copy beside it first (another volume than the home folder is possible with APKSIM_HOME).
if [[ "$TS" != "$STATE" ]]; then
  # (A partial copy goes first: on a full disk it is what leaves no room for the reason.)
  cp "$NEW" "$STATE/app.aot.new.$$" || { rm -f "$STATE/app.aot.new.$$"; die "could not copy the startup cache into $STATE"; }
  NEW="$STATE/app.aot.new.$$"
  # The test app's translated classes and the framework's resource table, so its next launch is warm, as before. Only
  # files STATE lacks (both are named by what they hold), each by rename: a running instance maps the table, and a
  # file copied over in place is truncated under it. Not through a link an app put in place of a folder.
  if [[ ! -L "$STATE/cache" ]]; then
    # (Either folder may be missing: a launch that translated nothing has no classes/. Not an error under pipefail.)
    { (cd "$TS/cache" 2>/dev/null && find classes framework -type f 2>/dev/null) || true; } | while IFS= read -r f; do
      d="$STATE/cache/$f"
      [[ -e "$d" || -L "$d" || -L "$(dirname "$d")" ]] && continue
      mkdir -p "$(dirname "$d")" && cp "$TS/cache/$f" "$d.train.$$" && mv -f "$d.train.$$" "$d" || rm -f "$d.train.$$"
    done || true
  fi
fi
PLACE="could not put the startup cache in $STATE"
mv -f "$NEW" "$STATE/app.aot" || die "$PLACE"
# An installed release's cache is for that release too (the launcher compares app.aot.release with work/release).
# Written through a temp file rather than `cp`: work/release in a read-only install (Homebrew) is 0444, so a copied
# stamp would be read-only and the next training would fail to overwrite it.
if [[ -n "$INSTALLED" ]]; then cat "$ROOT/work/release" > "$REL" || die "$PLACE"; else : > "$REL" || die "$PLACE"; fi
mv -f "$REL" "$STATE/app.aot.release" || die "$PLACE"
{ printf '%s' "$ROOT" > "$STATE/app.aot.root.$$" && mv -f "$STATE/app.aot.root.$$" "$STATE/app.aot.root"; } || die "$PLACE"
rm -f "$STATE/train.failed"
ls -la "$STATE/app.aot"
# The test apps older releases downloaded are of no more use (22 MB each, one left by each upgrade): one goes when it is
# still the file that was downloaded and none of its installs is there at that version. An install on a disk that is not
# connected may still be.
in_use() {  # FILE
  local version="${1##*/testapp-}" root="" sum="" now="" disk=""
  version="${version%.apk}"
  while IFS= read -r root; do
    if [[ -z "$sum" ]]; then sum="$root"; continue; fi
    disk="${root#/Volumes/}"
    [[ "$root" != /Volumes/* || -d "/Volumes/${disk%%/*}" ]] || return 0
    now=""; { read -r now < "$root/work/release"; } 2>/dev/null || true
    [[ "$now" != "$version" ]] || return 0
  done < "$1.installs"
  return 1
}
if [[ -n "$INSTALLED" ]]; then
  for f in "$STATE"/testapp-*.apk.installs; do
    old="${f%.installs}"
    if [[ -f "$f" && ! "$old" -ef "$ORIG_APK" ]] && ! in_use "$old" && { [[ ! -e "$old" ]] || downloaded "$old"; }; then rm -f "$old" "$f"; fi
  done
fi
# Build the per-APK Leyden AOT cache for the trained APK so its cold launches immediately map startup APK classes
# from clean shared file pages (dev.apksim.ApkAot); other APKs build theirs in the background after their first launch.
# Without it training ends with 3 (1: nothing was built). Not asked for by launches that use no such cache.
if [[ -z "$BACKGROUND" && "${APKSIM_APK_AOT:-1}" != 0 && "${APKSIM_FLAT_FRAMEWORK:-1}" != 0 && "$ORIG_APK" == *.apk ]]; then
  APKSIM_HOME="$STATE" "$ROOT/apksim" --build-apk-aot "$ORIG_APK" || {
    echo "train.sh: the startup cache is built, but not the one for $ORIG_APK (above); launches work without that one" >&2
    exit 3
  }
fi
