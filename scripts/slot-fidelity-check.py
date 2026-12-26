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


def run(name, slot="shared", *, warm=False, grant=True, switch=False, reader=False, extra=()):
    pkg = "dev.apksim.slotprobe." + name
    folder = home / "cache/data" / pkg / slot
    sample = folder / "files/probe"
    sample.unlink(missing_ok=True)
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    env = dict(os.environ, APKSIM_HOME=str(home), APKSIM_NO_DEFAULTS="1", APKSIM_DEVICE_PROFILE="",
               APKSIM_STANDBY=str(int(warm)), APKSIM_STANDBY_REFILL="0", APKSIM_APK_AOT="0")
    if reader:
        # The launcher normally omits data-file when starting a child. Exercise the guard
        # even if a JVM option inherited from the environment supplies the same seed.
        env["JAVA_TOOL_OPTIONS"] = "-Dapksim.dataFile.0=files/seed=text:initial"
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
            until(lambda: "alarm" in read() or p.poll() is not None)
            first = read()
            if reader:
                shared_slot(folder, first, int(shell("pidof " + pkg).strip()), shell)
            if warm:
                check("standby handoff", int(shell("pidof " + pkg).strip()) == standby, standby)
            if switch:
                uid = first["uid"]
                window = re.search(r"mOwnerUid=(\d+)", shell("dumpsys window"))
                package = re.search(r"userId=(\d+)", shell("dumpsys package " + pkg))
                ids = [uid, first["appUid"], window and window[1], package and package[1]]
                check("UID process/app/window/package", len(set(ids)) == 1, ids)
                user = shell("ps").splitlines()[-1].split()[0]
                check("ps USER", user == "u0_a" + str(int(uid) - 10000), (user, uid))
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


def shared_slot(folder, first, pid, shell):
    device = folder.with_name(folder.name + ".device")
    record = device / "android-id.properties"
    seed = folder / "files/seed"
    check("seed after identity", seed.read_text() == "initial" and
          {"source=signer-v2", "id=" + first["id"]} <= set(record.read_text().splitlines()), first["id"])
    # An ID the settings saved after the launch wins over the record, in a second process too.
    changed = "feedfacefeedface"
    # (echo: tabshell answers a command without output with no payload to decode)
    shell("settings put secure android_id " + changed + "; echo put")
    until(lambda: "secure/android_id=" + changed in (device / "settings.properties").read_text())
    seed.write_text("in use")
    before = {f: f.read_bytes() for f in (seed, device / "boot.properties", record)}
    (folder / "files/start-reader").touch()
    reply = folder / "files/reader"
    until(lambda: reply.exists())
    child, identity = reply.read_text().split(":")
    main = shell("settings get secure android_id").strip()
    check("reader PID and ID", int(child) != pid and identity == main == changed, (pid, child, main, identity))
    for f, original in before.items():
        check("reader preserves " + f.name, f.read_bytes() == original, len(original))


def launch_records():
    # Only the launcher sandbox is needed here, not a browser or a beam server.
    env = dict(os.environ, APKSIM_HOME=str(home), APKSIM_NO_DEFAULTS="1", APKSIM_STANDBY="0",
               APKSIM_STANDBY_REFILL="0", APKSIM_APK_AOT="0", APKSIM_DEVICE_PROFILE="")

    def launch(label, *args, beam=False):
        opts = dict(env, APKSIM_BEAM_SANDBOX="1") if beam else env
        p = subprocess.run([LAUNCH, "--headless", "--audio", "mute", "--no-autofill", "--no-network",
                            "--exit-after-first-frame", *args, str(APK / "one.apk")],
                           env=opts, capture_output=True, text=True, timeout=120)
        check(label, p.returncode == 0 and "first-frame" in p.stderr, p.returncode)
        if p.returncode:
            print(p.stderr[-1200:], file=sys.stderr)
        return p.stderr

    package = home / "cache/data/dev.apksim.slotprobe.one"
    launch("beam fresh", "--fresh", "--data-slots", "beam", beam=True)
    beam_id = package / "beam-0.device/android-id.properties"
    initial = beam_id.read_bytes()
    launch("beam reopen", "--data-slots", "beam", beam=True)
    check("beam keeps identity", b"source=signer-v2" in initial and beam_id.read_bytes() == initial, len(initial))

    launch("identity seed", "--data-slot", "broken")
    record = package / "broken.device/android-id.properties"
    identity = next(line for line in record.read_text().splitlines() if line.startswith("id="))
    for label, damage in (("invalid UTF-8", b"\xff"), ("bad escape", b"id=\\uZZZZ")):
        record.write_bytes(damage)
        log = launch(label, "--data-slot", "broken")
        check(label + " recovery", "invalid android-id.properties" in log and
              identity.encode() in record.read_bytes().splitlines(), identity)
    damaged = (("empty", b""), ("no id", b"source=signer-v2\n"), ("blank id", b"source=saved\nid=\n"),
               ("short id", b"source=signer-v2\nid=1234\n"), ("not hex", b"source=slot-v1\nid=zzzzzzzzzzzzzzzz\n"))
    for label, damage in damaged:
        record.write_bytes(damage)
        log = launch(label, "--data-slot", "broken")
        check(label + " recovery", "invalid android-id.properties" in log and
              identity.encode() in record.read_bytes().splitlines(), identity)
    # A seed need not look like a device's ID: its record is not damaged.
    launch("odd seed", "--data-slot", "odd", "--setting", "secure:android_id=my-test-id")
    log = launch("odd seed reopen", "--data-slot", "odd")
    check("odd seed kept", "invalid android-id.properties" not in log and
          b"id=my-test-id" in (package / "odd.device/android-id.properties").read_bytes().splitlines(), "my-test-id")
    legacy = hashlib.sha256(b"apksim-android-id:broken").hexdigest()[:16]
    for label, damage in damaged:
        (record.parent / "settings.properties").unlink(missing_ok=True)
        record.write_bytes(damage)
        log = launch(label + ", no settings", "--data-slot", "broken")
        check(label + " fallback", "legacy slot ID" in log and
              ("id=" + legacy).encode() in record.read_bytes().splitlines(), legacy)
    (record.parent / "settings.properties").unlink(missing_ok=True)
    record.write_bytes(b"\xff")
    log = launch("no settings", "--data-slot", "broken")
    check("legacy fallback", "legacy slot ID" in log and
          ("id=" + legacy).encode() in record.read_bytes().splitlines(), legacy)


def interrupted(expected):
    # Suspend the actual JVM at each boundary. Polling files alone misses the rename window.
    jdb = ROOT / "work/jdk-24/Contents/Home/bin/jdb"
    debugger = str(jdb) if jdb.exists() else shutil.which("jdb")
    source = ROOT / "runtime/src/main/java/dev/apksim/SlotDevice.java"
    move = next(n for n, line in enumerate(source.read_text().splitlines(), 1)
                if "Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING," in line)
    stops = (("before", "in dev.apksim.SlotDevice.installIdentity"),
             ("temporary", f"at dev.apksim.SlotDevice:{move}"),
             ("published", "in dev.apksim.SlotDevice.seedDataFiles"),
             ("installed", "in dev.apksim.InstallState.nameRunningProcess"))
    for phase, stop in stops:
        slot = home / "cache/data/dev.apksim.slotprobe.one/interrupted"
        device = slot.with_name("interrupted.device")
        for folder in (slot, device):
            shutil.rmtree(folder)
        env = dict(os.environ, APKSIM_HOME=str(home), APKSIM_NO_DEFAULTS="1", APKSIM_STANDBY="0",
                   APKSIM_STANDBY_REFILL="0", APKSIM_APK_AOT="0", APKSIM_DEVICE_PROFILE="")
        args = [LAUNCH, "--audio", "mute", "--headless", "--no-autofill", "--no-network",
                "--data-slot", slot.name, "--data-file", "files/seed=text:hello", "--jvm",
                "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=127.0.0.1:0", str(APK / "one.apk")]
        with tempfile.TemporaryDirectory(dir=home) as temp:
            log = Path(temp) / "launch"
            trace = Path(temp) / "trace"
            with log.open("w") as output, trace.open("w") as events:
                p = subprocess.Popen(args, env=env, stdout=output, stderr=subprocess.STDOUT)
                try:
                    def port():
                        return re.search(r"Listening for transport dt_socket at address: (\d+)", log.read_text())

                    until(lambda: port() or p.poll() is not None)
                    if not port():
                        raise RuntimeError(log.read_text()[-1000:])
                    with subprocess.Popen([debugger, "-attach", port()[1]], stdin=subprocess.PIPE, text=True,
                                          stdout=events, stderr=subprocess.STDOUT) as db:
                        try:
                            # jdb can print its first prompt before processing VMStart. Wait for
                            # the suspended main thread, otherwise cont races it ("Nothing suspended").
                            until(lambda: "[1]" in trace.read_text() or db.poll() is not None)
                            db.stdin.write(f"stop {stop}\ncont\n")
                            db.stdin.flush()
                            until(lambda: "Breakpoint hit:" in trace.read_text() or db.poll() is not None
                                  or p.poll() is not None)
                            if "Breakpoint hit:" not in trace.read_text():
                                raise RuntimeError(trace.read_text()[-1000:] + log.read_text()[-1000:])
                        finally:
                            p.kill()
                            p.wait(timeout=15)
                            db.stdin.close()
                            db.wait(timeout=15)
                finally:
                    if p.poll() is None:
                        p.kill()
                        p.wait(timeout=15)
        record = device / "android-id.properties"
        committed = phase in ("published", "installed")
        state = (record.exists(), any(device.glob("android-id.properties.*.tmp")),
                 (device / "install-time").exists(), (slot / "files/seed").exists())
        check("SIGKILL " + phase, p.returncode == -9 and state == (committed, phase == "temporary",
              phase == "installed", phase == "installed") and (not committed or
              {"source=signer-v2", "id=" + expected} <= set(record.read_text().splitlines())), state)
        result, _ = run("one", slot.name)
        check("recover " + phase, result["id"] == expected and not list(device.glob("*.tmp")), result["id"])


def migrations(saved):
    # Physical shapes from the two releases: the earlier fork had no install-time file.
    for revision, stamp in (("00add9c6a", False), ("159e6084e", True)):
        for damage in ("intact", "no-settings", "no-device"):
            slot = "upgrade"
            data, device = saved / slot, saved / (slot + ".device")
            for folder in (data, device):
                if folder.exists():
                    shutil.rmtree(folder)
            legacy = hashlib.sha256(("apksim-android-id:" + slot).encode()).hexdigest()[:16]
            app = {"files/user-data.txt": "user data", "shared_prefs/u.xml": '<map><string name="k">v</string></map>'}
            for key, value in app.items():
                (data / key).parent.mkdir(parents=True)
                (data / key).write_text(value)
            if damage != "no-device":
                (device / "sdcard").mkdir(parents=True)
                if stamp:
                    (device / "install-time").write_text("first=1700000000000\nupdate=1700000000000\napk=old\n")
                if damage == "intact":
                    (device / "settings.properties").write_text("secure/android_id=" + legacy + "\n")
            result, _ = run("one", slot)
            check(revision + " " + damage, result["id"] == legacy and
                  all((data / k).read_text() == v for k, v in app.items()), result["id"])


def verify():
    launch_records()
    run("one", "multiprocess", reader=True, extra=("--processes", "declared", "--data-file", "files/seed=text:initial"))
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
    device = saved / "old.device"
    (device / "settings.properties").unlink()
    recovered, _ = run("one", "old")
    check("recover signer record", recovered["id"] == fresh["id"], recovered["id"])
    migrations(saved)
    reference, _ = run("one", "interrupted")
    interrupted(reference["id"])
    clock = device / "boot.properties"
    clock.write_bytes(b"\xff\xfe\x00\x81elapsed=5\n")
    repaired, _ = run("one", "old")
    check("malformed clock", int(repaired["start"]) >= last and "elapsed=" in clock.read_text(), repaired["start"])
    near = (2**63 - 1) // 2_000_000 - 1
    clock.write_text(f"elapsed={near}\nhost={near}\n")
    _, prior = run("one", "old")
    next_run, _ = run("one", "old")
    check("clock bound", int(next_run["start"]) >= prior, (prior, next_run["start"]))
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
        check(f"{name} grant={granted}", result["ids"].split(",") == expect + ["denied", "null", "null"], result["ids"])
    # The identifier rule follows the APK's target with the compat table off too, before a Context exists as well.
    for name, granted in (("legacy", True), ("legacy", False), ("one", True)):
        result, _ = run(name, grant=granted, extra=("--phone", "phoneType=cdma", "--jvm", "-Dapksim.compatTable=false"))
        legacy = name == "legacy" and granted
        expect = ["null"] * 6 + ["unknown"] if legacy else ["denied"] * 7
        check(f"{name} grant={granted} compatTable=false",
              result["ids"].split(",") == expect + ["denied", "null", "null"] and
              result["early"] == ("unknown" if legacy else "denied"), (result["ids"], result["early"]))


with tempfile.TemporaryDirectory(prefix="slot-probe-", dir=os.environ.get("APKSIM_HOME")) as d:
    home = Path(d)
    verify()
if FAILED:
    sys.exit("Failed: " + ", ".join(FAILED))
