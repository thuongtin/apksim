#!/usr/bin/env python3
"""Checks a window that keeps its device's shape (`--lock-display`, what `apksim instance start` opens; Mac only).

The test app runs in a window behind the others, with the display locked. After each of these the display must have the
same pixels as before, all of it must show in the window at one scale, and a click at a point of the picture must reach
the app at the pixel drawn there:
  - a drag of an edge or corner, to smaller and larger and over time, which must also leave the window the display's shape;
  - a window of another shape, as full screen on a wide screen gives (`window WxH fill`): black at the sides, no click there;
  - a rotation, a fold and an unfold, and another device: the window takes the new shape at the size it was dragged to.

Usage: scripts/window-lock-check.py APK [--port 7466]
"""
import argparse
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
failures = []
LIMIT = 25  # of 255: 15 with the bars in place (the title bar's edge), 93 with them laid out for the wrong size


def check(ok, what):
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    if not ok:
        failures.append(what)


def cells(ppm, shape, columns=12, rows=40):
    """The brightness of each cell of the content's top and bottom row, where the bars are, in a picture of the window
    (shape: the content's width over its height). Not the app's part, which a click's ripple changes, nor the window's
    round corners."""
    data = ppm.read_bytes()
    size = re.match(rb"P6\s+(\d+)\s+(\d+)\s+255\s", data)
    w, h = int(size.group(1)), int(size.group(2))
    top = h - round(w / shape)  # the title bar
    out = []
    for r in (0, rows - 1):
        ys = range(top + (h - top) * r // rows, top + (h - top) * (r + 1) // rows)
        for c in range(1 if r else 0, columns - 1 if r else columns):
            x0, x1 = w * c // columns, w * (c + 1) // columns
            out.append(sum(sum(data[size.end() + 3 * (y * w + x0) + 1:size.end() + 3 * (y * w + x1):3]) for y in ys)
                       / len(ys) / (x1 - x0))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--port", type=int, default=int(os.environ.get("LOCKCHECK_PORT", 7466)))
    a = ap.parse_args()
    if sys.platform != "darwin":
        sys.exit("the window is the Mac's")

    def ask(cmd, tries=None):
        env = dict(os.environ, **({"APKSIM_DRIVE_TRIES": str(tries)} if tries else {}))
        out = subprocess.run(["python3", str(ROOT / "scripts" / "drive.py"), str(a.port), cmd], capture_output=True,
                             text=True, timeout=120, env=env).stdout
        m = re.search("^" + re.escape(cmd) + r" -> (.*)$", out, re.M)
        return m.group(1) if m else ""

    def window():
        m = re.search(r"content (\d+)x(\d+) pt, ([\d.]+) px/pt, locked, screen (\d+)x(\d+) at (-?\d+),(-?\d+)", ask("window"))
        return m and [float(x) for x in m.groups()]

    def pixels():
        m = re.search(r"\((\d+)x(\d+) px\)", ask("device"))
        return m and (int(m.group(1)), int(m.group(2)))

    def last_down():
        m = re.search(r"lastDown=(-?[\d.]+),(-?[\d.]+)", ask("stats"))
        return m and (float(m.group(1)), float(m.group(2)))

    def expect(what, px, shape=True):
        """The display is px pixels, all of it in the window at one scale (shape: and nothing else), clicks where drawn."""
        end = time.time() + 5
        while True:
            now, w = pixels(), window()
            if w:
                cw, ch, s, sw, sh, x, y = w
                whole = abs(sw * s - px[0]) <= 2 * s and abs(sh * s - px[1]) <= 2 * s and x >= 0 and y >= 0 and x + sw <= cw + 1 and y + sh <= ch + 1
                filled = abs(sw - cw) <= 1 and abs(sh - ch) <= 1 if shape else abs(sw - cw) <= 1 or abs(sh - ch) <= 1
            if now == px and w and whole and filled or time.time() > end:
                break
            time.sleep(0.2)
        check(now == px, f"{what}: the display is {now}, wanted {px}")
        check(bool(w and whole and filled), f"{what}: the window shows {w} (content, px/pt, screen and its place)")
        if not w:
            return None
        off = []
        for fx, fy in ((0.3, 0.3), (0.95, 0.5), (0.5, 0.9)):
            cx, cy = x + sw * fx, y + sh * fy
            ask(f"window click {cx:.1f} {cy:.1f}")
            got, want = last_down(), (px[0] * fx, px[1] * fy)
            if not got or max(abs(got[0] - want[0]), abs(got[1] - want[1])) > 2 * s + 1:
                off.append((got, want))
        check(not off, f"{what}: clicks land where they are drawn {off or ''}")
        return w

    def picture(name):
        ask(f"wshot {log.parent / name}.ppm")
        return cells(log.parent / f"{name}.ppm", 822 / 1782)

    if "pong" in ask("ping", 1):
        sys.exit(f"port {a.port} already has an apksim instance on it: give another --port")
    log = Path(tempfile.mkdtemp(prefix="window-lock-")) / "run.log"  # temp: stays, the last line names it
    proc = subprocess.Popen([str(ROOT / "apksim"), "--device", "phone", "--data-slots", "lockcheck", "--fresh", "--window",
                             "background", "--lock-display", "--window-cascade", "1", "--control", str(a.port), a.apk],
                            stdout=open(log, "w"), stderr=subprocess.STDOUT)
    try:
        end = time.time() + 120
        while proc.poll() is None and time.time() < end and "pong" not in ask("ping", 1):
            time.sleep(0.25)
        if proc.poll() is not None:
            check(False, f"the app runs (log: {log})")
            return
        time.sleep(1)
        phone = (822, 1782)
        expect("at launch", phone)
        for size in ("300x900", "260x400", "700x700"):
            ask(f"window {size}")
            expect(f"dragged to {size}", phone)
        still = picture("still")
        ask("window 200x434 4000")
        time.sleep(3)  # the bars are sent again meanwhile, every 250 ms or so
        w, held = window(), picture("held")
        time.sleep(1.5)
        off = max(abs(p - q) for p, q in zip(still, held))
        check(bool(w and w[0] > 201 and off < LIMIT), f"in the middle of a drag, at {w and w[:2]}, the bars are where they "
              f"were in the picture (a cell differs by {off:.1f} of 255 at most)")
        ask("window 380x824 600")
        time.sleep(1)
        dragged = expect("after a drag over time", phone)
        ask("window 1400x800 fill")
        wide = expect("in a wide window", phone, shape=False)
        if wide:
            before = last_down()
            ask(f"window click {wide[5] / 2:.0f} 300")
            check(wide[5] > 100 and last_down() == before, "a click on the black beside the screen reaches nothing")
        ask("window 380x824")
        ask("rotate")
        turned = expect("turned", phone[::-1])
        check(bool(dragged and turned and abs(turned[2] - dragged[2]) < 0.05), "turned: at the scale it was dragged to")
        ask("rotate left")
        expect("turned back", phone)
        ask("device galaxy-z-fold7")
        ask("fold closed")
        time.sleep(1.5)
        closed = pixels()
        expect("folded", closed)
        ask("fold open")
        time.sleep(1.5)
        opened = pixels()
        check(bool(opened and closed and opened != closed), f"unfolding gives another display: {closed}, {opened}")
        expect("unfolded", opened)
        ask("window 500x500")
        expect("unfolded, dragged", opened)
        ask("device galaxy-a56")
        expect("another device", (1080, 2340))
    finally:
        if proc.poll() is None:
            ask("quit")
        try:
            proc.wait(20)
        except subprocess.TimeoutExpired:
            proc.terminate()
        print(f"window lock: {'FAILED: ' + str(len(failures)) if failures else 'ok'} (log: {log})")


if __name__ == "__main__":
    main()
    sys.exit(1 if failures else 0)
