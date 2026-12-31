#!/usr/bin/env python3
"""MediaPlayer opens no URL for an app without the INTERNET permission (fork/changes/upstream-11a10eb05.md).

    scripts/fork-media-net-check.py [LAUNCHER]

testapks/media-net-fixture opens $MEDIA_URL, a server of this script's, from its Application's constructor
(MediaExtractor) and then from its activity (MediaPlayer): both fail, the server sees no request, and the app starts.
It also opens a media resource from the constructor and reads its storage figures from attachBaseContext, neither of which may
make the Application."""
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
early = "constructor failed: java.io.IOException" in out
print(("ok   " if early else "FAIL ") + "MediaExtractor fails in the Application's constructor" + ("" if early else f": {out[-3000:]}"))
late = ": failed: java.io.IOException" in out
print(("ok   " if late else "FAIL ") + "MediaPlayer.prepare fails" + ("" if late else f": {out[-3000:]}"))
more = True
for name, line in (("opening a resource from the constructor does not stop the app", "I/MediaNet: resource: "),
                   ("attachBaseContext reads the storage figures", "storage: code true")):
    found = line in out
    more = more and found
    print(("ok   " if found else "FAIL ") + name + ("" if found else f": {out[-3000:]}"))
refused = early and late and more
print(("ok   " if not asked else "FAIL ") + f"the server saw no request: {asked}")
sys.exit(0 if refused and not asked else 1)
