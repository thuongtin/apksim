#!/usr/bin/env python3
"""Checks that the app, the renderer and the Mac window agree on the display's size in pixels.

A device's size is given in pixels or in whole dp, and dp times the density is often not whole (1080x2340 px at
420 dpi is 411x891 dp; 411 x 2.625 = 1078.9). The app's display was cut to 1078x2338 while the window was
1080x2340, and showing a frame read past its end: a SIGSEGV in nativePresent. For each device below, launched or
switched to while the app runs, and after a rotation, a theme change and a `size`:
  - `device` says the pixels expected of it;
  - `shot` (the renderer's frame) has exactly those;
  - the app is told them: apksim://display shows its DisplayMetrics, Display.getRealSize and WindowMetrics.
With --window (Mac only) the app runs in a window behind the others, which presents every frame: the process must live.

Usage: scripts/display-size-check.py APK [--window] [--port 7464]
       scripts/display-size-check.py APK --docker IMAGE --out DIR   (headless, in the Linux image; DIR is mounted at /work)
"""
import argparse
import atexit
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# Name or WxH[@density], and its size in pixels: given ones, whole ones, and dp sizes that do not come out whole.
DEVICES = [
    ("1080x2340px@420dpi", 1080, 2340),
    ("galaxy-a56", 1080, 2340),
    ("galaxy-s25", 1080, 2340),
    ("phone", 822, 1782),
    ("411x891@2.625", 1079, 2339),
    ("360x801@2.55", 918, 2043),
    ("1280x800@1.33", 1704, 1065),  # 212.8 dpi: Android has whole ones, 213
    ("1280x800@1.34", 1712, 1070),
    ("1081x2341px@420dpi", 1081, 2341),
    ("tablet", 2560, 1600),
]
failures = []


def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    if not ok:
        failures.append(what)


def png_size(path):
    d = Path(path).read_bytes()[:24]
    return struct.unpack(">II", d[16:24]) if d[:8] == b"\x89PNG\r\n\x1a\n" else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--window", action="store_true", help="Mac: in a window behind the others")
    ap.add_argument("--docker", help="run in this Linux image (headless)")
    ap.add_argument("--out", help="with --docker: a folder for the shots, mounted at /work")
    ap.add_argument("--port", type=int, default=int(os.environ.get("DISPLAYCHECK_PORT", 7464)))
    a = ap.parse_args()
    if a.docker and not a.out:
        sys.exit("--docker needs --out DIR")
    if a.docker and a.window:
        sys.exit("--window is the Mac window: not with --docker")
    work = Path(a.out).resolve() if a.out else Path(tempfile.mkdtemp(prefix="display-size-"))
    work.mkdir(parents=True, exist_ok=True)
    if not a.out:
        atexit.register(shutil.rmtree, work, ignore_errors=True)
    shutil.copy(a.apk, work / "app.apk")
    inside = Path("/work") if a.docker else work
    name = f"apksim-display-check-{os.getpid()}"
    log = work / "run.log"

    def drive(*cmds, tries=None):
        env = dict(os.environ, **({"APKSIM_DRIVE_TRIES": str(tries)} if tries else {}))
        out = subprocess.run(["python3", str(ROOT / "scripts" / "drive.py"), str(a.port), *cmds], capture_output=True,
                             text=True, timeout=120, env=env).stdout
        replies = {}
        for c in cmds:
            m = re.search("^" + re.escape(c) + r" -> (.*)$", out, re.M)
            replies[c] = m.group(1) if m else ""
        return replies

    def told():
        """The size the app reads, once its screen shows one: every place it reads it from must say the same."""
        end = time.time() + 15
        while time.time() < end:
            m = re.search(r'text="display now: ([^"]*)"', drive("nodes")["nodes"])
            if m:
                return m.group(1)
            time.sleep(0.2)
        return None

    def expect(what, w, h):
        shot = f"shot {inside}/shot.png"
        (work / "shot.png").unlink(missing_ok=True)
        want = f"metrics={w}x{h} real={w}x{h} window={w}x{h}"
        end = time.time() + 10
        while (seen := told()) != want and time.time() < end:  # a recreated activity draws the new one a frame later
            time.sleep(0.2)
        check(seen == want, f"{what}: the app is told {seen}, wanted {w}x{h}")
        drive(shot)
        size = png_size(work / "shot.png") if (work / "shot.png").exists() else None
        check(size == (w, h), f"{what}: the frame is {size}, wanted {w}x{h}")

    first = DEVICES[0]
    if "pong" in drive("ping", tries=1)["ping"]:
        sys.exit(f"port {a.port} already has an apksim instance on it: give another --port")
    opts = ["--device", first[0], "--data-slots", "displaycheck", "--fresh", "--control", str(a.port)]
    if a.docker:
        subprocess.run(["docker", "run", "-d", "--name", name, "-v", f"{work}:/work", "-p", f"127.0.0.1:{a.port}:{a.port}",
                        a.docker, *opts, "--control-bind", "0.0.0.0", "app.apk"], check=True, stdout=subprocess.DEVNULL)
        proc = None
    else:
        opts += ["--window", "background"] if a.window else ["--headless"]
        proc = subprocess.Popen([str(ROOT / "apksim"), *opts, str(work / "app.apk")], stdout=open(log, "w"),
                                stderr=subprocess.STDOUT)

    def alive():
        if proc:
            return proc.poll() is None
        return subprocess.run(["docker", "inspect", "-f", "{{.State.Running}}", name], capture_output=True,
                              text=True).stdout.strip() == "true"

    try:
        deadline = time.time() + 120
        while alive() and time.time() < deadline and "pong" not in drive("ping", tries=1)["ping"]:
            time.sleep(0.25)
        if not alive():
            check(False, f"{first[0]} runs")
            return
        drive("wait 1000", "open apksim://uimode")
        if told() is None:  # rather than wait for it at every step
            check(False, "apksim://uimode shows the display's size (an older test app?)")
            return
        expect(first[0] + " at launch", *first[1:])
        drive("rotate right")
        expect(first[0] + " turned", first[2], first[1])
        drive("rotate left", "appearance dark")
        expect(first[0] + " turned back, dark", *first[1:])
        drive("fontscale 1.3")
        expect(first[0] + " with larger text", *first[1:])
        for d, w, h in DEVICES[1:] + DEVICES[:1]:
            said = drive(f"device {d}")[f"device {d}"]
            check(f"{w}x{h} px" in said, f"device {d}: {said}")
            expect(d, w, h)
        drive("size 400x800")
        expect("size 400x800", 1050, 2100)
        check(alive(), "the app still runs")
    finally:
        if alive():
            drive("quit")
        if a.docker:
            log.write_text(subprocess.run(["docker", "logs", name], capture_output=True, text=True).stderr)
            subprocess.run(["docker", "rm", "-f", name], capture_output=True)
        else:
            try:
                status = proc.wait(20)
                check(status == 0, f"it ended with 0 ({status})")
            except subprocess.TimeoutExpired:
                proc.kill()
                check(False, "it ended when told to quit")
        if failures:
            print("\n".join(l for l in log.read_text().splitlines() if not l.endswith((" nodes", " ping")))[-3000:])


# An early return (the app never answered) is a failure already recorded, and must not exit 0.
try:
    main()
finally:
    print("\nFAILED: " + ", ".join(failures) if failures else "\nall passed")
sys.exit(1 if failures else 0)
