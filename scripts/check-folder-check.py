#!/usr/bin/env python3
"""A check that fails keeps its log and pictures and names their folder; one that passes leaves nothing.

Usage: check-folder-check.py
1. scripts/check_folder.py by itself: each way a check can end.
2. The six checks that use it, each made to fail as soon as it has something to look at: copies of them in a checkout
   whose `apksim` writes a line and exits 1, and for the two that take a running instance, a control port that answers
   with pictures nobody can read. No instance is started. Standard library only.
"""
import os, shutil, socket, struct, subprocess, sys, tempfile, threading
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent
APKSIM = """#!/bin/bash
echo "stand-in apksim: $*"
while [[ $# -gt 0 ]]; do [[ "$1" != --out ]] || echo "stand-in server" > "$2/server.log"; shift; done
exit 1
"""
fails = 0


def check(ok, what):
    global fails
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    fails += not ok


def run(folder, args, cwd):
    """A command whose temporary folder is `folder`: (exit status, output, what it left there)."""
    folder.mkdir()
    env = dict(os.environ, TMPDIR=str(folder), APKSIM_DRIVE_TRIES="1", PYTHONDONTWRITEBYTECODE="1")
    r = subprocess.run([sys.executable, *map(str, args)], cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                       text=True, timeout=60)
    return r.returncode, r.stdout, sorted(str(p.relative_to(folder)) for p in folder.rglob("*") if p.is_file()), sorted(folder.iterdir())


def helper(top):
    """check_folder.py: what each end leaves."""
    begin = "import check_folder, os, sys\nd = check_folder.make('x-', inputs=['app.apk'])\nopen(d + '/app.apk', 'w').close()\n"
    log = "open(d + '/run.log', 'w').close()\n"
    for name, code, status, stays in (
            ("passed", log + "check_folder.leave(0)", 0, False),
            ("failed", log + "check_folder.leave(1)", 1, True),
            ("raised", log + "raise ValueError(1)", 1, True),
            ("sys.exit with a message", log + "sys.exit('port 1 is in use')", 1, True),
            ("ended without leave", log, 0, True),
            ("failed with nothing but the input", "check_folder.leave(1)", 1, False)):
        code, said, files, left = run(top / name.replace(" ", "-"), ["-c", begin + code], SCRIPTS)
        named = any(str(p) in said for p in left)
        check(code == status and len(left) == stays and named == stays and not any("app.apk" in f for f in files),
              f"{name}: exit {code}, {'kept and named' if stays else 'nothing left'}" + ("" if named == stays else f": {files} {said[-300:]}"))


class Control:
    """A control port that says ok to everything, streams frames that are no pictures and saves such a `shot`."""

    def __init__(self, encoder=True):
        self.encoder, self.stills = encoder, []
        self.s = socket.create_server(("127.0.0.1", 0))
        self.port = self.s.getsockname()[1]
        threading.Thread(target=self.accept, daemon=True).start()

    def accept(self):
        while True:
            threading.Thread(target=self.serve, args=(self.s.accept()[0],), daemon=True).start()

    @staticmethod
    def frame(c, flag):
        body = struct.pack(">iiqi", 822, 1782, 0, 1000) + bytes([flag]) + b"not a picture"
        c.sendall(struct.pack(">i", len(body)) + body)

    def serve(self, c):
        try:
            for line in c.makefile("r"):
                word, _, rest = line.strip().partition(" ")
                if word == "stream" and "h264" in rest and not self.encoder:
                    c.sendall(b"err no encoder\n")
                elif word == "stream":
                    c.sendall(b"ok stream h264\n" if "h264" in rest else b"ok stream\n")
                    if "still" in rest:
                        self.stills.append(c)
                    self.frame(c, 1)
                else:
                    if word == "shot":
                        Path(rest).write_bytes(b"not a picture")
                    c.sendall(b"ok\n")
                    if word == "tap":
                        for s in self.stills:
                            self.frame(s, 2)
        except OSError:  # the check ended
            pass


def free_port():
    with socket.create_server(("127.0.0.1", 0)) as s:
        return s.getsockname()[1]


def failing(top, root, script, args, evidence):
    code, said, files, left = run(top / script, [root / "scripts" / script, *args], root)
    kept = [f for f in files if f.endswith(evidence)]
    named = len(left) == 1 and str(left[0].resolve()) in said.replace(str(left[0]), str(left[0].resolve()))
    return (code != 0 and bool(kept) and named and not any(f.endswith("app.apk") for f in files),
            f"{script} failed: {evidence} is kept and its folder named" + ("" if kept and named else f": exit {code}, {files} {said[-600:]}"))


def main():
    with tempfile.TemporaryDirectory(prefix="check-folder-") as d:
        top = Path(d).resolve()
        helper(top)
        root = top / "checkout"
        (root / "scripts").mkdir(parents=True)
        for p in SCRIPTS.glob("*.py"):
            shutil.copy(p, root / "scripts")
        (root / "apksim").write_text(APKSIM)
        (root / "apksim").chmod(0o755)
        apk = root / "a.apk"
        apk.write_bytes(b"no app")
        cases = [("skin-window-check.py", [apk, "--port", free_port()], "run.log"),
                 ("display-size-check.py", [apk, "--port", free_port()], "run.log"),
                 ("native-gl-check.py", [apk, "--port", free_port()], "instance.log"),
                 ("mcp-check.py", ["--apk", apk], "server.log"),
                 ("still-frame-check.py", [Control().port], "still-check-home.png"),
                 ("stream-bars-check.py", [Control().port], "shown.png")]
        with ThreadPoolExecutor(len(cases)) as pool:
            for ok, what in pool.map(lambda c: failing(top, root, *c), cases):
                check(ok, what)
        code, said, _, left = run(top / "skipped", [root / "scripts/still-frame-check.py", Control(encoder=False).port], root)
        check(code == 0 and "skipped" in said and not left, "still-frame-check.py skipped: nothing left")
    print("check-folder-check: " + (f"{fails} FAILED" if fails else "all passed"))
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
