#!/usr/bin/env python3
"""Mac. Build testapks/slot-probe into an empty directory, then pass that directory here."""
import base64
import hashlib
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time

import instance

ROOT = Path(__file__).resolve().parents[1]
LAUNCH = str(ROOT / "apksim")
APK = Path(sys.argv[1]).resolve()
FAILED = []


def check(label, ok, detail):
    print("ok" if ok else "FAIL", label, detail, flush=True)
    if not ok:
        FAILED.append(label)


def run(name, slot="shared", *, warm=False, grant=True, switch=False, extra=()):
    pkg = "dev.apksim.slotprobe." + name
    folder = home / "cache/data" / pkg / slot
    sample = folder / "files/probe"
    sample.unlink(missing_ok=True)
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    env = dict(os.environ, APKSIM_HOME=str(home), APKSIM_NO_DEFAULTS="1", APKSIM_DEVICE_PROFILE="",
               APKSIM_STANDBY=str(int(warm)), APKSIM_STANDBY_REFILL="0", APKSIM_APK_AOT="0")
    if warm:
        client = ROOT / "work/runtime/apksim-client"
        sock = subprocess.check_output([client, "sock", f"{ROOT}:{home}", "n"], text=True).strip()
        subprocess.run([LAUNCH, "--spawn-standby", "n"], check=True, env=env)
        until(lambda: Path(sock).exists() and Path(sock + ".pid").exists())
        standby = int(Path(sock + ".pid").read_text())
    args = [LAUNCH, "--audio", "mute", "--headless", "--no-autofill", "--no-network", "--control", str(port),
            "--permissions", "grant" if grant else "deny", "--data-slot", slot, "--device", "pixel-10-pro-fold",
            *extra, str(APK / (name + ".apk"))]
    def ctl(cmd):
        return instance.control(port, cmd, 20)

    def shell(cmd):
        result = ctl("tabshell full " + base64.b64encode(cmd.encode()).decode())
        return base64.b64decode(result.split()[-1]).decode()

    def read():
        if not sample.exists():
            return {}
        return dict(line.split("=", 1) for line in sample.read_text().splitlines() if "=" in line)

    with tempfile.TemporaryFile("w+") as log:
        p = subprocess.Popen(args, env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            until(lambda: read() or p.poll() is not None)
            if not read():
                raise RuntimeError("probe did not write")
            time.sleep(.6)
            first = read()
            if warm:
                check("standby handoff", int(shell("pidof " + pkg).strip()) == standby, standby)
            if switch:
                uid = first["uid"]
                window = re.search(r"mOwnerUid=(\d+)", shell("dumpsys window"))
                package = re.search(r"userId=(\d+)", shell("dumpsys package " + pkg))
                ids = [uid, first["appUid"], window and window[1], package and package[1]]
                check("UID process/app/window/package", len(set(ids)) == 1, ids)
                for device, dpi in (("phone", "320"), ("pixel-10-pro-fold", "390")):
                    ctl("device " + device)
                    until(lambda: read().get("dpi", "").startswith(dpi + ","))
                    seen = read()["dpi"] + "," + shell("getprop ro.sf.lcd_density").strip()
                    check("metrics/java/jni/shell " + device, seen == ",".join([dpi] * 4), seen)
            end = read()
            elapsed, uptime, ns = map(int, end["time"].split(","))
            check("clock/alarm " + name, elapsed == uptime == ns // 1000000 and
                  0 <= int(end.get("alarm", -1)) < 500, (end["time"], end.get("alarm")))
            return first, elapsed
        except Exception:
            log.seek(0)
            print(log.read()[-2000:], file=sys.stderr)
            raise
        finally:
            if p.poll() is None:
                ctl("quit")
            if p.wait(timeout=45):
                raise RuntimeError("app exited with " + str(p.returncode))


def until(condition):
    deadline = time.monotonic() + 45
    while not condition():
        if time.monotonic() > deadline:
            raise TimeoutError(condition)
        time.sleep(.05)


def verify():
    a, last = run("one", switch=True)
    second, later = run("one")
    check("relaunch", int(second["start"]) >= last, (last, second["start"]))
    check("boot", int(a["count"]) > 0 and second["count"] == a["count"] and
          abs(int(second["boot"]) - int(a["boot"])) < 1500, (a["count"], a["boot"], second["boot"]))
    b, _ = run("two")
    c, _ = run("three")
    check("signer scope", a["id"] == second["id"] == c["id"] != b["id"], [x["id"] for x in (a, second, b, c)])
    saved = home / "cache/data/dev.apksim.slotprobe.one"
    shutil.copytree(saved, home / "backup", symlinks=True)
    another, _ = run("one", "other")
    check("slot scope", a["id"] != another["id"], another["id"])
    seed = "0123456789abcdef"
    old, _ = run("one", "old", extra=("--setting", "secure:android_id=" + seed))
    kept, _ = run("one", "old")
    check("preserve previous settings", old["id"] == kept["id"] == seed, kept["id"])
    fresh, _ = run("one", "old", extra=("--fresh",))
    check("fresh", fresh["id"] != seed, fresh["id"])
    # A slot from before the upgrade, without the settings file, still has an install record.
    device = saved / "old.device"
    (device / "settings.properties").unlink()
    migrated, _ = run("one", "old")
    legacy = hashlib.sha256(b"apksim-android-id:old").hexdigest()[:16]
    check("pre-upgrade install", migrated["id"] == legacy, migrated["id"])
    # Simulate a backup ahead of this host's monotonic clock and a wall-clock edit.
    future = last + 86_400_000
    (device / "boot.properties").write_text(f"elapsed={future}\nhost={future}\n")
    moved, _ = run("one", "old", extra=("--clock", "2020-01-01T00:00:00Z"))
    check("restored floor", int(moved["start"]) >= future, (future, moved["start"]))
    saved.rename(home / "before-restore")
    (home / "backup").rename(saved)
    again, _ = run("one", warm=True)
    check("restore", again["id"] == a["id"] and int(again["start"]) >= later and
          again["count"] == a["count"], (later, again["start"], again["id"]))
    for name, granted, result in (("one", True, a), ("one", False, None), ("legacy", True, None),
                                  ("legacy", False, None)):
        if not result:
            result, _ = run(name, grant=granted, extra=("--phone", "phoneType=cdma"))
        expect = ["null"] * 6 + ["unknown"] if name == "legacy" and granted else ["denied"] * 7
        check(f"{name} grant={granted}", result["ids"].split(",") == expect + ["null", "null"], result["ids"])


with tempfile.TemporaryDirectory(prefix="slot-probe-", dir=os.environ.get("APKSIM_HOME")) as d:
    home = Path(d)
    verify()
if FAILED:
    sys.exit("Failed: " + ", ".join(FAILED))
