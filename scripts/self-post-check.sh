#!/bin/bash
# A task that posts itself again with no delay until some time has passed ends, and taps and frames get their turn
# meanwhile, in the running instance of the test app at PORT (apksim://self-post). Before, one turn of the main loop ran
# the queue until nothing was due with the clock standing still, so the first such task hung the app (exit 11).
# With work in each run, a turn whose time is up does not leave the frame's doFrame behind and draw without it.
#   scripts/self-post-check.sh PORT
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)" PORT="$1"
drive() { python3 "$ROOT/scripts/drive.py" "$PORT" "$@"; }
status=0
# want WHAT LABEL COMMAND...: after the commands the label reads LABEL.
want() {
  local what="$1" label="$2" got
  shift 2
  got="$(drive "$@" nodes | tail -1 | grep -oE 'self-post: [a-z0-9 ,-]*[a-z0-9]')"
  echo "Self-post ($what): $got"
  [[ "$got" == "self-post: $label" ]] || { echo "self-post-check: $what: want \"self-post: $label\"" >&2; status=1; }
}
want 'from a tap' 'ended on time, frames, taps 2' 'open apksim://self-post' 'wait 1500' 'tap-text Start' 'wait 400' \
  'tap-text Count' 'wait 400' 'tap-text Count' 'wait 2000'
(( status )) || want 'from onCreate' 'ended on time, frames, taps 0' back 'wait 500' 'open apksim://self-post?at=create' 'wait 3500'
(( status )) || want 'with work' 'ended on time, frames, taps 0, stray draws 0' back 'wait 500' 'open apksim://self-post?work=6' \
  'wait 1500' 'tap-text Start' 'wait 3500'
(( status )) || drive back 'wait 500' >/dev/null
exit "$status"
