#!/usr/bin/env python3
"""The Mac's share menu takes an app's text outside the BMP after the app has loaded a native library (Mac only).

    python3 scripts/host-strings-check.py [APP.apk]

Loading a library replaces the JNI table, and apksim's own code then reads strings as HotSpot writes them: an emoji read
that way once ended the process in SimWindow.nativeShare. The share menu needs a window, so this opens one in the
background and the menu shows on it until the instance quits. NativeLoaderTest covers library and database paths.
"""
import os
import pathlib
import re
import socket
import subprocess
import sys
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
APK = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk")
TEXT = "trip 😀 words"

if sys.platform != "darwin":
    sys.exit("host-strings-check: the share menu is the Mac's")

with tempfile.TemporaryDirectory() as tmp:
    log = pathlib.Path(tmp) / "apksim.log"
    proc = subprocess.Popen([str(ROOT / "apksim"), "--window", "background", "--audio", "mute", "--control", "auto", "--timeout", "90", APK],
                            stdout=log.open("w"), stderr=subprocess.STDOUT, env={**os.environ, "APKSIM_STANDBY": "0"})

    def wait(pattern, seconds):
        end = time.monotonic() + seconds
        while True:
            text = log.read_text(errors="replace")
            found = re.search(pattern, text)
            if found:
                return found
            if time.monotonic() > end or proc.poll() is not None:
                sys.exit(f"host-strings-check: FAILED, no {pattern!r} (exit {proc.poll()}):\n{text[-4000:]}")
            time.sleep(0.05)

    port = int(wait(r"control port (\d+)", 90)[1])

    def send(command):
        with socket.create_connection(("127.0.0.1", port), timeout=20) as s, s.makefile("rw", encoding="utf-8") as f:
            print(command, file=f, flush=True)
            return f.readline().strip()

    try:
        wait(r"first-frame", 90)
        send("open apksim://documents")
        send("settle")
        answer = send("tap-text Share emoji")
        wait("shared: " + re.escape(TEXT), 20)
        time.sleep(3)  # the menu is shown on the main thread, after the line above
        if proc.poll() is not None or not send("ping"):
            sys.exit(f"host-strings-check: FAILED, the instance ended (exit {proc.poll()}):\n{log.read_text(errors='replace')[-4000:]}")
        send("quit")
        proc.wait(timeout=20)
        print("host-strings-check: PASS")
    except (OSError, subprocess.TimeoutExpired) as e:
        time.sleep(1)
        sys.exit(f"host-strings-check: FAILED, {e} (exit {proc.poll()}, tap: {locals().get('answer')}):\n{log.read_text(errors='replace')[-4000:]}")
    finally:
        if proc.poll() is None:
            proc.kill()  # our own child
