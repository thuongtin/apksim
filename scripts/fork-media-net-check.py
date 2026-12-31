#!/usr/bin/env python3
"""MediaPlayer opens no URL for an app without the INTERNET permission (fork/changes/upstream-11a10eb05.md).

    scripts/fork-media-net-check.py [LAUNCHER]

testapks/media-net-fixture prepares a MediaPlayer on $MEDIA_URL, a server of this script's: it must see no request."""
import http.server
import os
import pathlib
import subprocess
import sys
import threading

ROOT = pathlib.Path(__file__).resolve().parent.parent
LAUNCHER = sys.argv[1] if len(sys.argv) > 1 else str(ROOT / "apksim")
APK = ROOT / "testapks/media-net-fixture/media-net-fixture.apk"
asked = []


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        asked.append(self.path)
        self.send_error(404)

    def log_message(self, *args):
        pass


server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
threading.Thread(target=server.serve_forever, daemon=True).start()
env = dict(os.environ, APKSIM_STANDBY="0", APKSIM_LOGCAT="1")
run = subprocess.run([LAUNCHER, "--headless", "--audio", "mute", "--env", f"MEDIA_URL=http://127.0.0.1:{server.server_port}/a.mp3",
                      "--exit-after-first-frame", str(APK)],
                     env=env, capture_output=True, text=True, errors="replace", timeout=180)
out = run.stdout + run.stderr
refused = "MediaNet" in out and "failed: java.io.IOException" in out
print(("ok   " if refused else "FAIL ") + "MediaPlayer.prepare fails" + ("" if refused else f": {out[-3000:]}"))
print(("ok   " if not asked else "FAIL ") + f"the server saw no request: {asked}")
sys.exit(0 if refused and not asked else 1)
