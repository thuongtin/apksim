#!/bin/bash
# Native code that ends its process (exit, err, errx, verr, verrx) on a thread apksim attached for an NDK call: the
# process ends with the status it gave, and no destructor of the library's pthread keys runs (NdkThreadsTest, whose
# destructor needs a lock the leaving thread holds, so running it hangs the process). A run for each call, which also
# reads what err and its kin wrote: bionic's words for errno, not the Mac's.
#   scripts/native-exit-check.sh APP.apk TEST.apk
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
[[ $# -eq 2 ]] || { echo "usage: native-exit-check.sh APP.apk TEST.apk" >&2; exit 2; }
export APKSIM_STANDBY=0
python3 - "$ROOT/apksim" "$1" "$2" <<'PY'
import os, signal, subprocess, sys

apksim, app, test = sys.argv[1:]
# What each call writes to stderr, a whole line: exit writes nothing.
wrote = {"err": "leaving by err: Success", "errx": "leaving by errx",
         "verr": "leaving by verr: Try again", "verrx": "leaving by verrx"}
failed = 0
for how in ("exit", "err", "errx", "verr", "verrx"):
  command = [apksim, "--instrument", test, "-e", "class",
             "dev.apksim.composeapp.NdkThreadsTest#theProcessEndsFromAThreadTheNdkCallAttached",
             "-e", "ndkLeave", how, "--audio", "mute", app]
  # A group of its own: on a hang, everything this run started is ended, and nothing else.
  run = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True)
  try:
    output = run.communicate(timeout=90)[0].decode(errors="replace")
    result = "status %d" % run.returncode
  except subprocess.TimeoutExpired:
    os.killpg(run.pid, signal.SIGKILL)
    output = run.communicate()[0].decode(errors="replace")
    result = "still running after 90 s"
  line = "app_process64: " + wrote[how] if how in wrote else None
  if result != "status 7":
    failed = 1
    print("FAIL %s: %s, wanted status 7\n%s" % (how, result, output[-3000:]))
  elif line and line not in output.splitlines():
    failed = 1
    print("FAIL %s: no line %r\n%s" % (how, line, output[-3000:]))
  else:
    print("ok   %s ends the process" % how + (" and writes %r" % line if line else ""))
sys.exit(failed)
PY
