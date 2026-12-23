#!/bin/bash
# Checks that an app's data goes whole although the app made folders in it read-only (Facebook Lite does): --fresh, the
# scratch folder and a served session's slot (dev.apksim.ClearDataCheck, on a plain JVM), and `ctl.py erase`, whose
# function `apksim instance delete` and `apksim maestro` use too. Needs work/apksim.jar. Exits 1 on any failure.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/scripts/jdk.sh"
T="$(mktemp -d)"; trap 'chmod -R u+rwx "$T" 2>/dev/null; rm -rf "$T"' EXIT
[[ "$(id -u)" != 0 ]] || { echo "ok   nothing to check: root may write everywhere"; exit 0; }
fails=0
"$JDK/bin/java" -cp "$ROOT/work/apksim.jar" dev.apksim.ClearDataCheck "$T" || fails=1
check() { if eval "$2"; then echo "ok   $1"; else echo "FAIL $1"; fails=1; fi; }
D="$T/state/cache/data/com.example/default"
mkdir -p "$D/libs/arm64" "$D/closed" "$T/kept"
touch "$D/libs/arm64/a.so" "$D/closed/b" "$T/kept/keep"
ln -s "$T/kept" "$D/libs/arm64/out"
chmod 500 "$T/kept" "$D/libs/arm64" "$D/libs"; chmod 000 "$D/closed"
APKSIM_HOME="$T/state" python3 "$ROOT/scripts/ctl.py" erase com.example >"$T/erase.log" 2>&1 || tail -1 "$T/erase.log"
check "ctl.py erase" '[[ ! -e "$T/state/cache/data/com.example" ]]'
check "what a link names stays" '[[ -e "$T/kept/keep" && ! -w "$T/kept" ]]'

# A process the app left may put a link in the middle of a path while the folders get their rights back: here in the
# place of "a", just before its folder "b" does. "b" of what the link names is not to get them.
mkdir -p "$T/slot/a/b" "$T/elsewhere/b"
chmod 500 "$T/slot/a/b" "$T/elsewhere/b"
python3 - "$ROOT/scripts" "$T" <<'PY' || fails=1
import os, shutil, sys
sys.path.insert(0, sys.argv[1])
import ctl
tmp, swapped, real = sys.argv[2], [], shutil.rmtree

def denied(path):
    shutil.rmtree = real
    for name in ("chmod", "open"):
        setattr(os, name, swapping(getattr(os, name)))
    raise PermissionError

def swapping(call):
    def f(path, *a, **k):
        if not swapped and os.path.basename(path) == "b":
            swapped.append(path)
            os.rename(f"{tmp}/slot/a", f"{tmp}/moved")
            os.symlink(f"{tmp}/elsewhere", f"{tmp}/slot/a")
        return call(path, *a, **k)
    return f

shutil.rmtree = denied
ctl.remove_tree(f"{tmp}/slot")
if not swapped:
    sys.exit("FAIL the link was never put there")
PY
check "nor does a link put there meanwhile change what it names" '[[ ! -e "$T/slot" && -d "$T/elsewhere/b" && ! -w "$T/elsewhere/b" ]]'
exit $fails
