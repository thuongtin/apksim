#!/usr/bin/env python3
"""Checks the instances that run in the Android SDK's emulator (scripts/android_emulator.py, docs/instances.md) with
stand-ins for the emulator and adb: no Android SDK, on any system (CI's quick checks). What it cannot say is whether
Google's emulator does what the stand-in does; docs/internals/manager.md "Android emulator instances" has what was
checked with the real one.

  android-emulator-check.py
"""
import concurrent.futures
import fcntl
import importlib.util
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import zipfile

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import android_emulator as ae  # noqa: E402

spec = importlib.util.spec_from_file_location("instance_check", ROOT / "scripts/instance-check.py")
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
check, until = base.check, base.until

# Both know one folder, devices/, with a file for each port that says who is behind it, as adb's server knows it. The
# "disk" is the layer over Android's /data in the AVD's folder, made at the first start with the others of ae.DATA, so a
# backup takes it along.
EMULATOR = '''#!/usr/bin/env python3
import json, os, signal, socket, sys, time
from pathlib import Path
at, avd, port = Path(__file__).resolve().parents[2] / "devices", sys.argv[2], int(sys.argv[4])
if (at / "no-room").exists():
    print("INFO         | starting")
    print("FATAL        | Not enough space to create userdata partition.")
    sys.exit(1)
home = Path(os.environ["ANDROID_AVD_HOME"])
assert (home / f"{avd}.ini").is_file() and "ANDROID_SDK_ROOT" in os.environ
disks = [home / f"{avd}.avd" / f"{name}{end}" for name in ("encryptionkey.img", "userdata-qemu.img") for end in ("", ".qcow2")]
for made in disks:
    if not made.exists():
        made.write_bytes((b"QFI\\xfb" if made.suffix == ".qcow2" else b"") + b"{}")
signal.signal(signal.SIGTERM, lambda *_: None if (at / "hangs").exists() else sys.exit(0))
held = [socket.create_server(("127.0.0.1", n)) for n in (port, port + 1, port + 3000)]
(at / f"{port}.json").write_text(json.dumps({"avd": avd, "pid": os.getpid(), "disk": str(disks[-1]), "args": sys.argv[1:]}))
while not (at / f"{port}.off").exists():
    time.sleep(0.05)
(at / f"{port}.off").unlink()
'''
ADB = '''#!/usr/bin/env python3
import json, os, shlex, sys
from pathlib import Path
at, words = Path(__file__).resolve().parents[2] / "devices", sys.argv[1:]
with open(at / "adb.log", "a") as f:
    f.write(json.dumps(words) + "\\n")
if words[0] != "-s":
    sys.exit("which device?")
port, do = words[1].removeprefix("emulator-"), words[2:]
if do[0] != "emu" and (at / "server-forgot").exists():
    sys.exit("device not found")
try:
    d = json.loads((at / f"{port}.json").read_text())
    os.kill(d["pid"], 0)
except (OSError, ValueError):
    sys.exit("device not found")
disk = Path(d["disk"])
held = json.loads(disk.read_bytes()[4:]) if disk.exists() else {}
card = at / "phone"
said = do[1] if do[0] == "shell" and len(do) == 2 else ""
if do[0] == "push":
    (card / do[2].lstrip("/")).write_bytes(Path(do[1]).read_bytes())
elif said.startswith("mkdir -p "):
    folder = card / shlex.split(said)[2].lstrip("/")
    folder.mkdir(parents=True, exist_ok=True)
    print(*os.listdir(folder), sep="\\n")
elif said.startswith("mv -n "):
    part, to = (card / w.rstrip(";").lstrip("/") for w in shlex.split(said)[2:4])
    try:
        print("taken") if to.exists() else part.rename(to)
    except OSError:  # a name too long, and not one that is there
        print("stuck")
elif said.startswith("rm -f "):
    (card / shlex.split(said)[2].lstrip("/")).unlink(missing_ok=True)
elif do == ["emu", "avd", "name"]:
    other = at / f"{port}.name"
    print(other.read_text() if other.exists() else d["avd"], "OK", sep="\\n")
elif do == ["emu", "kill"] or do == ["shell", "reboot", "-p"]:
    if do[0] == "emu" or not (at / "no-power-button").exists():
        (at / f"{port}.off").write_text("")
elif do[:2] == ["shell", "getprop"]:
    print("" if (at / "booting").exists() else 1)
elif do[:3] == ["shell", "pm", "path"]:
    if do[3] not in held:
        sys.exit(1)
    print("package:/data/app/base.apk")
elif do[0].startswith("install"):
    if (at / "closed-now").exists():
        (at / f"{port}.off").write_text("")
        sys.exit(f"adb: device '{words[1]}' not found")
    if (at / "no-install").exists():
        sys.exit("adb: failed to install /a path/app.apk: Failure [" + (at / "no-install").read_text() + "]")
    held["p.app"] = held.get("p.app", 0) + 1
    disk.write_bytes(b"QFI\\xfb" + json.dumps(held).encode())
elif "query-activities" in do:
    print("2 activities found:", "  Activity #0:", "    p.app/.Main", "  Activity #1:", "    p.app/leaks.Main", sep="\\n")
elif "resolve-activity" in do:
    print("priority=0", "p.home/.Home" if "android.intent.category.HOME" in do else "android/.ResolverActivity", sep="\\n")
elif do[1] == "pidof":
    print(d["pid"])
elif do[2:] == ["window", "displays"]:
    print("  mCurrentFocus=Window{1 u0 " + ("Application Error: p.app}" if (at / "app-stops").exists() else "p.app/p.app.Main}"))
elif "dumpsys" in do:
    print("  topResumedActivity=ActivityRecord{1 u0 " + ("p.home/.Home" if (at / "stays-home").exists() else "p.app/.Main") + " t8}")
'''


class Sdk:
    def __init__(self, tmp):
        self.at, self.devices = tmp / "an sdk", tmp / "devices"
        self.devices.mkdir()
        for path, text in (("emulator/emulator", EMULATOR), ("platform-tools/adb", ADB)):
            f = self.at / path
            f.parent.mkdir(parents=True)
            f.write_text(text)
            f.chmod(0o755)
        self.image = self.at / ae.IMAGE
        self.image.mkdir(parents=True)
        for f in ("system.img", "kernel-ranchu"):
            (self.image / f).write_text("")
        # What stands for adb's server: it knows every emulator until `server-forgot` is there, and again once told.
        self.server, self.told = socket.create_server(("127.0.0.1", 0)), []
        threading.Thread(target=self.serve, daemon=True).start()

    def serve(self):
        while True:
            with self.server.accept()[0] as s:
                words = s.recv(int(s.recv(4), 16)).decode()
                if words.startswith("host:emulator:"):
                    self.told.append(words)
                    (self.devices / "server-forgot").unlink(missing_ok=True)
                else:
                    s.sendall(b"FAIL" if (self.devices / "server-forgot").exists() else b"OKAY")

    def said(self):
        try:
            return [json.loads(l) for l in (self.devices / "adb.log").read_text().splitlines()]
        except FileNotFoundError:
            return []

    def device(self, port):
        return json.loads((self.devices / f"{port}.json").read_text())


def alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False


def fill(layer, text):
    """What the stand-in keeps in the layer over /data, after the four bytes that every qcow2 file begins with."""
    layer.write_bytes(b"QFI\xfb" + text.encode())


def held_in(layer):
    return layer.read_bytes()[4:].decode()


def tree(folder):
    return sorted(str(p.relative_to(folder)) for p in folder.rglob("*"))


def main():
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(os.path.realpath(tmp))
        sdk, strangers = Sdk(tmp), []
        try:
            stand_in(tmp, sdk, strangers)
        finally:
            for f in sdk.devices.glob("*.json"):  # the stand-ins of checks that failed
                pid = json.loads(f.read_text())["pid"]
                if str(sdk.at) in ae.command_line(pid):
                    os.kill(pid, signal.SIGKILL)
            for p in strangers:
                p.kill()
                p.wait()
            time.sleep(0.5)
    print(f"{len(base.FAILED)} failed" if base.FAILED else "Android emulator instances: ok")
    return 1 if base.FAILED else 0


def stand_in(tmp, sdk, strangers):
    state = tmp / "một \"state\" folder"
    state.mkdir()
    apk, home = str(tmp / "app.apk"), state / "instances"
    with zipfile.ZipFile(apk, "w") as z:
        z.writestr("AndroidManifest.xml", base.manifest("p.app"))
    env = {k: v for k, v in os.environ.items() if not k.startswith(("APKSIM_", "ANDROID_"))}
    env.update(APKSIM_HOME=str(state), ANDROID_HOME=str(sdk.at), HOME=str(tmp),
               ANDROID_ADB_SERVER_PORT=str(sdk.server.getsockname()[1]))
    t = base.Tool([sys.executable, "-B", str(ROOT / "scripts/instance.py"), "--apksim", "/usr/bin/false"], env)
    # The same with a line of Python first: a shorter time, or a wider gap for two commands to meet in.
    changed = lambda line: base.Tool([sys.executable, "-B", "-c", "import sys, time; sys.path.insert(0, sys.argv.pop(1)); "
                                      f"import android_emulator as ae, instance; {line}; sys.exit(instance.main(sys.argv[1:]))",
                                      str(ROOT / "scripts"), "--apksim", "/usr/bin/false"], env)
    new = lambda **k: t.create({"apk": apk, "kind": "emulator", **k})[0]["id"]

    def told(*args, by=t):
        r = by.run(*args, "--json")
        try:
            return json.loads(r.stdout)[0]
        except (ValueError, LookupError):
            return {"ok": None, "error": r.stdout + r.stderr}

    def refused(what, args, *words, code=None):
        a = told(*args)
        check(what, a["ok"] is False and all(w in a["error"] for w in words) and a.get("code") == code, a)

    def opened(iid):
        check(f"{iid} opens", told("start", iid)["ok"] is True and until(lambda: t.state(iid) == "running", 30), t.row(iid))
        return t.row(iid)

    # Create, and what a Mac without the SDK is told.
    for given, words in (({"device": "tablet"}, "galaxy-a56"), ({"locale": "de-DE"}, "language"), ({"adb": False}, "adb"), ({"kind": "vm"}, "unknown kind")):
        e = t.create({"apk": apk, "kind": "emulator", **given})
        check(f"create refuses {given}", isinstance(e, str) and words in e and "Traceback" not in e, e)
    (sdk.image / "system.img").rename(sdk.image / "x")
    r = t.run("create", "--json", given=json.dumps({"apk": apk, "kind": "emulator"}))
    check("an SDK without the image: which one is said, with a code", r.returncode == 1 and json.loads(r.stdout)["code"] == "no-image" and ae.PACKAGE in r.stderr, r)
    (sdk.image / "x").rename(sdk.image / "system.img")
    bare = base.Tool(t.cmd, {**env, "ANDROID_HOME": str(tmp / "none")})
    r = bare.run("create", "--json", given=json.dumps({"apk": apk, "kind": "emulator"}))
    check("no SDK at all: said, with a code", r.returncode == 1 and json.loads(r.stdout)["code"] == "no-sdk", r)
    check("nothing was made by those", not home.exists() or not os.listdir(home), home)

    a, b, c = new(name="one  phone"), new(), new()
    row = t.row(a)
    check("an Android emulator's row", row["kind"] == "emulator" and row["state"] == "stopped" and row["device"] == "galaxy-a56"
          and row["identity"]["serial"] is None and row["adbSerial"] is None and row["backup"] is None, row)
    config = (home / a / "avd" / f"apksim_{a}.avd/config.ini").read_text()
    check("the display is a Galaxy A56's, and nothing says it is one", "hw.lcd.width=1080\n" in config
          and "hw.lcd.height=2340\n" in config and "hw.lcd.density=450\n" in config and "hw.device" not in config, config)
    plain = t.create({"apk": apk})[0]
    saved = json.loads((home / plain["id"] / "instance.json").read_text())
    check("the other kind is saved and shown as before", "kind" not in saved and not {"kind", "stage", "windowed"} & set(plain)
          and saved["identity"]["serial"] and "kind" in json.loads((home / a / "instance.json").read_text()), saved)
    refused("the other kind has a backup of its own, of its data", ("backup", plain["id"]), "never opened")
    p = new(proxy={"scheme": "socks5", "host": "h", "port": 1})
    refused("one with a proxy is not opened", ("start", p), "proxy")
    r = base.Tool(t.cmd, {**env, "APKSIM_BROWSER_PROXY": "http://proxy.example:8080"}).run("start", a)
    check("the shell's browser proxy, which Android would not use: not opened", r.returncode == 1 and "does not reach an Android emulator" in r.stderr
          and "proxy.example" not in r.stderr and t.state(a) == "stopped", r)
    check("nothing was asked of adb so far", sdk.said() == [], sdk.said())
    clip = tmp / "một video.mp4"
    clip.write_bytes(b"clip")
    r = t.run("push", a, str(clip))
    check("push: the emulator has to be on", r.returncode == 1 and "open the Android emulator first" in r.stderr, r)

    # Ports: not one that is listened on, nor one another emulator was given.
    free = [n for n in ae.PORTS if ae.free(n)]
    listening = socket.create_server(("127.0.0.1", free[0] + 1))
    strangers.append(subprocess.Popen([str(sdk.at / "emulator/emulator"), "-avd", "mine", "-port", str(free[1])],
                                      env={**env, "ANDROID_AVD_HOME": "/nonexistent"}, stderr=subprocess.DEVNULL))
    other = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(120)", "-avd", "theirs", "-port", str(free[2])])
    strangers.append(other)
    ra = opened(a)
    port = int(ra["adbSerial"].removeprefix("emulator-"))
    check("the port is free, nobody's, and not an ordinary instance's", port in ae.PORTS and port not in (free[0], free[2]) and port > 5585, (port, free[:4]))
    listening.close()
    args = sdk.device(port)["args"]
    check("without the shared netsimd, and cold", all(f"-feature {f}" in " ".join(args) for f in ("-WiFiPacketStream", "-BluetoothEmulation", "-Uwb")) and "-no-snapshot" in args, args)
    check("a window, unless it is told not to", "-no-window" not in args and ra["windowed"] is True, args)
    check("its PID is the emulator's own", ra["pid"] == sdk.device(port)["pid"], ra)
    refused("open already", ("start", a), "already open")
    for want in ("một video.mp4", "một video (1).mp4"):
        r = t.run("push", "--json", a, str(clip))
        rows = json.loads(r.stdout or "[]")
        check(f"push: adb copies it to Movies as {want}", r.returncode == 0 and rows[0]["to"] == "/sdcard/Movies/" + want
              and (sdk.devices / "phone/sdcard/Movies" / want).read_bytes() == b"clip", rows or r.stderr)
    long = clip.with_name("x" * 251 + ".mp4")  # no room left for a number
    long.write_bytes(b"clip")
    first, second = t.run("push", a, str(long)), t.run("push", a, str(long))
    check("push: a name with no room for a number ends in an error, not a loop",
          first.returncode == 0 and second.returncode == 1 and "could not name it" in second.stderr, (first, second))
    check("push: nothing half-made is left in it", not list((sdk.devices / "phone").rglob(".*")), tree(sdk.devices / "phone"))

    # Two at a time.
    check("a second one, without a window", told("start", b, "--headless")["ok"] and until(lambda: t.state(b) == "running", 30), t.row(b))
    rb = t.row(b)
    check("with a serial of its own", rb["adbSerial"] != ra["adbSerial"] and rb["windowed"] is False, rb)
    refused("no third", ("start", c), a, b, "stop one first", code="limit")
    for what in ("backup", "restore", "delete"):
        refused(f"{what} while it is open", (what, a, *(["--yes"] if what != "backup" else [])), "stop it first", code=None if what == "delete" else "open")
    check("adb's server knew them", sdk.told == [], sdk.told)
    (sdk.devices / "server-forgot").write_text("")
    was, began = len(sdk.said()), time.monotonic()
    check("one stops", told("stop", a)["ok"] is True and time.monotonic() < began + 15 and t.state(a) == "stopped" and not alive(ra["pid"]), t.row(a))
    check("adb's server, restarted meanwhile, was told of it", sdk.told == [f"host:emulator:{port + 1}"], sdk.told)
    check("and the other goes on", t.state(b) == "running" and t.row(b)["pid"] == rb["pid"] and alive(rb["pid"]))
    check("Android was turned off, and only that one", ["-s", ra["adbSerial"], "shell", "reboot", "-p"] in sdk.said()[was:]
          and all(w[1] == ra["adbSerial"] for w in sdk.said()[was:]), sdk.said()[was:])

    # Backup and restore.
    disk = home / a / "avd" / f"apksim_{a}.avd/userdata-qemu.img.qcow2"
    refused("no backup yet", ("restore", a, "--yes"), "no backup", code="no-backup")
    fill(disk, '{"p.app": 1, "data": "old"}')
    check("backup", told("backup", a)["ok"] is True and t.row(a)["backup"] and t.state(a) == "stopped", t.row(a))
    fill(disk, '{"p.app": 1, "data": "new"}')
    check("restore wants --yes", t.run("restore", a).returncode == 2 and "new" in held_in(disk))
    check("restore", told("restore", a, "--yes")["ok"] is True and "old" in held_in(disk) and t.row(a)["backup"], held_in(disk))
    # Ctrl-C as `stage` has just been written: the signal arrives before anything else is done.
    cancelled = changed("import os, signal, pathlib; write = pathlib.Path.write_text; "
                        "pathlib.Path.write_text = lambda p, *a: (write(p, *a), p.name == 'stage' and os.kill(os.getpid(), signal.SIGINT))[0]")
    for args in (("backup", a), ("restore", a, "--yes")):
        r = cancelled.run(*args)
        left = [n for n in ("stage", "avd.new", "backup.new") if os.path.lexists(home / a / n)]
        check(f"a cancel as `{args[0]}` writes its stage leaves nothing of it", r.returncode == 130 and left == [], (r.returncode, r.stderr, left))
    # What cannot be a backup, or a device, does not take the place of one.
    device, kept, whole = disk.parent, home / a / "backup/avd" / f"apksim_{a}.avd", tmp / "whole"
    under, key = "userdata-qemu.img", "encryptionkey.img"
    for part in ("avd", "backup"):
        shutil.copytree(home / a / part, whole / part)

    def put_back():
        for part in ("avd", "backup"):
            shutil.rmtree(home / a / part)
            shutil.copytree(whole / part, home / a / part)
        fill(disk, '{"p.app": 1, "data": "new"}')

    def gone(f): f.unlink()
    def empty(f): f.write_text("")
    def zeros(f): f.write_bytes(bytes(4096))  # as a crash of the Mac can leave a file
    def shut(f): f.chmod(0)
    damaged = ("is missing or damaged", "its backup stays as it is", "restore it")
    lacks = ("lacks a data disk that its backup has", "the backup stays as it is", "restore it")
    for name, hurt, backup_says, restore_says in (
            ("config.ini", gone, damaged, ("its backup is damaged", "the virtual device stays as it is")),
            ("config.ini", empty, damaged, ("its backup is damaged",)),
            ("config.ini", zeros, damaged, ("its backup is damaged",)),
            ("config.ini", shut, damaged, ("its backup is damaged",)),
            (disk.name, shut, ("not copied",), ("not copied",)),
            (disk.name, empty, damaged, ("its backup is damaged",)),
            (disk.name, zeros, damaged, ("its backup is damaged",)),
            (f"{key}.qcow2", zeros, damaged, ("its backup is damaged",)),
            (under, empty, damaged, ("its backup is damaged",)),
            (key, empty, damaged, ("its backup is damaged",)),
            (under, gone, damaged, ("its backup is damaged",)),  # the layer is of no use without it
            (disk.name, gone, lacks, ("lacks a data disk that the virtual device has", "the virtual device stays as it is")),
            (key, gone, lacks, ("lacks a data disk",)),
            (f"{key}.qcow2", gone, lacks, ("lacks a data disk",))):
        if hurt is shut and not os.geteuid():
            continue  # root reads it
        for args, at, words in ((("backup", a), device, backup_says), (("restore", a, "--yes"), kept, restore_says)):
            what = f"{args[0]}: {name} {hurt.__name__}"
            put_back()
            hurt(at / name)
            was = tree(home / a)
            refused(what, args, *words)
            now = tree(home / a)
            other = kept if at == device else device
            check(f"{what}: both are as they were, with nothing beside them", now == was
                  and ("old" if other == kept else "new") in held_in(other / disk.name), (was, now))
            if (at / name).exists():
                (at / name).chmod(0o600)
    for hurt in (gone, empty):  # a device that lost its data is what a backup is for
        put_back()
        hurt(disk)
        check(f"a device with its data disk {hurt.__name__} takes its backup", told("restore", a, "--yes")["ok"] is True and "old" in held_in(disk), tree(home / a))
    # `start` would have the emulator make a lost disk again, empty, and the next backup would be of that.
    for name, hurt in (("config.ini", gone), (disk.name, gone), (disk.name, empty), (disk.name, zeros), (under, gone),
                       (key, gone), (f"{key}.qcow2", gone)):
        put_back()
        hurt(device / name)
        was = tree(home / a)
        refused(f"start: {name} {hurt.__name__}: the backup is what to open", ("start", a), "is missing or damaged: restore its backup")
        check(f"start: {name} {hurt.__name__}: nothing is made in its place", tree(home / a) == was and "old" in held_in(kept / disk.name), (was, tree(home / a)))
        told("stop", a, "--force")
    check("and then it can be restored", told("restore", a, "--yes")["ok"] is True and "old" in held_in(disk), tree(home / a))

    def cut_to(at, *left):
        """What a first start that was cut has made by then: the layers come last."""
        for name in ae.DATA:
            (at / name).unlink(missing_ok=True)
        for name in left:
            (at / name).write_text("{}")

    for what, in_backup, in_device in (("not opened yet", (), ()), ("opened since its backup", (), None),
                                       ("whose first start was cut", (), (under,)), ("whose first start was cut as it was backed up too", (under,), (under, key))):
        put_back()
        cut_to(kept, *in_backup)
        if in_device is not None:
            cut_to(device, *in_device)
            if in_device:
                empty(device / in_device[-1])
        check(f"start: one {what} opens", told("start", a)["ok"] is True, tree(home / a))
        told("stop", a, "--force")
    # Where the backup cannot be put back, no refusal says to do that and nothing else.
    for hurt_backup in (lambda: empty(kept / key), lambda: gone(kept / f"{key}.qcow2")):
        put_back()
        empty(disk)
        hurt_backup()
        refused("start: the device and its backup are damaged", ("start", a), "is missing or damaged", "its backup cannot be put back", "create a new instance")
        told("stop", a, "--force")
    for left in ((), (under, key)):
        put_back()
        cut_to(kept, *left)
        refused(f"restore: a backup from before the first start, with {len(left)} disks", ("restore", a, "--yes"), "has no data", "the virtual device stays as it is", "create a new instance")
        check("the device keeps its data", "new" in held_in(disk), tree(home / a))
    gone(device / "config.ini")
    refused("start: only such a backup is there", ("start", a), "its backup cannot be put back", "create a new instance")
    put_back()
    told("restore", a, "--yes")
    check("one that was never opened has no disks yet", not list((home / c / "avd").rglob("*.img*")), tree(home / c))
    check("and is backed up, twice, and put back", all(told(*args)["ok"] is True for args in (("backup", c), ("backup", c), ("restore", c, "--yes"))), tree(home / c))
    shutil.rmtree(home / c / "backup")
    os.rename(home / a / "avd", home / a / "avd.old")  # as an exchange cut short leaves them
    (home / a / "avd.new").mkdir()
    again = opened(a)
    check("a restore that was cut short is taken back", "old" in held_in(disk) and not (home / a / "avd.new").exists(), tree(home / a))
    check("the port of last time, so the serial stays", again["adbSerial"] == ra["adbSerial"], (again, ra))
    check("the app is not installed over itself", json.loads(held_in(disk))["p.app"] == 1, held_in(disk))
    shutil.copytree(home / a / "backup", home / c / "backup")
    refused("another instance's backup is not taken", ("restore", c, "--yes"), "no backup", code="no-backup")

    # What answers on the port must be this instance's, and the process too.
    told("stop", b)
    named = sdk.devices / f"{port}.name"
    named.write_text("somebody_else")
    refused("another emulator behind the port: it is not stopped", ("stop", a), "another emulator")
    check("and still runs", alive(again["pid"]) and t.state(a) == "running", t.row(a))
    named.unlink()
    pid = home / a / "emulator.pid"
    for what, words in (("a PID that is another program's by now", [sys.executable, "-c", "import time; time.sleep(120)"]),
                        ("another AVD's emulator", [str(sdk.at / "emulator/emulator"), "-avd", "apksim_i0000000000", "-port", str(port)]),
                        ("an emulator on another port", ["/bin/sh", "-c", "sleep 120; :", "emulator", "-avd", f"apksim_{a}", "-port", "5600"])):
        x = subprocess.Popen(words, env={**env, "ANDROID_AVD_HOME": "/nonexistent"}, stderr=subprocess.DEVNULL)
        if "AVD" in what:
            x = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(120)", *words[1:]])
        strangers.append(x)
        pid.write_text(str(x.pid))
        check(f"{what}: not taken for the instance's", t.row(a)["pid"] is None, t.row(a))
        r = told("stop", a, "--wait", "0.5", "--force")
        check(f"{what}: not signalled", r["ok"] is False and "not stopped" in r["error"] and x.poll() is None and alive(again["pid"]), r)
        x.kill()
        x.wait()
    pid.write_text(str(again["pid"]))

    # Its supervisor killed: the emulator is found again, and closed.
    os.kill(int((home / a / "wrapper").read_text()), signal.SIGKILL)
    check("without its supervisor it is still seen", until(lambda: t.row(a)["pid"] == again["pid"], 5) and t.state(a) == "running", t.row(a))
    refused("and not opened twice", ("start", a), "in use")
    refused("nor deleted", ("delete", a, "--yes"), "stop it first")
    (sdk.devices / "no-power-button").write_text("")
    was = len(sdk.said())
    check("Android does not turn off: a short wait does not cut it", told("stop", a, "--wait", "4")["ok"] is False and alive(again["pid"])
          and ["-s", again["adbSerial"], "emu", "kill"] not in sdk.said()[was:], sdk.said()[was:])
    check("after the time it is given, the emulator's own command closes it",
          told("stop", a, "--wait", "15", by=changed("ae.CUT_SECONDS = 2"))["ok"] is True and not alive(again["pid"]), t.row(a))
    (sdk.devices / "no-power-button").unlink()

    # Launches that fail.
    (sdk.devices / "no-room").write_text("")
    told("start", b)
    check("the emulator's own reason is passed on", until(lambda: t.state(b) == "failed", 10) and "Not enough space" in t.row(b)["exit"]["reason"], t.row(b))
    (sdk.devices / "no-room").unlink()
    held = home / b / "avd" / f"apksim_{b}.avd/userdata-qemu.img.qcow2"
    before, was = held_in(held), len(sdk.said())
    with zipfile.ZipFile(tmp / "newer.apk", "w") as z:
        z.writestr("AndroidManifest.xml", base.manifest("p.app"))
        z.writestr("version", "2")
    r = t.run("set", b, "--apk", str(tmp / "newer.apk"))  # another build of it, over the app that is in there
    check("the instance gets another build of its app", r.returncode == 0 and Path(t.row(b)["app"]["apk"]).name == "newer.apk"
          and t.row(b)["app"]["file"] == "newer.apk", r.stderr)
    signed = "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package p.app signatures do not match"
    (sdk.devices / "no-install").write_text(signed)
    told("start", b)
    check("Android does not take the APK: it stays on, and why is said", until(lambda: t.row(b)["stage"] == "refused", 20)
          and t.state(b) == "running" and signed in t.row(b)["refusal"] and "another key" in t.row(b)["refusal"]
          and "/a path" not in t.row(b)["refusal"] and signed in t.run("list", b).stdout, t.row(b))
    (tmp / "x/avd").mkdir(parents=True)  # the other reasons, without a start for each
    for reason, words in (("INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected", "newer version"),
                          ("INSTALL_FAILED_TEST_ONLY: installPackageLI", "testOnly"), ("INSTALL_FAILED_NO_MATCHING_ABIS", "app: INST")):
        (sdk.devices / "no-install").write_text(reason)
        try:
            why = ae.install(tmp / "x", sdk.at, int(t.row(b)["adbSerial"].removeprefix("emulator-")), "p.app", apk)
        except ae.NotInstalled as e:
            why = str(e)
        check(f"{reason.partition(':')[0]} is explained", why and reason in why and words in why and not (tmp / "x/avd/installed").exists(), why)
    check("it is stopped as others are, by turning Android off", told("stop", b)["ok"] is True and t.state(b) == "stopped"
          and t.row(b)["refusal"] is None and ["shell", "reboot", "-p"] in [w[2:] for w in sdk.said()[was:]], t.row(b))
    said = sdk.said()[was:]
    check("the app and its data were left alone, and the app was not opened", held_in(held) == before
          and not [w for w in said if {"uninstall", "clear", "start"} & set(w)], said)
    (sdk.devices / "no-install").unlink()
    fill(held, "{}")  # its person uninstalled the app
    (sdk.devices / "closed-now").write_text("")
    told("start", b)
    check("its window is closed as the app is installed: stopped, not refused", until(lambda: t.state(b) == "stopped", 20)
          and "did not install" not in (home / b / "log").read_text(), t.row(b))
    (sdk.devices / "closed-now").unlink()
    opened(b)
    check("the next start installs it", json.loads(held_in(held)) == {"p.app": 1}, held_in(held))

    # One from before apksim kept copies: the same APK from its new place is no other build.
    told("stop", b)
    base.as_before(home, b, str(tmp / "before.apk"))
    note = home / b / "avd/installed"
    note.write_text(ae.fingerprint(str(tmp / "before.apk")))
    was = len(sdk.said())
    opened(b)
    check("an instance from before gets a copy, and nothing is installed for that", t.row(b)["kept"] is True
          and note.read_text() == ae.fingerprint(t.row(b)["app"]["apk"])
          and not [w for w in sdk.said()[was:] if any(x.startswith("install") for x in w)], sdk.said()[was:])

    # While its APK is copied it is as closed as before, and a start that copies is opening.
    told("stop", b)
    versions = iter(range(30, 40))

    def build():
        path = tmp / f"slow{(v := next(versions))}.apk"
        with zipfile.ZipFile(path, "w") as z:
            z.writestr("AndroidManifest.xml", base.manifest("p.app"))
            z.writestr("version", str(v))
        return str(path)

    slow = base.Slow(t, tmp, env, "set", b, "--apk", build())
    check("set --apk: closed while it copies", t.state(b) == "stopped" and t.row(b)["stage"] is None, t.row(b))
    refused("a start waits for the copying", ("start", b), "its APK is being copied", code="copying")
    refused("so does a backup", ("backup", b), "its APK is being copied", code="copying")
    refused("and a delete", ("delete", b, "--yes"), "its APK is being copied", code="copying")
    began = time.monotonic()
    check("a stop has nothing to do", told("stop", b)["ok"] is True and time.monotonic() < began + 5, t.row(b))
    check("then it has the other APK", slow.go()[0] == 0 and t.state(b) == "stopped", t.row(b))
    slow = base.Slow(t, tmp, env, "set", b, "--apk", build())
    slow.kill()
    check("kill -9 of the copying: closed", t.state(b) == "stopped", t.row(b))
    base.as_before(home, b, build())
    (home / b / "exit").write_text("0")
    (home / b / "stopping").write_text("inf")
    slow = base.Slow(t, tmp, env, "start", b)
    check("a start that copies is opening, and says what it does", (t.state(b), t.row(b)["stage"]) == ("opening", "copying"), t.row(b))
    check("and not when the last launch had its first frame", t.row(b)["firstFrameMs"] is None, t.row(b))
    stop = subprocess.Popen([*t.cmd, "stop", b, "--json"], env=env, stdout=subprocess.PIPE, text=True)
    check("a stop meanwhile is seen", until(lambda: t.state(b) == "stopping", 10), t.row(b))
    code, said = slow.go()
    said += stop.communicate(timeout=90)[0]
    check("and it does not open", code == 0 and stop.returncode == 0 and t.state(b) == "stopped" and t.row(b)["pid"] is None, said)

    # The same when the copy is made and the start waits for that of another, which holds the lock on all of them.
    base.as_before(home, b, build())
    slow, every = base.Slow(t, tmp, env, "start", b), os.open(home, os.O_RDONLY)
    try:
        fcntl.flock(every, fcntl.LOCK_EX)
        slow.may_go.write_text("")
        check("its copy is made", until(lambda: t.row(b)["kept"], 10), t.row(b))
        time.sleep(0.5)
        check("a start that has copied and waits for its turn is opening still", t.state(b) == "opening", t.row(b))
        stop = subprocess.Popen([*t.cmd, "stop", b, "--json"], env=env, stdout=subprocess.PIPE, text=True)
        check("a stop is seen then too", until(lambda: t.state(b) == "stopping", 10), t.row(b))
    finally:
        os.close(every)
    code, said = slow.go()
    said += stop.communicate(timeout=90)[0]
    check("and it does not open either", code == 0 and stop.returncode == 0 and t.state(b) == "stopped"
          and (t.row(b)["pid"], t.row(b)["stage"]) == (None, None), said)
    opened(b)

    # Two at the same moment, when there is room for one. Each waits before and after it counts the open ones: without
    # the lock over both, each would count the other, and neither would open.
    slow = changed("look = ae.open_ones; ae.open_ones = lambda *x: (time.sleep(1), look(*x), time.sleep(1))[1]")
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        both = list(pool.map(lambda i: told("start", i, by=slow), (a, c)))
    check("of two started at once beside an open one, one opens", sorted((x["ok"], x.get("code")) for x in both)
          == [(False, "limit"), (True, None)], both)
    one = both[0]["id"] if both[0]["ok"] else both[1]["id"]
    check("the one that was let in", until(lambda: t.state(one) == "running", 30), t.row(one))

    # One that does not end by any request.
    for f in ("no-power-button", "hangs"):
        (sdk.devices / f).write_text("")
    pid, others = t.row(one)["pid"], t.row(b)["pid"]
    check("an emulator that hangs: still open after a plain stop", told("stop", one, "--wait", "1")["ok"] is False and alive(pid), t.row(one))
    check("--force ends it, and no other", told("stop", one, "--wait", "1", "--force")["ok"] is True and not alive(pid)
          and t.state(one) == "stopped" and alive(others) and t.state(b) == "running", t.row(one))
    for f in ("no-power-button", "hangs"):
        (sdk.devices / f).unlink()
    told("stop", b)
    (sdk.devices / "app-stops").write_text("")
    told("start", b)
    check("an app that stops at its start: Android is on, and it is not said to be open", until(lambda: t.state(b) == "running", 30)
          and t.row(b)["stage"] == "unopened" and t.row(b)["firstFrameMs"] is None, t.row(b))
    check("and it can be stopped", told("stop", b)["ok"] is True and t.state(b) == "stopped" and t.row(b)["stage"] is None, t.row(b))
    (sdk.devices / "app-stops").unlink()
    (sdk.devices / "stays-home").write_text("")
    told("start", b)
    check("while the app is being opened", until(lambda: t.row(b)["stage"] == "starting", 10), t.row(b))
    (sdk.devices / f"{t.row(b)['adbSerial'].removeprefix('emulator-')}.off").write_text("")
    check("its window is closed: stopped soon, and no failure", until(lambda: t.state(b) == "stopped", 10), t.row(b))
    (sdk.devices / "stays-home").unlink()
    (sdk.devices / "booting").write_text("")
    told("start", b)
    check("before Android is up: opening, and what it does", until(lambda: t.row(b)["pid"], 5) and t.state(b) == "opening" and t.row(b)["stage"] == "booting", t.row(b))
    check("stopped meanwhile: no failure", told("stop", b)["ok"] is True and t.state(b) == "stopped", t.row(b))
    (sdk.devices / "booting").unlink()

    # Delete.
    was, kept = tree(sdk.at), tree(home / b)
    x = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(120)", "-avd", f"apksim_{a}"])
    strangers.append(x)
    time.sleep(0.3)
    refused("its virtual device in use by somebody else: not deleted", ("delete", a, "--yes"), str(x.pid))
    x.kill()
    x.wait()
    check("delete", told("delete", a, "--yes")["ok"] is True and not (home / a).exists(), tree(home))
    check("only that one went", tree(sdk.at) == was and tree(home / b) == kept and {r["id"] for r in t.rows()} == {b, c, p, plain["id"]}, t.rows())
    said = sdk.said()
    check("every word to adb named one serial, and none was for the server", all(w[0] == "-s" and w[2] in ("shell", "emu", "install", "install-multiple", "push") for w in said), said)


if __name__ == "__main__":
    sys.exit(main())
