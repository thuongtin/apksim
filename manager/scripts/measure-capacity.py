#!/usr/bin/env python3
"""Measures what N apksim instances of one APK take, each with its own data slot and device (docs/design.md, section 4).

Usage: measure-capacity.py N [N...] [--apk APK] [--window headless|canvas] [--devices A,B] [--at-once K] [--json FILE]

Every instance is a cold launch (no standby) of the same APK with a different --device and --serial. For each N:
  first frame   what each launch prints, plus the wall time from the first spawn to the last first frame
  memory        `stats` footprintMb (as `footprint PID` shows it) SETTLE seconds after the last first frame
  CPU at rest   process CPU time over a WINDOW-second gap with nothing driving the apps
  ports, files  listening TCP ports and open descriptors per process
--at-once K starts at most K at a time: the next one starts when an earlier one drew its first frame.
Stops before a larger N when macOS reports memory pressure or less than MIN_FREE percent free. Quits every instance it
started, whatever happens, and reports any that is left.
"""
import argparse, json, os, re, signal, socket, statistics, subprocess, sys, threading, time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEVICES = ["phone", "galaxy-s25", "galaxy-a56", "galaxy-s25-plus", "galaxy-s25-ultra"]
SETTLE, WINDOW, MIN_FREE, LAUNCH = 8, 10, 25, 120


def clean_env():
    """The launcher passes its whole environment to the app: give it only what a launch needs."""
    env = {k: os.environ[k] for k in ("HOME", "PATH", "TMPDIR", "USER", "LANG") if k in os.environ}
    return dict(env, APKSIM_STANDBY="0", APKSIM_NO_DEFAULTS="1")


def pressure():
    level = int(subprocess.run(["sysctl", "-n", "kern.memorystatus_vm_pressure_level"], capture_output=True, text=True).stdout)
    out = subprocess.run(["memory_pressure", "-Q"], capture_output=True, text=True).stdout
    free = re.search(r"free percentage: (\d+)%", out)
    return level, int(free[1]) if free else 100


def ctl(port, command):
    with socket.create_connection(("127.0.0.1", port), timeout=20) as s:
        s.sendall((command + "\n").encode())
        return s.makefile().readline().strip()


def cpu_seconds(pids):
    out = subprocess.run(["ps", "-o", "pid=,time=", "-p", ",".join(map(str, pids))], capture_output=True, text=True).stdout
    total = {}
    for line in out.splitlines():
        pid, clock = line.split()
        seconds = 0.0
        for part in clock.split(":"):
            seconds = seconds * 60 + float(part)
        total[int(pid)] = seconds
    return total


class Instance:
    def __init__(self, i, apk, window):
        self.i, self.port, self.frame, self.error = i, None, None, None
        self.drawn = threading.Event()
        self.begun = time.monotonic()
        shown = ["--headless"] if window == "headless" else ["--window", window]
        self.device = DEVICES[i % len(DEVICES)]
        self.proc = subprocess.Popen(
            [os.path.join(ROOT, "apksim"), "--no-network", *shown, "--control", "auto", "--data-slots", "capacity",
             "--device", self.device, "--serial", f"CAPACITY{i:03d}", apk],
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True, env=clean_env())
        self.tail = []
        threading.Thread(target=self.drain, daemon=True).start()

    def drain(self):
        for line in self.proc.stderr:
            self.tail = (self.tail + [line.rstrip()])[-15:]
            if self.port is None and (m := re.search(r"control port (\d+)", line)):
                self.port = int(m[1])
            if self.frame is None and (m := re.search(r"first-frame\s+(\d+) ms", line)):
                self.frame = int(m[1])
                self.last = time.monotonic()
                self.drawn.set()
        self.drawn.set()


    def waiting(self):
        """Still on its way to a first frame. One that takes too long is counted as failed and gives up its place."""
        if not self.drawn.is_set() and time.monotonic() - self.begun > LAUNCH:
            self.error = f"no first frame in {LAUNCH} s"
            self.drawn.set()
        return not self.drawn.is_set()


def stop(instances):
    for x in instances:
        try:
            if x.port and x.proc.poll() is None:
                ctl(x.port, "quit")
        except OSError:
            pass
    deadline = time.monotonic() + 15
    for x in instances:
        try:
            x.proc.wait(max(0.1, deadline - time.monotonic()))
        except subprocess.TimeoutExpired:
            x.proc.terminate()
            try:
                x.proc.wait(5)
            except subprocess.TimeoutExpired:
                x.proc.kill()
                x.proc.wait()


def listening(pids):
    out = subprocess.run(["lsof", "-nP", "-a", "-iTCP", "-sTCP:LISTEN", "-Fpn", "-p", ",".join(map(str, pids))],
                         capture_output=True, text=True).stdout
    return sum(1 for line in out.splitlines() if line.startswith("n"))


def descriptors(pids):
    """The most files one of the processes has open."""
    out = subprocess.run(["lsof", "-p", ",".join(map(str, pids)), "-Ff"], capture_output=True, text=True).stdout
    return max((block.count("\nf") for block in re.split(r"^p", out, flags=re.M)[1:]), default=0)


def measure(n, options):
    level, free = pressure()
    if level > 1 or free < MIN_FREE:
        print(f"{n} instances: not run, memory pressure level {level}, {free}% free", flush=True)
        return None
    instances, limit = [], options.at_once or n
    load = os.getloadavg()[0]
    begun = time.monotonic()
    try:
        for i in range(n):
            while sum(x.waiting() for x in instances) >= limit:
                time.sleep(0.02)
            instances.append(Instance(i, options.apk, options.window))
        for x in instances:
            while x.waiting():
                time.sleep(0.02)
            if x.frame is None and not x.error:
                x.error = " | ".join(x.tail[-4:]) or "no first frame"
        good = [x for x in instances if not x.error]
        for x in instances:
            if x.error:
                print(f"  instance {x.i} failed: {x.error}", flush=True)
        if not good:
            return None
        wall = max(x.last for x in good) - begun
        time.sleep(SETTLE)
        pids = [x.proc.pid for x in good]
        before, t = cpu_seconds(pids), time.monotonic()
        time.sleep(WINDOW)
        after, span = cpu_seconds(pids), time.monotonic() - t
        cpu = [100 * (after[p] - before[p]) / span for p in pids if p in after]
        for x in good:
            if x.proc.poll() is not None:
                print(f"  instance {x.i} ended by itself, exit {x.proc.returncode}: {' | '.join(x.tail[-6:])}", flush=True)
        good = [x for x in good if x.proc.poll() is None]
        if not good:
            return None
        pids = [x.proc.pid for x in good]
        stats = [ctl(x.port, "stats") for x in good]
        memory = [float(re.search(r"footprintMb[= ]([\d.]+)", s)[1]) for s in stats]
        slots = {re.search(r" data=(.*) clockAheadMs=", s)[1] for s in stats}
        level, free = pressure()
        row = dict(instances=n, window=options.window, atOnce=limit, alive=len(good), load1=round(load, 1),
                   firstFrameMedianMs=round(statistics.median(x.frame for x in good)),
                   firstFrameMaxMs=max(x.frame for x in good), allReadyS=round(wall, 1),
                   footprintMedianMb=round(statistics.median(memory)), footprintTotalMb=round(sum(memory)),
                   cpuIdleMedianPct=round(statistics.median(cpu), 2), cpuIdleTotalPct=round(sum(cpu), 1),
                   ports=listening(pids), descriptorsMax=descriptors(pids), slots=len(slots),
                   pressureLevel=level, freePct=free)
        print(json.dumps(row), flush=True)
        if n == 1:
            print("  " + stats[0], flush=True)
        return row
    finally:
        stop(instances)
        left = [x.proc.pid for x in instances if x.proc.poll() is None]
        if left:
            print(f"  STILL RUNNING: {left}", flush=True)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("n", type=int, nargs="+")
    p.add_argument("--apk", default=os.path.join(ROOT, "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk"))
    p.add_argument("--window", choices=["headless", "canvas"], default="headless")
    p.add_argument("--at-once", type=int)
    p.add_argument("--json")
    p.add_argument("--devices", help="comma separated --device names, handed out in turn")
    options = p.parse_args()
    if options.devices:
        DEVICES[:] = options.devices.split(",")
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    rows = []
    for n in options.n:
        row = measure(n, options)
        if row is None:
            break
        rows.append(row)
    if options.json:
        with open(options.json, "a") as f:
            f.writelines(json.dumps(r) + "\n" for r in rows)
    return 0 if len(rows) == len(options.n) else 1


if __name__ == "__main__":
    sys.exit(main())
