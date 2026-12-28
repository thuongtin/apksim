#!/usr/bin/env python3
"""What the runtime does when apksim-open (native/open.m) is slow or refuses (macOS only; needs a built checkout).

  scripts/check-mac-handoff.py [APK]    # APK: the test app unless given

The helper is a stand-in script in a copy of the install, so nothing is opened on the Mac:
- `reveal` waits for the helper off the main thread: the app answers meanwhile and is not taken for hung.
- `reveal` and a Google sign-in's link to the Mac's browser say how the helper ended, and why.
"""
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FAILS = []


def check(what, ok, got):
    print(f"ok   {what}" if ok else f"FAIL {what}: {got!r}", flush=True)
    if not ok:
        FAILS.append(what)


def install(to):
    """A copy of what a launch needs (clones: they take no space), with a helper that does what `mode` says."""
    (to / "work").mkdir(parents=True)
    shutil.copy2(ROOT / "apksim", to / "apksim")
    shutil.copytree(ROOT / "scripts", to / "scripts", symlinks=True)
    for name in ("apksim.jar", "lib", "runtime", "media", "experimental", "jdk-24", "jdk.path"):
        if (ROOT / "work" / name).exists():
            subprocess.run(["/bin/cp", "-Rc", str(ROOT / "work" / name), str(to / "work" / name)], check=True)
    helper = to / "work/runtime/apksim-open"
    helper.write_text("""#!/bin/sh
case "$(/bin/cat "$(/usr/bin/dirname "$0")/mode")" in
  slow) exec /bin/sleep 25 ;;
  refuse) echo "apksim-open: refused: a made-up reason" >&2; exit 1 ;;
esac
""")
    helper.chmod(0o755)
    return to / "work/runtime/mode"


class Client:
    def __init__(self, port):
        self.socket = socket.create_connection(("127.0.0.1", port), timeout=10)
        self.file = self.socket.makefile("rw")

    def send(self, line):
        self.file.write(line + "\n")
        self.file.flush()

    def answer(self, seconds=10):
        self.socket.settimeout(seconds)
        try:
            return self.file.readline().rstrip("\n")
        except OSError as e:
            return f"no answer within {seconds} s ({e})"


def reveal(tmp, inst, mode, apk):
    log = tmp / "app.log"
    env = {**os.environ, "HOME": str(tmp / "home"), "APKSIM_HOME": str(tmp / "state"),
           "APKSIM_CONFIG_DIR": str(tmp / "config"), "APKSIM_STANDBY": "0"}
    (tmp / "home").mkdir()
    mode.write_text("ok")
    app = subprocess.Popen([str(inst / "apksim"), "--headless", "--control", "auto", "--timeout", "150", str(apk)],
                           stdout=log.open("w"), stderr=subprocess.STDOUT, env=env)
    try:
        def logged(pattern):
            end = time.monotonic() + 120
            while time.monotonic() < end and app.poll() is None:
                found = re.search(pattern, log.read_text(errors="replace"))
                if found:
                    return found
                time.sleep(0.1)
            sys.exit(f"the app did not get to '{pattern}':\n{log.read_text(errors='replace')[-3000:]}")

        port = int(logged(r"control port (\d+)")[1])
        logged(r"first-frame")
        one, other = Client(port), Client(port)
        one.send("checked reveal")
        got = one.answer()
        check("reveal answers ok once the helper is done", got == "ok ok", got)
        mode.write_text("refuse")
        one.send("checked reveal")
        got = one.answer()
        check("reveal answers the helper's own reason", got.startswith("failed ") and "a made-up reason" in got
              and "--no-network" not in got, got)
        mode.write_text("slow")
        start = time.monotonic()
        one.send("checked reveal")
        logged(r"(?s)(control [^\n]* reveal.*){3}")  # the loop has taken it
        other.send("checked activity")
        got = other.answer(2)
        check("the app answers while the helper is slow", got.startswith("ok "), got)
        got = one.answer(10)
        check("a slow helper is given up on well before an ANR's 5 s",
              got.startswith("failed ") and "did not finish" in got and time.monotonic() - start < 4.5, got)
        time.sleep(max(0, start + 7 - time.monotonic()))  # past the 5 s after which a blocked main thread ends the app
        check("and the app is still there", app.poll() is None, f"exit {app.poll()}")
    finally:
        if app.poll() is None:
            try:
                Client(port).send("quit")
                app.wait(20)
            except (OSError, NameError, subprocess.TimeoutExpired):
                app.kill()  # our own child
                app.wait()


SIGN_IN = """
import java.lang.reflect.Method;
public class Check {
  public static void main(String[] args) throws Exception {
    // As in an instance with a window, without opening one.
    java.lang.reflect.Field headless = Class.forName("dev.apksim.SimWindow").getDeclaredField("headless");
    headless.setAccessible(true);
    headless.setBoolean(null, false);
    Method open = Class.forName("dev.apksim.SignInFlow").getDeclaredMethod("openOnMac", String.class);
    open.setAccessible(true);
    Object said = open.invoke(null, args[0]);
    if (said instanceof java.util.concurrent.Future<?> later) later.get();
  }
}
"""


def sign_in(tmp, inst, mode):
    work = inst / "work"
    jdk = work / "jdk-24/Contents/Home/bin/java"
    java = str(jdk) if jdk.exists() else "java"
    cp = os.pathsep.join([str(work / "experimental/google-sign-in.jar"), str(work / "apksim.jar"),
                          str(work / "runtime/lib") + "/*"])
    (tmp / "Check.java").write_text(SIGN_IN)
    address = "apksimcheck-nobody://sign-in?secret=1"  # no app claims it, and the sandbox below opens nothing anyway
    for what, how, wanted in [("opened", "ok", "continues in the Mac's browser"), ("refused", "refuse", "a made-up reason")]:
        mode.write_text(how)
        run = subprocess.run(["sandbox-exec", "-p", "(version 1)(allow default)(deny lsopen)", java,
                              f"-Dapksim.runtime={work / 'runtime'}", "-cp", cp, str(tmp / "Check.java"), address],
                             capture_output=True, text=True, timeout=60)
        said = (run.stdout + run.stderr).strip()
        check(f"sign-in: a link {what} by the helper is reported so", run.returncode == 0 and wanted in said, said)
        if how == "refuse":
            check("sign-in: a refusal says how to get the address", "google-account url" in said
                  and "continues in" not in said, said)
        check("sign-in: the address is not logged", "secret=1" not in said, said)


def main():
    if sys.platform != "darwin":
        print("check-mac-handoff: macOS only, skipped")
        return
    apk = Path(sys.argv[1] if len(sys.argv) > 1 else ROOT / "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk").resolve()
    if not apk.is_file():
        sys.exit(f"check-mac-handoff: no APK at {apk}")
    with tempfile.TemporaryDirectory(dir=ROOT / "work", prefix="check-mac-handoff.") as made:
        tmp = Path(made).resolve()
        mode = install(tmp / "inst")
        sign_in(tmp, tmp / "inst", mode)
        reveal(tmp, tmp / "inst", mode, apk)
    sys.exit(1 if FAILS else 0)


if __name__ == "__main__":
    main()
