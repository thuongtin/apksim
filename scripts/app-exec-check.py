#!/usr/bin/env python3
"""The programs an app runs are answered by the simulated shell, not started on the host (dev.apksim.AppExec).

    scripts/app-exec-check.py STATE_DIR [APKSIM]

testapks/shell-fixture runs programs the ways an app can and prints what each said; this launches it headless with
STATE_DIR as APKSIM_HOME and checks every line, then once more with --build TYPE=userdebug for Build's flags.
APP_EXEC_PORT moves the control port (default 7460).
"""
import os
import re
import socket
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APK = ROOT / "testapks/shell-fixture/shell-fixture.apk"
PACKAGE = "dev.apksim.shellfixture"


def launch(apksim, port, state, log, last, *options):
    """What the fixture said, by name, waiting until it has said [last]."""
    env = dict(os.environ, APKSIM_HOME=str(state), APKSIM_STANDBY="0")
    with log.open("w") as out:
        run = subprocess.Popen([apksim, "--headless", "--control", str(port), *options, str(APK)], env=env, stdout=out,
                               stderr=subprocess.STDOUT)
    try:
        end = time.time() + 90
        while time.time() < end and f"SHELL {last}|" not in log.read_text(errors="replace") and run.poll() is None:
            time.sleep(0.3)
    finally:
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=10) as control:
                control.sendall(b"quit\n")
                control.recv(100)
        except OSError:
            run.terminate()
        run.wait(timeout=30)

    said = {}
    for line in log.read_text(errors="replace").splitlines():
        if line.startswith("SHELL "):
            name, status, stdout, stderr = line[6:].split("|", 3)
            said[name] = (status, stdout.replace("\\n", "\n"), stderr.replace("\\n", "\n"))
    return said


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    state = Path(sys.argv[1]).resolve()
    state.mkdir(parents=True, exist_ok=True)
    apksim = sys.argv[2] if len(sys.argv) > 2 else str(ROOT / "apksim")
    port = int(os.environ.get("APP_EXEC_PORT", "7460"))
    log = state / "app-exec.log"
    said = launch(apksim, port, state, log, "done")
    built = launch(apksim, port, state, state / "app-exec-build.log", "flags", "--build", "TYPE=userdebug")

    failures = []

    def check(name, status, out=None, err=None):
        got = said.get(name)
        ok = got is not None and got[0] == status and all(
            want is None or re.fullmatch(want, text, re.S) for want, text in ((out, got[1]), (err, got[2])))
        print("ok  " if ok else "FAIL", name)
        if not ok:
            failures.append(name)

    uid = r"uid=1\d{4}\(u0_a\d+\) gid=1\d{4}\(u0_a\d+\) groups=.*context=u:r:untrusted_app:s0\n"
    check("flags", "0", "user true false false\n", "")
    flags = built.get("flags", ("", ""))[:2]
    print("ok  " if flags == ("0", "userdebug false true false\n") else "FAIL", "flags of --build TYPE")
    if flags != ("0", "userdebug false true false\n"):
        failures.append("flags of --build TYPE")
    check("id", "0", uid, "")
    check("whoami", "0", r"u0_a\d+\n", "")
    check("uname", "0", r"Linux localhost .* Toybox\n", "")
    check("hostname", "0", "localhost\n", "")
    check("users", "1", "", "ls: /Users: No such file or directory\n")
    check("root", "1", "", "ls: /: Permission denied\n")
    check("passwd", "1", "", "cat: /etc/passwd: No such file or directory\n")
    check("escape", "1", "", ".*(No such file or directory|Permission denied)\n")
    check("otherData", "1", "", "ls: /data/data/com.android.settings: Permission denied\n")
    check("build", "0", "\n", "")
    check("retail", "0", "0\n1\n1\nuser\nrelease-keys\n", "")
    check("systemProperties", "0", "user release-keys\n", "")
    check("logcat -dv time", "0", r"(.*\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} .*)?", "")
    check("logcat -S", "1", "logcat: -S is not supported here\n", "")
    check("logcat --help", "0", "Usage: logcat .*", "")
    check("logcat -d -f out.log", "1", "logcat: -f is not supported here; redirect the output instead\n", "")
    check("logcat -G1M", "0", "", "")
    check("logcat -dz", "1", "logcat: Unknown option '-z'\n", "")
    for name, what in (("variables", "variables"), ("substitution", "command substitution"),
                       ("backticks", "command substitution"), ("commentThenVariable", "variables")):
        check(name, "2", "", f"/system/bin/sh: {what} not supported here\n")
    check("comment", "0", "hi\n", "")
    check("scriptComments", "0", "hi\n", "")
    check("logcat --buffer-size", "0", r"main: ring buffer is .*\n", "")
    check("literals", "0", re.escape("a $b `c` #d e#f g$\n"), "")
    check("devNull", "0", "", "")
    check("bigFile", "0", "true true true\n", "")
    check("unreadable", "1", "", "ls: unreadable: Permission denied\n")
    check("reflectedExec", "0", uid, "")
    check("reflectedStart", "0", r"u0_a\d+\n", "")
    check("reflectedPipeline", "0", "localhost\n", "")
    check("reflectedInvoke", "0", r"u0_a\d+\n", "")
    check("serial", "0", "\n", "")
    check("sdk", "0", r"\d\d\n", "")
    check("sh", "0", uid + "Linux\n", "")
    check("shPath", "3", "ok\n", "")
    check("own", "0", "own file\n", "")
    check("cwd", "0", "own file\n", "")
    check("su", "IOException", r'Cannot run program "su": error=2, No such file or directory')
    check("whichSu", "1", "", "")
    check("grant", "255", "", r"java.lang.SecurityException: Permission Denial: .*\n")
    check("control", "IOException", r'Cannot run program "apksim": error=2, No such file or directory')
    check("merged", "1", "ls: /nope: No such file or directory\n", "")
    check("lambda", "0", "localhost\n", "")
    check("stdin", "0", r"first\nu0_a\d+\n", "")
    check("redirect", "0", r"\d\d\n", "")
    check("shSystem", "0", "Linux\nhi\n", "")
    check("stdinStatus", "1", "", "")
    check("exitLast", "1", "", "")
    check("idNames", "0", r"u0_a\d+\n", "")
    check("catDash", "0", "own file\ntyped\n", "")
    check("errMergedState", "0", "-1 true", "")
    check("mainThread", "0", r"(feature:\S+\n)+", "")
    check("mainThreadTime", "0", "true", "")
    check("errorsToOutput", "1", "ls: /nope: No such file or directory\n", "")
    check("errorsDropped", "1", "", "")
    check("errorsToFile", "0", "ls: /nope: No such file or directory\n", "to\n")
    check("errorsOrder", "0", "", "moved\n")
    check("noRedirect", "0", "recovered\n", "/system/bin/sh: missing/errors: No such file or directory\n")
    check("rmFails", "1", "", "rm: locked/kept: Permission denied\n")
    check("inputFile", "0", "from a file\nrecovered\n", "/system/bin/sh: .: Is a directory\n")
    check("startFails", "0", "true\n", "")
    check("logcatPattern", "0", r"(?s).*for the -c pattern\n.*", "")
    check("brokenPipe", "141", "", "")
    for name in ("logcat", "shLogcat"):
        check(name, "143", "read=true alive=true early=false ended=true after=false", "")
    check("pipeline", "IOException", r'Cannot run program "su": error=2, No such file or directory')
    check("threads", "0", "0", "")
    check("done", "0")
    if failures:
        print(f"{len(failures)} failed; the app's output is in {log}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
