#!/bin/bash
# apksim browser [install [window|webview]|status|remove]: the engines of an instance's own browser and of its apps'
# WebViews (docs/internals/browser.md): Google's Chrome for Testing and its headless shell, downloaded from Google when
# asked for. They are not part of apksim and apksim ships none of them. They go to ~/.apksim-browsers, not under apksim's
# state folder: apps' sandboxes may write that, and these run outside them.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# The home folder of the account, as native/browser.m finds it, whatever $HOME says.
DIR="$(eval echo "~$(id -un)")/.apksim-browsers"
PINS="${APKSIM_BROWSER_PINS:-$HERE/browser-engine.tsv}"  # (the check's own, with a file:// address)
fail() { echo "apksim browser: $*" >&2; exit 1; }
[[ "$(uname -sm)" == "Darwin arm64" ]] || fail "an instance's own browser needs an Apple Silicon Mac"
rows() { grep -v '^#' "$PINS"; }

in_use() { pgrep -qf "^$1/" 2>/dev/null; }

case "${1:-status}" in
  install)
    only="${2:-}"
    [[ -z "$only" ]] || rows | cut -f1 | grep -qxF -- "$only" || fail "install window, webview, or both (no name)"
    umask 077
    mkdir -p "$DIR"
    rows | while IFS=$'\t' read -r name version bytes sha url top exe; do
      [[ -z "$only" || "$name" == "$only" ]] || continue
      want="$DIR/$name-$version"
      if [[ -x "$want/$exe" ]]; then echo "$name $version is installed"; continue; fi
      what="Chrome for Testing"; [[ "$name" != webview ]] || what="Chrome's headless shell"
      echo "Downloading $what $version from Google ($((bytes / 1000000)) MB): $url"
      stage="$(mktemp -d "$DIR/.stage.XXXXXX")"
      trap 'rm -rf "$stage"' EXIT
      curl -fL --connect-timeout 30 --speed-limit 1 --speed-time 60 --max-filesize "$((bytes + 1))" -o "$stage/engine.zip" "$url" \
        || fail "the download failed"
      got="$(shasum -a 256 "$stage/engine.zip")"
      [[ "${got%% *}" == "$sha" ]] || fail "what was downloaded is not the pinned file (SHA-256 ${got%% *}, expected $sha): not installed"
      mkdir "$stage/x"
      ditto -x -k "$stage/engine.zip" "$stage/x"
      [[ -x "$stage/x/$top/$exe" ]] || fail "the download has no $exe"
      chmod -R go-w "$stage/x/$top"
      # The name its sandboxed processes start under (native/browser.m): a copy on write, no space.
      [[ "$name" != webview ]] || cp -c "$stage/x/$top/$exe" "$stage/x/$top/kid"
      rm -rf "$want"  # a half of an engine, without its program
      mv "$stage/x/$top" "$want"
      rm -rf "$stage"
      trap - EXIT
      echo "$name $version is installed in $want"
    done
    # Engines of other versions, once no browser runs from them.
    for old in "$DIR"/*-[0-9]*; do
      [[ -d "$old" ]] || continue
      rows | awk -F'\t' '{ print $1 "-" $2 }' | grep -qxF "${old##*/}" && continue
      if in_use "$old"; then echo "kept ${old##*/}: a browser is running from it"; else rm -rf "$old"; echo "removed ${old##*/}"; fi
    done ;;
  status)
    missing=0
    while IFS=$'\t' read -r name version _ _ _ _ exe; do
      if [[ -x "$DIR/$name-$version/$exe" ]]; then echo "$name $version installed in $DIR/$name-$version"
      else echo "$name $version missing: apksim browser install $name"; missing=1; fi
    done < <(rows)
    exit "$missing" ;;
  remove)
    [[ -d "$DIR" ]] || { echo "nothing to remove"; exit 0; }
    in_use "$DIR" && fail "an instance's browser is running: close it first"
    rm -rf "$DIR"
    echo "removed $DIR (each instance's cookies stay with its data slot)" ;;
  *) echo "usage: apksim browser [install [window|webview]|status|remove]" >&2; exit 2 ;;
esac
