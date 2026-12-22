#!/usr/bin/env python3
"""Checks that a control command that does not arrive, or gets no answer, is reported by the script that sent it.

  control-senders-check.py             against a stand-in for the instance: no JVM, a few seconds

data-slot-check.sh's `ctl` (bash's /dev/tcp), drive.py, ctl.py and both.py. instance.py's `stop` is in instance-check.py.
"""
import os
from pathlib import Path
import re
import socketserver
import subprocess
import sys
import tempfile
import threading

HERE = Path(__file__).resolve().parent
FAILED = []
SECONDS = 4  # of quits sent while children end: the defect lost about one in ten


def check(what, good, more=""):
    print(("ok   " if good else "FAIL ") + what + ("" if good or more == "" else f": {more}"), flush=True)
    if not good:
        FAILED.append(what)


class Instance(socketserver.ThreadingTCPServer):
    """Answers as an instance does: a line for a line, nothing but the end of the connection for `quit`, and for `lost`
    too, which is an instance that ends before it answers."""
    daemon_threads, allow_reuse_address, request_queue_size = True, True, 128

    class RequestHandlerClass(socketserver.StreamRequestHandler):
        def handle(self):
            for line in self.rfile:
                cmd = line.decode().strip()
                with self.server.lock:
                    self.server.got.append(cmd)
                if cmd.split()[0] in ("quit", "lost", "type"):
                    return
                self.wfile.write(b"pong\n" if cmd == "ping" else b"ok\n")

    def __init__(self):
        super().__init__(("127.0.0.1", 0), self.RequestHandlerClass)
        self.got, self.lock, self.port = [], threading.Lock(), self.server_address[1]
        threading.Thread(target=self.serve_forever, daemon=True).start()


def function(name):
    """A function of data-slot-check.sh, as it is written there."""
    text = (HERE / "data-slot-check.sh").read_text()
    m = re.search(rf"^{name}\(\) (?:{{ .* }}$|[({{](?:.|\n)*?^[)}}]$)", text, re.M)
    if not m:
        raise SystemExit(f"control-senders-check: data-slot-check.sh has no {name}()")
    return m[0] + "\n"


def bash(script, *args):
    return subprocess.run(["/bin/bash", "-c", script, "bash", *map(str, args)], capture_output=True, text=True, timeout=60)


def shell(up, down):
    # The next check sees the defect with macOS's bash 3.2; this one holds the cure where bash tries the connect again.
    check("bash ctl: connects in a subshell, which has no children", function("ctl").startswith("ctl() (\n"))
    # What the end of data-slot-check.sh does, many times: a command sent by the script's own shell, not in $(...), while
    # one of its children ends.
    r = bash(function("ctl") + """
      sent=0 failed=0 end=$((SECONDS + $2))
      while ((SECONDS < end)); do
        for _ in 1 2 3 4 5 6 7 8; do /usr/bin/true & done
        for _ in 1 2 3 4 5 6 7 8; do ctl "$1" quit >/dev/null 2>&1 || failed=$((failed + 1)); sent=$((sent + 1)); done
        wait
      done
      echo "$sent $failed"
    """, up.port, SECONDS)
    sent, failed = map(int, r.stdout.split())
    got = up.got.count("quit")
    check(f"bash ctl: every quit arrives while other children end ({sent} sent)", sent > 50 and got == sent and not failed,
          f"{got} arrived, ctl reported {failed}")
    r = bash(function("ctl") + 'ctl "$1" ping', up.port)
    check("bash ctl: prints the answer", (r.returncode, r.stdout) == (0, "pong\n"), r)
    r = bash(function("ctl") + 'ctl "$1" quit', down)
    check("bash ctl: a command that was not sent is an error and says so",
          r.returncode != 0 and "'quit' was not sent" in r.stderr, r)
    r = bash("mode=cold fail=0 OUT=/nonexistent\n" + function("bad") + function("unasked") + """
      sleep 50 & pid=$!
      unasked "$1" "$pid" "" ; wait "$pid"; echo "fail=$fail"
    """, down)
    check("a quit that was not sent fails data-slot-check.sh, which does not wait for ever",
          r.stdout == "fail=1\n" and "quit did not reach" in r.stderr, r)


def python(up, down, name, send):
    """send(PORT, CMD...): runs drive.py or ctl.py with these commands."""
    r = send(up.port, "ping")
    check(f"{name}: prints the answer", r.returncode == 0 and "pong" in r.stdout and not r.stderr, r)
    r = send(up.port, "quit")
    check(f"{name}: a quit is answered by the end of the connection", r.returncode == 0 and not r.stderr, r)
    r = send(up.port, "ping", "lost 1 2", "ping")
    check(f"{name}: a command without an answer is an error and says so",
          r.returncode == 1 and "no answer to `lost 1 2`" in r.stderr and r.stdout.count("pong") == 1, r)
    r = send(up.port, "type hunter2")
    check(f"{name}: and does not repeat what was typed", r.returncode == 1 and "hunter2" not in r.stdout + r.stderr, r)
    r = send(down, "quit")
    check(f"{name}: a quit that was not sent is an error and says so",
          r.returncode == 1 and str(down) in r.stderr and "Traceback" not in r.stderr, r)


def main():
    up, gone = Instance(), Instance()
    down = gone.port  # nothing listens there any more
    gone.shutdown()
    gone.server_close()
    shell(up, down)
    run = lambda *cmd, **env: subprocess.run([sys.executable, *map(str, cmd)], capture_output=True, text=True, timeout=60,
                                             env={**os.environ, **env})
    python(up, down, "drive.py", lambda port, *cmds: run(HERE / "drive.py", port, *cmds, APKSIM_DRIVE_TRIES="1"))
    both = lambda *cmds: run(HERE / "both.py", up.port, "/nonexistent", *cmds)  # `sim` uses neither adb nor the folder
    r = both("sim ping", "sim quit")
    check("both.py: a quit is answered by the end of the connection",
          r.returncode == 0 and "pong" in r.stdout and not r.stderr, r)
    r = both("sim lost", "sim ping")
    check("both.py: a command without an answer is an error and says so",
          r.returncode == 1 and "no answer to `lost`" in r.stderr and "pong" not in r.stdout, r)
    with tempfile.TemporaryDirectory() as state:
        mine = Path(state) / "tmp" / str(os.getpid())  # an instance is a running PID with a control.port
        mine.mkdir(parents=True)

        def ctl(port, *cmds):
            (mine / "control.port").write_text(str(port))
            return run(HERE / "ctl.py", " ; ".join(cmds), APKSIM_HOME=state)
        python(up, down, "ctl.py", ctl)
    if FAILED:
        raise SystemExit(f"{len(FAILED)} FAILED: " + "; ".join(FAILED))
    print("control senders check passed")


if __name__ == "__main__":
    main()
