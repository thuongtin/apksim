#!/usr/bin/env python3
"""Checks `apksim instance` (scripts/instance.py, docs/instances.md).

  instance-check.py                    with a stand-in for the launcher: no JVM, on any system (CI's quick checks)
  instance-check.py --real APK [...]   on this Mac, with the checkout's own apksim: five devices at once, headless.
                                       The first APK is opened five times, any others once each.

Both work in a state folder or in instances of their own, which they remove.
"""
import errno
import base64
import concurrent.futures
import contextlib
import fcntl
import itertools
import json
import os
from pathlib import Path
import queue
import re
import shutil
import signal
import socket
import sqlite3
import stat
import struct
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree
import zipfile

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))
import app_data
import instance
import phone_profile
FAILED = []


def check(what, good, more=""):
    print(("ok   " if good else "FAIL ") + what + ("" if good or more == "" else f": {more}"), flush=True)
    if not good:
        FAILED.append(what)


def until(what, seconds=20.0):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        got = what()
        if got:
            return got
        time.sleep(0.05)
    return what()


def locked_files(t, tmp, home, state, new):
    """A file the user locked (chflags uchg) or an access control list keeps: `delete` removes the rest, names it and
    what to do, leaves the lock and what a link leads to alone, and finishes once the lock is off."""
    data, outside = state / "cache/data/p.app", tmp / "outside the lock"
    outside.mkdir()
    (outside / "keep").write_text("")
    os.chflags(outside / "keep", stat.UF_IMMUTABLE)
    acl = lambda path: subprocess.run(["/bin/chmod", "+a", "everyone deny delete", str(path)], check=True)
    lock = lambda path: os.chflags(path, stat.UF_IMMUTABLE)
    unlock = lambda path: os.chflags(path, 0)
    forget = lambda path: subprocess.run(["/bin/chmod", "-N", str(path)], check=True)
    # Where the locked thing is, what it is, how it is locked and unlocked.
    cases = (("a locked file in the data", lambda i: data / i / "files/kept", False, lock, unlock),
             ("a locked folder in the data", lambda i: data / i / "files/folder", True, lock, unlock),
             ("a list that forbids deleting a file of the data", lambda i: data / i / "files/listed", False, acl, forget),
             ("a locked file in the instance's folder", lambda i: home / i / "backup/kept", False, lock, unlock),
             ("the data slot's own locked .lock", lambda i: data / i / ".lock", False, lock, unlock))
    try:
        for what, where, folder, shut, open_again in cases:
            iid = new()
            path = where(iid)
            (data / iid / "files").mkdir(parents=True)
            (data / iid / "files/other").write_text("")
            (data / iid / "files/link").symlink_to(outside)
            (path if folder else path.parent).mkdir(parents=True, exist_ok=True)
            (path / "inside" if folder else path).write_text("")
            shut(path)
            now = lambda: path if path.exists() else Path(str(path).replace(f"/instances/{iid}/", f"/instances/.deleted-{iid}/"))
            flags = now().stat().st_flags
            for again in ("", ", also a second time"):
                r = t.run("delete", iid, "--yes")
                check(f"{what}: delete fails in words{again}", r.returncode == 1 and "Errno" not in r.stderr and "Traceback" not in r.stderr
                      and path.name in r.stderr and f"apksim instance delete {iid} --yes" in r.stderr and "in use" not in r.stderr, r.stderr)
                check(f"{what}: it stays, as locked as it was{again}", now().exists() and now().stat().st_flags == flags)
                listed = t.run("list", "--json")
                check(f"{what}: list still answers{again}", listed.returncode == 0 and isinstance(json.loads(listed.stdout), list), listed.stderr)
            open_again(now())
            r = t.run("delete", iid, "--yes")
            check(f"{what}: unlocked, the same delete finishes", r.returncode == 0 and not (data / iid).exists() and not (home / iid).exists()
                  and not (home / f".deleted-{iid}").exists(), r.stderr)
        check("nothing a link leads to is touched", (outside / "keep").exists() and (outside / "keep").stat().st_flags == stat.UF_IMMUTABLE)
    finally:  # so that the temporary folder can go
        for made in (data, home, outside):
            subprocess.run(["/usr/bin/chflags", "-R", "nouchg", str(made)], check=False, stderr=subprocess.DEVNULL)
            subprocess.run(["/bin/chmod", "-R", "-N", str(made)], check=False, stderr=subprocess.DEVNULL)


def another_device(t, tmp, home, state, new):
    """`set --device`: a closed instance becomes another device, and nothing else of it changes."""
    i = new(device="phone")
    file = home / i / "instance.json"
    saved = lambda: json.loads(file.read_text())
    slot = state / "cache/data/p.app" / i
    slot.mkdir(parents=True)
    (slot / "kept").write_text("its data")
    first, original = saved(), file.read_bytes()

    def to(*args):
        r = t.run("set", i, *args, "--json")
        try:
            return json.loads(r.stdout)
        except ValueError:
            return {"error": r.stderr}

    r = to("--device", "galaxy-a56")
    check("set --device gives a closed instance another device", r.get("device") == "galaxy-a56", r)
    check("and changes nothing else of it: identity, phone, slot, data", saved() == {**first, "device": "galaxy-a56"}
          and (slot / "kept").read_text() == "its data", saved())
    started = lambda: [l["args"][l["args"].index("--device") + 1] for l in map(json.loads, (state / "launches").read_text().splitlines())
                       if i in l["args"]][-1]
    t.run("start", i)
    until(lambda: t.state(i) == "running")
    check("it opens as that device", started() == "galaxy-a56", started())
    before = file.read_bytes()
    r = to("--device", "tablet")
    check("the device of an open instance is not changed", r.get("code") == "open" and file.read_bytes() == before, r)
    r = to("--name", "x", "--device", "tablet")
    check("nor its other values in the same refused command", r.get("code") == "open" and file.read_bytes() == before, r)
    t.run("stop", i)
    app = holding(slot / ".lock")
    r = to("--device", "tablet")
    check("nor of one whose app has outlived its launcher", r.get("code") == "open" and file.read_bytes() == before, r)
    app.kill()
    app.wait()
    for name, why in (("nokia", "no device is called"), ("", "unknown device"), ("acme/none", "no device is called"),
                      ("acme/tv", "apksim's own"), ("-x/y", "unknown device")):
        r = t.run("set", i, "--json", f"--device={name}")
        check(f"set --device {name!r} is refused in words, and nothing changes", r.returncode == 1 and why in r.stderr
              and "Traceback" not in r.stderr and file.read_bytes() == before, r.stderr)
    r = to("--device", "husky")
    check("a catalogue device is saved as at creation, with its model code", r.get("device") == "google/husky/Pixel 8 Pro", r)
    to("--device", "phone")
    check("changed back, instance.json is what it was, byte for byte", file.read_bytes() == original, file.read_text())

    emulated = {**{k: v for k, v in first.items() if k != "phone"}, "kind": instance.EMULATOR,
                "device": instance.android_emulator.DEVICE,
                "identity": {**first["identity"], "serial": None, "androidID": None}}
    file.write_text(json.dumps(emulated))
    r = t.run("set", i, "--device", "tablet")
    check("an Android emulator instance keeps its device", r.returncode == 1 and "Android emulator" in r.stderr
          and saved()["device"] == instance.android_emulator.DEVICE, (r.returncode, r.stderr, saved()["device"]))
    file.write_bytes(original)
    t.run("delete", i, "--yes")


# The stand-in ----------------------------------------------------------------------------------------------------------

# What an app's JVM is to instance.py: it holds the slot's lock, answers `stats` and `quit`, and prints apksim's lines.
# What it does is in the instance's name (APKSIM_OWNER). Its command line has "dev.apksim." in it, as a JVM's has.
STAND_IN = r'''
import fcntl, json, os, socket, sys, time
a = sys.argv[1:]
opt = {a[i]: a[i + 1] for i in range(len(a) - 1) if a[i].startswith("--")}
state, does = os.environ["APKSIM_HOME"], os.environ.get("APKSIM_OWNER", "")
if a[:1] == ["devices"]:
    if os.path.exists(os.path.join(state, "old")):
        print("unknown option devices", file=sys.stderr); sys.exit(2)
    with open(os.path.join(state, "asked"), "a") as f: f.write(json.dumps(a) + "\n")
    # As the catalogue does, `device` leaves out the model code when it is the usual one.
    usual = "Pixel 8 Pro" if not os.path.exists(os.path.join(state, "newer")) else "Pixel 8 Pro (2)"
    model = lambda m: {"models": ["Pixel 8 Pro", "Pixel 8 Pro (2)"], "fields": [{"key": "ro.product.brand", "value": "google"}, {"key": "ro.product.model", "value": m}]}
    known = {"google/husky": model(usual), "husky": model(usual), "acme/several": {"device": "acme/several", "models": ["A1", "A2"], "fields": [{"key": "ro.product.model", "value": None}]},
             "acme/unlisted": {"device": "acme/unlisted", "models": [], "fields": [{"key": "ro.product.model", "value": "A1"}]},
             **{f"google/husky/{m}": {**model(m), "device": "google/husky" + ("" if m == usual else "/" + m)} for m in ("Pixel 8 Pro", "Pixel 8 Pro (2)")},
             "acme/tv": {"runnable": False, "reason": "a TV: --device tv is apksim's own"}, "acme/new": {"format": 2}, "acme/bad": {"device": "--x"}}
    if a[2] not in known:
        print(f"apksim devices: no device is called {a[2]}: apksim devices search {a[2]}", file=sys.stderr); sys.exit(1)
    print(json.dumps({"format": 1, "device": "google/husky", "runnable": True, "reason": None, **known[a[2]]})); sys.exit(0)
with open(os.path.join(state, "launches"), "a") as f:
    f.write(json.dumps({"args": a, "env": sorted(k for k in os.environ if k.startswith("APKSIM_")), "profile": os.environ.get("APKSIM_DEVICE_PROFILE"), "proxy": os.environ.get("APKSIM_BROWSER_PROXY"), "cwd": os.getcwd()}) + "\n")
if "refuses" in does:
    print("apksim: a bad option", flush=True); sys.exit(2)
if "never starts" in does:
    time.sleep(60)
slot = os.path.join(state, "cache", "data", "p.app", opt["--data-slot"])
os.makedirs(slot, exist_ok=True); os.makedirs(slot + ".device", exist_ok=True)
locks = [open(f, "w") for f in (os.path.join(slot, ".lock"), os.path.join(slot + ".device", ".lock"))]
for lock in locks:
    fcntl.lockf(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
if "clears its data" in does:
    os.unlink(locks[0].name)
open(os.path.join(slot, "saved"), "w").write(does)
s = socket.create_server(("127.0.0.1", 0))
here = os.path.join(state, "tmp", str(os.getpid())); os.makedirs(here)
if "no port" not in does:
    open(os.path.join(here, "control.port"), "w").write(str(s.getsockname()[1]))
if "--adb" in opt:
    open(os.path.join(here, "adb.port"), "w").write("40001" if "no room" in does else str(int(opt["--adb"].split(":")[1]) + 1))
if "slow" in does:
    time.sleep(1.5)
print("[apksim] first-frame             431 ms", flush=True)
if "crashes" in does:
    print("[apksim] exit 10: java.lang.IllegalStateException: thrown\nafter it", flush=True); os._exit(10)
if "is killed" in does:
    print("[apksim] control 10:00:00 stats", flush=True); os.kill(os.getpid(), 9)
says = os.getpid() + 1 if "another" in does else os.getpid()
while True:
    c, _ = s.accept()
    cmd = c.makefile().readline().strip()
    with open(os.path.join(slot, "asked"), "a") as f: f.write(cmd + "\n")
    deaf = cmd == "stats" and os.path.exists(os.path.join(slot, "deaf"))
    if deaf:  # the next connection is refused, once, for a second
        os.unlink(os.path.join(slot, "deaf")); port = s.getsockname()[1]; s.close()
    if cmd == "stats":
        c.sendall(f"frames=3 heapUsedMb=20 footprintMb=92 cpuMs=2309 pid={says} data={slot} clockAheadMs=-1 x=0\n".encode())
    if cmd == "quit" and "ignores quit" not in does:
        c.sendall(b"ok\n"); print("[apksim] exit 0: quit command", flush=True); os._exit(0)
    c.close()
    if deaf:
        time.sleep(1); s = socket.create_server(("127.0.0.1", port))
'''


def pool(words):
    """A string pool chunk, UTF-16."""
    blob, offsets = b"", []
    for w in words:
        w = w.encode("utf-16le")
        offsets.append(len(blob))
        blob += struct.pack("<H", len(w) // 2) + w + b"\0\0"
    blob += b"\0" * (-len(blob) % 4)
    start = 28 + 4 * len(words)
    return struct.pack("<HHIIIIII", 1, 28, start + len(blob), len(words), 0, 0, start, 0) + struct.pack(f"<{len(words)}I", *offsets) + blob


def axml(*element):
    """A binary XML file of (name, {attribute: value}, *children): a str, or a (type, data) pair for a typed value."""
    words, body = [], b""

    def word(w):
        if w not in words:
            words.append(w)
        return words.index(w)

    def add(name, attrs, *kids):
        nonlocal body
        body += struct.pack("<HHIIiiiHHHHHH", 0x102, 16, 36 + 20 * len(attrs), 1, -1, -1, word(name), 20, 20, len(attrs), 0, 0, 0)
        for k, v in attrs.items():
            typ, data = (3, word(v)) if isinstance(v, str) else v
            body += struct.pack("<iiiHBBI", -1, word(k), data if typ == 3 else -1, 8, 0, typ, data)
        for kid in kids:
            add(*kid)
        body += struct.pack("<HHIIiii", 0x103, 16, 24, 1, -1, -1, word(name))
    add(*element)
    body = pool(words) + body
    return struct.pack("<HHI", 3, 8, 8 + len(body)) + body


def manifest(package, split=None, app=None):
    return axml("manifest", {"package": package, **({"split": split} if split else {})}, *([("application", app)] if app else []))


def table(*values):
    """A resources.arsc whose 0x7f010000 is each (density, file) of `values`."""
    chunks = b""
    for i, (dpi, _) in enumerate(values):
        config = struct.pack("<I10xHI", 20, dpi, 0)
        head = 20 + len(config)
        chunks += struct.pack("<HHIBBHII", 0x201, head, head + 4 + 16, 1, 0, 0, 1, head + 4) + config + struct.pack("<IHHIHBBI", 0, 8, 0, 0, 8, 0, 3, i)
    package = struct.pack("<HHII256x5I", 0x200, 288, 288 + len(chunks), 0x7f, 0, 0, 0, 0, 0) + chunks
    body = pool([f for _, f in values]) + package
    return struct.pack("<HHII", 2, 12, 12 + len(body), 1) + body


class Tool:
    def __init__(self, cmd, env):
        self.cmd, self.env = cmd, env

    def run(self, *args, given=None):
        return subprocess.run([*self.cmd, *args], env=self.env, input=given, capture_output=True, text=True, timeout=120)

    def rows(self, *iids):
        return json.loads(self.run("list", "--json", *iids).stdout)

    def row(self, iid):
        return self.rows(iid)[0]

    def state(self, iid):
        return self.row(iid)["state"]

    def create(self, given):
        r = self.run("create", "--json", given=json.dumps(given))
        return json.loads(r.stdout) if r.returncode == 0 else r.stderr


def stand_in(tmp):
    state = tmp / "a state folder"  # a space, as an installed release's has
    state.mkdir()
    (tmp / "dev.apksim.StandIn.py").write_text(STAND_IN)
    launcher = tmp / "apksim"
    launcher.write_text(f'#!/bin/sh\nexec "{sys.executable}" "{tmp}/dev.apksim.StandIn.py" "$@"\n')
    launcher.chmod(0o755)
    apk = str(tmp / "app.apk")
    with zipfile.ZipFile(apk, "w") as z:
        z.writestr("AndroidManifest.xml", manifest("p.app"))
    env = {k: v for k, v in os.environ.items() if not k.startswith("APKSIM_")}
    env.update(APKSIM_HOME=str(state), APKSIM_DEVICE_PROFILE="/nonexistent", APKSIM_STANDBY="0")
    t = Tool([sys.executable, "-B", str(ROOT / "scripts/instance.py"), "--apksim", str(launcher)], env)
    home, data = state / "instances", state / "cache/data/p.app"
    new = lambda **k: t.create({"apk": apk, **k})[0]["id"]
    refused = lambda given, why: (lambda e: check(f"create refuses {why}", isinstance(e, str) and "Traceback" not in e, e))(t.create(given))

    app_files(t, tmp, refused)
    pushed_files(t, tmp)
    for i in t.rows():
        t.run("delete", i["id"], "--yes")
    kept_copies(t, tmp, env)
    library(t, tmp, env)

    # Create.
    check("nothing at first", t.rows() == [])
    before = t.create([{"apk": apk, "device": d, "name": n} for d, n in (("phone", "one"), ("galaxy-a56", "Zwei ä"), ("tablet", "3"))])
    check("three created at once", isinstance(before, list) and len(before) == 3 and all(r["state"] == "stopped" for r in before), before)
    check("their ids, serials and ANDROID_IDs differ", all(len({f(r) for r in before}) == 3 for f in
          (lambda r: r["id"], lambda r: r["identity"]["serial"], lambda r: r["identity"]["androidID"])))
    check("each has a slot of its own", all(r["slot"] == r["id"] and r["data"].endswith("/p.app/" + r["id"]) for r in before))
    check("a second look finds the same", sorted(t.rows(), key=lambda r: r["id"]) == sorted(before, key=lambda r: r["id"]))
    check("the files are the user's alone", all((home / r["id"]).stat().st_mode & 0o77 == 0
          and (home / r["id"] / "instance.json").stat().st_mode & 0o77 == 0 for r in before))
    count = len(t.rows())
    refused([{"apk": apk}, {"apk": apk, "device": "nokia"}], "an unknown device, and the good one before it")
    for name in ("acme/", "/x", "-x/y", "a/b\nc", "a/" + "b" * 200, "acme/bad", "acme/new", 7, ["phone"]):
        refused({"apk": apk, "device": name}, f"the device {str(name)[:20]!r}")
    refused([{"apk": apk}] * 201, "201 at once")
    refused([], "none")
    refused({"apk": apk, "identity": {"serial": "A1"}}, "an identity from outside")
    refused({"apk": apk, "id": "../../x"}, "an id from outside")
    refused({"apk": str(tmp / "none.apk")}, "an APK that is not there")
    refused({"apk": apk, "locale": "en-US -Dx=y"}, "a bad locale")
    refused({"apk": apk, "timezone": "../etc"}, "a bad time zone")
    refused({"apk": apk, "name": "a\nb"}, "a name of two lines")
    refused({"apk": apk, "proxy": {"scheme": "socks5", "host": "h", "port": 1, "password": "hunter2"}}, "a proxy's password")
    refused({"apk": apk, "proxy": {"scheme": "socks5", "host": "h", "port": 1, "secret": "hunter2"}}, "one as its secret's name")
    r = t.create({"apk": apk, "proxy": {"scheme": "socks5", "host": "h", "port": 1, "secret": "hunter2"}})
    check("and does not repeat it", "hunter2" not in r, r)
    check("a refusal creates nothing", len(t.rows()) == count and len([n for n in os.listdir(home) if n != ".apks"]) == count)

    # Real devices, as `apksim devices show` names them.
    says = lambda name: (lambda e: e if isinstance(e, str) else e[0]["device"])(t.create({"apk": apk, "device": name}))
    check("one the catalogue lacks is refused in its own words", "apksim devices: no device is called acme/none: " in says("acme/none"), says("acme/none"))
    check("and one apksim cannot run, with the reason", "a TV: --device tv is apksim's own" in says("acme/tv"), says("acme/tv"))
    asked = lambda: [json.loads(l) for l in (state / "asked").read_text().splitlines()]
    count = len(asked())
    many = t.create([{"apk": apk, "device": d} for d in ("husky", "google/husky/Pixel 8 Pro (2)", "husky", "phone", "1080x2340@2.6", "acme/several", "acme/unlisted")])
    check("the others are saved in the catalogue's spelling, with the model code", isinstance(many, list) and [r["device"] for r in many]
          == ["google/husky/Pixel 8 Pro", "google/husky/Pixel 8 Pro (2)", "google/husky/Pixel 8 Pro", "phone", "1080x2340@2.6",
              "acme/several", "acme/unlisted"], many)
    check("each is asked for once, as one argument", sorted(asked()[count:]) == [["devices", "show", d, "--json"]
          for d in ("acme/several", "acme/unlisted", "google/husky/Pixel 8 Pro (2)", "husky")], asked()[count:])
    (state / "newer").write_text("")
    many += t.create({"apk": apk, "device": "husky"})
    check("a catalogue with another usual model gives new ones that", many[-1]["device"] == "google/husky/Pixel 8 Pro (2)", many[-1])
    older = home / many[3]["id"] / "instance.json"  # as `create` saved it before it kept the model code
    older.write_text(json.dumps({**json.loads(older.read_text()), "device": "google/husky"}))
    before_start = older.read_bytes()
    count, real = len(asked()), many[0]["id"]
    (state / "old").write_text("")
    check("an apksim without the catalogue does not know them", "unknown device 'google/husky'" in says("google/husky"), says("google/husky"))
    check("but opens one saved with it, as the same device", t.run("start", real, "--headless").returncode == 0
          and until(lambda: t.state(real) == "running") and len(asked()) == count)
    (state / "old").unlink()
    r = t.run("start", many[3]["id"], "--headless")
    until(lambda: t.state(many[3]["id"]) == "running")
    started = lambda i: next(l["args"][l["args"].index("--device") + 1] for l in map(json.loads, (state / "launches").read_text().splitlines()) if i in l["args"])
    check("with its own model code still, as one argument", started(real) == "google/husky/Pixel 8 Pro", started(real))
    check("one saved without a code opens as it is, and its file stays", r.returncode == 0 and started(many[3]["id"]) == "google/husky"
          and older.read_bytes() == before_start, r.stderr)
    (state / "newer").unlink()
    t.run("stop", real, many[3]["id"])
    t.run("delete", *(r["id"] for r in many), "--yes")
    (state / "launches").unlink()

    # Labels.
    a, b, c = (r["id"] for r in before)
    r = t.run("set", c, "--json", "--name", "\U0001f469\u200d\U0001f4bb")
    check("a name may have an emoji made of several", r.returncode == 0 and json.loads(r.stdout)["name"] == "\U0001f469\u200d\U0001f4bb", r.stderr)
    r = t.run("set", a, "--json", "--name", "Uno", "--tag", "x", "--tag", "x", "--tag", "y", "--category", "Work", "--note", "l1\nl2")
    got = json.loads(r.stdout)
    check("set changes the labels", (got["name"], got["tags"], got["category"], got["note"]) == ("Uno", ["x", "y"], "Work", "l1\nl2"), got)
    check("and not the identity", got["identity"] == before[0]["identity"])
    r = t.run("set", a, "--json", "--category", "", "--no-tags")
    check("set clears them", (lambda g: g["category"] is None and g["tags"] == [])(json.loads(r.stdout)))

    another_device(t, tmp, home, state, new)

    phone_instances(t, tmp, home, state, new, refused, apk)

    # Start, and what the launcher is told.
    r = t.run("start", a, b, "--headless")
    check("two started", r.returncode == 0, r.stderr)
    check("both run", until(lambda: [t.state(i) for i in (a, b)] == ["running"] * 2), t.rows())
    said = [json.loads(l) for l in (state / "launches").read_text().splitlines()]
    mine = next(l for l in said if b in l["args"])
    want = ["--data-slot", b, "--device", "galaxy-a56", "--serial", before[1]["identity"]["serial"], "--setting",
            f"secure:android_id={before[1]['identity']['androidID']}"]
    check("with their own slot, device and identity", " ".join(want) in " ".join(mine["args"]) and mine["args"][-1] == before[1]["app"]["apk"], mine)
    check("and no APKSIM_ options of the shell's", mine["env"] == ["APKSIM_DEVICE_PROFILE", "APKSIM_HOME", "APKSIM_INSTANCE_ID",
          "APKSIM_NO_DEFAULTS", "APKSIM_OWNER", "APKSIM_STANDBY"], mine["env"])
    check("nor a default device profile", mine["profile"] == "", mine["profile"])
    row = t.row(a)
    check("a row says the process, port and first frame", row["pid"] and row["port"] and row["firstFrameMs"] == 431, row)
    check("one that is open is not opened again", t.run("start", a).returncode == 1)
    r = t.run("delete", a, "--yes")
    check("nor deleted", r.returncode == 1 and (data / a / "saved").exists() and t.state(a) == "running", r.stderr)
    check("delete wants --yes", t.run("delete", c).returncode == 2 and t.state(c) == "stopped")

    if sys.platform == "darwin":
        def windows():
            """What each open instance was last told about its window."""
            said = [json.loads(l)["args"] for l in (state / "launches").read_text().splitlines()]
            last = {l[l.index("--data-slot") + 1]: l for l in said}
            return {i: l[l.index("--window"):l.index("--window") + 5] if "--window" in l else "--headless" in l for i, l in last.items()}

        check("--headless opens no window", windows()[a] is True, windows())
        four = [r["id"] for r in t.create([{"apk": apk, "name": f"w{n}"} for n in range(4)])]
        r = t.run("start", *four[:3])
        until(lambda: all(t.state(i) == "running" for i in four[:3]))
        want = lambda n, mode="nofocus": ["--window", mode, "--lock-display", "--window-cascade", str(n)]
        check("a window opens unless told otherwise, the display locked, each at a place of its own",
              r.returncode == 0 and [windows()[i] for i in four[:3]] == [want(0), want(1), want(2)], windows())
        t.run("stop", four[1])
        t.run("start", four[3], "--window", "canvas")
        until(lambda: t.state(four[3]) == "running")
        check("one that closed leaves its place to the next", windows()[four[3]] == want(1, "canvas"), windows())
        check("--window and --headless exclude each other", t.run("start", four[1], "--window", "front", "--headless").returncode == 2)
        t.run("stop", *four)
        t.run("delete", *four, "--yes")

    adb_switch(t, home, state, new, refused, apk)
    native_settings(t, tmp, home, state, new, refused)
    backups(t, home, state, new)
    delete_races(t, home, state, new)
    if sys.platform == "darwin":
        locked_files(t, tmp, home, state, new)
    cut_off(t, home, state, new)
    brought_in(t, tmp, home, state, apk)

    # Stop: that one and no other.
    pid = t.row(b)["pid"]
    r = t.run("stop", a)
    check("one stopped", r.returncode == 0 and t.state(a) == "stopped", r.stderr)
    check("the other runs on, the same process", t.row(b)["pid"] == pid and t.state(b) == "running")
    check("and was not asked to quit", "quit" not in (data / b / "asked").read_text() if (data / b / "asked").exists() else True)
    check("stopping a stopped one is no error", t.run("stop", a).returncode == 0)

    # The process that answers must be the one that holds the slot.
    d = new(name="another process")
    t.run("start", d)
    until(lambda: t.state(d) == "running")
    r = t.run("stop", d, "--wait", "1")
    check("a port that answers for another process gets no quit", r.returncode == 1 and "quit" not in (data / d / "asked").read_text(), r.stderr)
    check("and it is still running", t.state(d) == "running")
    r = t.run("stop", d, "--wait", "0.3", "--force")
    check("--force ends the process that holds the slot", r.returncode == 0 and t.state(d) == "stopped" and t.state(b) == "running", r.stderr)
    e = new(name="ignores quit")
    t.run("start", e)
    until(lambda: t.state(e) == "running")
    check("an app that does not quit is reported", t.run("stop", e, "--wait", "1").returncode == 1 and t.state(e) == "running")
    check("--force ends it", t.run("stop", e, "--wait", "0.3", "--force").returncode == 0 and t.state(e) == "stopped")
    e = new(name="misses a connection")
    t.run("start", e)
    until(lambda: t.state(e) == "running")
    (data / e / "deaf").touch()
    r = t.run("stop", e, "--wait", "8")
    check("a quit that could not be sent is not taken for one that was", r.returncode == 0 and t.state(e) == "stopped", r.stderr)
    check("and was sent once", (data / e / "asked").read_text().split().count("quit") == 1)
    # An app that deletes everything in its data folder, as "clear application data" code does, the slot's .lock with it.
    e = new(name="clears its data")
    t.run("start", e)
    until(lambda: t.state(e) == "running")
    row = t.row(e)
    check("an app that deleted its slot's .lock still has a process and a port", row["pid"] and row["port"], row)
    r = subprocess.run([sys.executable, str(ROOT / "scripts/ctl.py"), "erase", data.name], env=env, capture_output=True, text=True)
    check("and its data is not erased", r.returncode == 1 and str(data / e) in r.stderr and (data / e / "saved").exists(), r.stdout + r.stderr)
    r = t.run("stop", e)
    check("and it is asked to quit", r.returncode == 0 and (t.row(e)["exit"] or {}).get("reason") == "quit command", (r.stderr, t.row(e)["exit"]))
    f = new(name="never starts")
    t.run("start", f)
    check("a launch without an app is opening", t.state(f) == "opening")
    check("and is stopped", t.run("stop", f).returncode == 0 and t.state(f) == "stopped")
    # A PID left in a file by a launch long gone: it is some other process's by now.
    bystander = subprocess.Popen(["sleep", "60"], start_new_session=True)
    (home / f / "wrapper").write_text(str(bystander.pid))
    t.run("stop", f, "--force", "--wait", "0")
    check("a PID left in a file is never signalled", bystander.poll() is None)
    with open(home / f / "run.lock", "w") as lock:  # as a `delete` holds it, beside that file
        fcntl.flock(lock, fcntl.LOCK_EX)
        t.run("stop", f, "--force", "--wait", "0.3")
        check("nor while another command holds the launch's lock", bystander.poll() is None)
    bystander.kill()
    (home / b / "stopping").write_text("1")
    check("a stop cut short long ago does not leave it stopping", t.state(b) == "running")
    (home / b / "stopping").unlink()
    # Another program in the slot.
    (data / f).mkdir(parents=True, exist_ok=True)
    (data / f"{f}.device").mkdir(exist_ok=True)

    held = holding(data / f"{f}.device" / ".lock")
    check("a slot held by the lock beside it alone is not deleted", t.run("delete", f, "--yes").returncode == 1 and (data / f).exists())
    held.kill()
    held.wait()
    held = holding(data / f / ".lock")
    check("a slot in use is not deleted", t.run("delete", f, "--yes").returncode == 1 and (data / f).exists())
    check("nor opened", t.run("start", f).returncode == 1)
    check("a process that is not apksim's is not ended", t.run("stop", f, "--force", "--wait", "0.2").returncode == 1 and held.poll() is None)
    check("nor called stopping for good", t.state(f) == "running")
    held.kill()
    held.wait()

    # A file that cannot be written is an answer, not a traceback.
    if os.getuid():
        (home / f).chmod(0o500)
        r = t.run("start", "--json", f, c)
        (home / f).chmod(0o700)
        said = {x["id"]: x["ok"] for x in json.loads(r.stdout or "[]")}
        check("a folder that cannot be written fails that instance alone", said == {f: False, c: True} and "Traceback" not in r.stderr, r.stderr)
        t.run("stop", c)

    # Failures.
    g, h, k = new(name="crashes"), new(name="refuses"), new(name="is killed")
    t.run("start", g, h, k)
    until(lambda: [t.state(i) for i in (g, h, k)] == ["failed"] * 3)
    check("a crash is failed, with apksim's reason", (t.row(g)["exit"] or {}) == {"code": 10, "reason": "java.lang.IllegalStateException: thrown"}, t.row(g))
    check("a refused launch is failed, with its last line", (t.row(h)["exit"] or {}) == {"code": 2, "reason": "apksim: a bad option"}, t.row(h))
    ended = t.row(k)["exit"] or {}
    check("one killed from outside is failed, and no other line of its log is its reason", ended.get("code") and ended["reason"] == "", ended)
    check("the log is there", "thrown" in Path(t.row(g)["log"]).read_text())
    t.run("start", g)
    until(lambda: t.state(g) == "failed" and (home / g / "log.1").exists())
    check("and the one before it", (home / g / "log.1").exists())

    # The APK at the saved path became another app's: apksim would keep its data under that one's package.
    n = len((state / "launches").read_text().splitlines())
    w = as_before(home, new(), str(tmp / "swapped.apk"))
    with zipfile.ZipFile(tmp / "swapped.apk", "w") as z:
        z.writestr("AndroidManifest.xml", manifest("p.other"))
    r = t.run("start", w)
    check("an APK that is another app now is not opened", r.returncode == 1 and "p.other" in r.stderr and t.state(w) == "stopped", r.stderr)
    check("nor is the launcher called", len((state / "launches").read_text().splitlines()) == n)

    # A relative APKSIM_HOME is relative to where the command runs, not to where the launch does.
    here = {"env": {**env, "APKSIM_HOME": state.name}, "cwd": tmp, "capture_output": True, "text": True}
    k = subprocess.run([*t.cmd, "start", c, "--headless"], **here)
    check("a relative APKSIM_HOME starts the instance it names", k.returncode == 0 and until(lambda: t.state(c) == "running"), k.stderr)
    said = json.loads(subprocess.run([*t.cmd, "list", "--json", c], **here).stdout)
    check("and rows name whole paths", os.path.isabs(said[0]["log"]) and os.path.isabs(said[0]["data"]), said)
    t.run("stop", c)

    # A proxy: never opened without it.
    n = len((state / "launches").read_text().splitlines())
    p = new(name="proxied", proxy={"scheme": "socks5", "host": "proxy.example", "port": 1080, "secret": "keychain:p1"})
    r = t.run("start", p)
    check("an instance with a proxy is not opened", r.returncode == 1 and "proxy" in r.stderr and t.row(p)["blocked"] == "proxy", r.stderr)
    check("the launcher was not called", len((state / "launches").read_text().splitlines()) == n)

    # Keep reading old manifests without allowing their host spelling on new instances.
    ipv4 = socket.inet_ntoa(struct.pack("!I", socket.INADDR_LOOPBACK))
    short = ipv4.split(".")[0] + ".1"
    invalid = (f"[{ipv4}]", "[::::]", "[abcd]", short, "12345678", "0x7f.1", "0" + ipv4, "999." + ipv4.split(".", 1)[1],
               "bad..example", "-bad.example", "a" * 64 + ".example")
    manifest_file = home / p / "instance.json"
    saved = json.loads(manifest_file.read_text())
    for host in invalid:
        refused({"apk": apk, "proxy": {"scheme": "http", "host": host, "port": 8080}}, "proxy host " + host)
        saved["proxy"]["host"] = host
        manifest_file.write_text(json.dumps(saved))
        row = t.row(p)
        check("an old proxy stays listed and blocked: " + host,
              row.get("blocked") == "proxy" and row["proxy"]["host"] == host and t.run("start", p).returncode == 1, row)
    check("no direct launch of a saved proxy", len((state / "launches").read_text().splitlines()) == n)

    # The shell's proxy for the browser and WebViews: used for that launch, or the instance is not opened.
    def through(proxy):
        return Tool(t.cmd, {**env, "APKSIM_BROWSER_PROXY": proxy})
    r = through("http://127.0.0.1:9").run("start", p)
    check("nor does the shell's browser proxy open that one", r.returncode == 1 and "no --proxy yet" in r.stderr, r.stderr)
    web = new(name="browses")
    for bad in (*(f"http://{host}:8080" for host in invalid),
                "direct://", "proxy.example:8080", "HTTP://proxy.example:8080", "socks4://proxy.example:1080", "http://proxy.example", "http://proxy.example:0",
                "http://proxy.example:65536", "http://proxy.example:8080/", "http://u:hunter2@proxy.example:8080", "http://a b:1", "http://:80",
                "http://proxy.example:80\n", " http://proxy.example:80", "http://proxy.example:\u0661", "http://pr\u00f6xy.example:80", " "):
        r = through(bad).run("start", web, "--json")
        said = json.loads(r.stdout)[0]
        check(f"a browser proxy that is none is refused: {bad!r}", r.returncode == 1 and not said["ok"] and "APKSIM_BROWSER_PROXY is not" in said["error"]
              and t.state(web) == "stopped" and "browserProxy" not in said and not (bad.strip() and bad in r.stdout + r.stderr) and "proxy.example" not in r.stdout + r.stderr, (r.stdout, r.stderr))
    check("nor is the launcher called for those", len((state / "launches").read_text().splitlines()) == n)
    last = lambda: json.loads((state / "launches").read_text().splitlines()[-1])
    for good in ("http://proxy.example:8080", "https://10.0.0.1:443", "socks5://[::1]:1080", ""):
        r = through(good).run("start", web, "--headless", "--json")
        check(f"and its answer for a program says so {good!r}", json.loads(r.stdout) == [{"id": web, "ok": True, "error": None, **({"browserProxy": True} if good else {})}], r.stdout)
        check(f"the launch has the browser's proxy {good!r}", r.returncode == 0 and until(lambda: t.state(web) == "running") and last()["proxy"] == (good or None), (r.stderr, last()))
        check("what it does not cover is said, not the address", ("the app's own connections do not" in r.stderr) == bool(good) and not (good and good in r.stderr), r.stderr)
        kept = "".join(f.read_text() for f in (home / web).iterdir() if f.is_file())
        check("nothing keeps it", not (good and good.split("://")[1] in kept) and "BROWSER_PROXY" not in kept, kept)
        t.run("stop", web)
    t.run("start", web, "--headless")
    check("the next launch has none", until(lambda: t.state(web) == "running") and last()["proxy"] is None, last())
    t.run("stop", web)

    # Ids, links and manifests that lead elsewhere.
    outside = tmp / "outside"
    outside.mkdir()
    (outside / "keep").write_text("")
    for bad in ("..", "../..", "/etc", "i123", "", "i0123456789/..", "I0123456789", "i0123456789\n"):
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            codes = list(pool.map(lambda c: t.run(*c).returncode, (("delete", bad, "--yes"), ("stop", bad), ("start", bad), ("list", bad))))
        check(f"the id {bad!r} is refused", codes == [1] * 4, codes)
    (home / "i0000000000").symlink_to(outside)
    check("a link among the instances is not one", t.run("delete", "i0000000000", "--yes").returncode == 1 and (outside / "keep").exists()
          and all(r["id"] != "i0000000000" for r in t.rows()))
    (home / "i0000000000").unlink()
    shutil.rmtree(data / g)
    (data / g).symlink_to(outside)
    check("a data folder that is a link is not followed", t.run("delete", g, "--yes").returncode == 1 and (outside / "keep").exists()
          and t.state(g) == "broken")
    (data / g).unlink()
    (data / g).mkdir()
    (data / g / ".lock").symlink_to(tmp / "planted")
    (data / g / "link").symlink_to(outside)
    (data / g / "read-only").mkdir()
    (data / g / "read-only" / "link").symlink_to(outside)
    (data / g / "read-only").chmod(0o500)
    check("nor links inside it, also from a read-only folder,", t.run("delete", g, "--yes").returncode == 0 and (outside / "keep").exists() and not (tmp / "planted").exists()
          and not (data / g).exists())
    good = (home / h / "instance.json").read_text()
    for what, change in (("another's id", {"id": a}), ("another's slot", {"slot": b}), ("a path for a slot", {"slot": "../../.."}),
                         ("a path for a package", {"app": {"package": "../p.app", "apk": apk}}), ("another schema", {"schema": 2}),
                         ("a field too many", {"x": 1}), ("a date for its creation time", {"created": "today"}), ("a device it does not know", {"device": "--no-sandbox"}),
                         ("an option in the form of a device", {"device": "--x/y"}), ("a device of two lines", {"device": "a/b\nc"}),
                         ("an option for a serial", {"identity": {"serial": "--x", "androidID": "0" * 16, "locale": None, "timezone": None}})):
        (home / h / "instance.json").write_text(json.dumps({**json.loads(good), **change}))
        check(f"instance.json with {what} is broken, and nothing is done with it", t.state(h) == "broken"
              and [t.run(*x).returncode for x in (("start", h), ("stop", h), ("delete", h, "--yes"))] == [1] * 3 and (data / b).exists())
    (home / h / "instance.json").write_text("[" * 100000)
    check("nor does a broken file stop the list", t.state(h) == "broken" and len(t.rows()) > 3)
    (home / h / "instance.json").write_text(good)

    # Events, and a reader that starts late or leaves.
    ev = subprocess.Popen([*t.cmd, "events", "--stats", "0.5"], env=env, stdout=subprocess.PIPE, text=True)
    first = json.loads(ev.stdout.readline())
    check("events begin with everything", first["event"] == "snapshot" and len(first["instances"]) == len(t.rows()))
    check("an instance started before is found running", next(r for r in first["instances"] if r["id"] == b)["pid"] == pid)
    s = new(name="slow")
    t.run("start", s)
    seen, got = [], {}
    end = time.monotonic() + 15
    while time.monotonic() < end and not (seen[-1:] == ["running"] and "stats" in got):
        l = json.loads(ev.stdout.readline())
        got[l["event"]] = l
        if l["event"] == "changed" and l["instance"]["id"] == s and seen[-1:] != [l["instance"]["state"]]:
            seen.append(l["instance"]["state"])
    check("then each change", seen == ["stopped", "opening", "running"] or seen == ["opening", "running"], seen)
    check("and the running ones' memory", got["stats"]["instances"].get(b) == {"memoryMB": 92, "cpuMs": 2309}, got.get("stats"))
    t.run("stop", s)
    t.run("delete", s, "--yes")
    gone = None
    while time.monotonic() < end + 10 and gone is None:
        l = json.loads(ev.stdout.readline())
        gone = l if l["event"] == "deleted" else None
    check("and a deletion", gone and gone["id"] == s)
    ev.stdout.close()
    try:
        ev.wait(5)
    except subprocess.TimeoutExpired:
        ev.kill()
        check("events ends when its reader goes", False)
    else:
        check("events ends when its reader goes, the instances run on", t.state(b) == "running")

    # Delete.
    t.run("stop", b)
    browser = home.parent / "browser" / data.name
    for i in (a, b):
        (browser / i / "0" / "window").mkdir(parents=True)
        (browser / i / "0" / "window" / "Cookies").write_text(i)
    with open(browser / b / ".lock-webview", "w") as pages, open(browser / b / ".lock", "w") as window:  # as the helpers of its two engines
        fcntl.flock(pages, fcntl.LOCK_EX)
        fcntl.flock(window, fcntl.LOCK_EX)
        p = subprocess.Popen([*t.cmd, "delete", b, "--yes"], env=env, stdout=subprocess.DEVNULL)
        time.sleep(1)
        window.close()
        time.sleep(1)
        check("delete waits for the browser and the WebViews to close", p.poll() is None and (browser / b / "0").exists() and (data / b).exists())
    p.wait(20)
    check("deleted: the instance, its data, what is beside it", p.returncode == 0 and not (home / b).exists() and not (data / b).exists()
          and not (data / f"{b}.device").exists())
    check("and its browser's cookies", not (browser / b).exists())
    check("the others' data stays", (data / a / "saved").exists() and (home / a).exists() and (browser / a / "0" / "window" / "Cookies").exists())

    # The device names it lists are the runtime's.
    java = ROOT / "runtime/src/main/java/dev/apksim"
    names = re.findall(r'new DeviceProfile\("([^"]+)"', (java / "DeviceProfile.java").read_text()) + re.findall(r'new Spec\("([^"]+)"', (java / "Fold.java").read_text())
    sys.path.insert(0, str(ROOT / "scripts"))
    import instance
    check("its devices are DeviceProfile.java's and Fold.java's", sorted(names) == sorted(instance.DEVICES), set(names) ^ set(instance.DEVICES))
    for r in t.rows():
        if r.get("pid"):
            t.run("stop", r["id"], "--force", "--wait", "1")


def as_before(home, iid, apk):
    """The instance as an apksim without copies saved it: it names a file that is anywhere."""
    f = home / iid / "instance.json"
    m = json.loads(f.read_text())
    if not os.path.exists(apk):
        shutil.copy2(m["app"]["apk"], apk)
        os.chmod(apk, 0o600)
    m["app"] = {"package": m["app"]["package"], "apk": apk}
    f.write_text(json.dumps(m))
    return iid


def kept_copies(t, tmp, env):
    """Each instance opens a copy of its APK that apksim keeps, which instances with the same one share."""
    home = Path(env["APKSIM_HOME"]) / "instances"
    store = home / ".apks"

    def build(name, version, package="p.app"):
        with zipfile.ZipFile(tmp / name, "w") as z:
            z.writestr("AndroidManifest.xml", manifest(package))
            z.writestr("version", str(version))
        os.utime(tmp / name, (1_600_000_000 + version, 1_600_000_000 + version))
        return str(tmp / name)
    copies = lambda: sorted(n for n in os.listdir(store) if n not in (".lock", ".info")) if store.is_dir() else []
    # Out of the library with what no instance uses.
    drop = lambda: [t.run("delete-apk", r["id"], "--yes") for r in json.loads(t.run("apks", "--json").stdout)["apks"] if not r["instances"]]
    launched = lambda: json.loads((home.parent / "launches").read_text().splitlines()[-1])["args"][-1]
    create = lambda *apks: [r["id"] for r in t.create([{"apk": a} for a in apks])]
    delete = lambda *iids: t.run("delete", *iids, "--yes")
    answer = lambda *args: (lambda r: json.loads(r.stdout))(t.run(*args, "--json"))
    apk = lambda iid: t.row(iid)["app"]["apk"]
    called = lambda *iids: [t.row(iid)["app"]["file"] for iid in iids]
    saved = lambda iid: json.loads((home / iid / "instance.json").read_text())["app"]
    check("copies stay when the last instances that used them are deleted", copies() != [] and t.rows() == [], copies())
    drop()
    check("until they are deleted from the library", copies() == [], copies())

    # Shared by what is in it.
    one = build("one.apk", 1)
    shutil.copy(one, tmp / "the same.apk")
    a, b = create(one, str(tmp / "the same.apk"))
    c, = create(one)
    was = os.stat(one)
    check("instances with one APK share one copy, whatever its files are called", len(copies()) == 1 and apk(a) == apk(b) == apk(c)
          and Path(apk(a)).name == "one.apk", (copies(), apk(b)))
    check("and each says what its own was called", called(a, b, c) == ["one.apk", "the same.apk", "one.apk"], called(a, b, c))
    e, f = create(str(tmp / "the same.apk"), one)
    check("also those made at once", called(e, f) == ["the same.apk", "one.apk"] and apk(e) == apk(f) == apk(a), called(e, f))
    delete(e, f)
    check("a row says that it is kept", all(r["kept"] is True for r in t.rows()))
    check("the copy has the file's time, and nobody writes to it", os.stat(apk(a)).st_mtime_ns == was.st_mtime_ns and os.stat(apk(a)).st_mode & 0o777 == 0o400)
    os.unlink(one)
    os.unlink(tmp / "the same.apk")
    r = t.run("start", a)
    check("it opens with the file it was made from deleted", r.returncode == 0 and until(lambda: t.state(a) == "running") and launched() == apk(a), r.stderr)
    r = delete(b, c)
    check("the copy stays while one instance uses it", r.returncode == 0 and os.path.exists(apk(a)), r.stderr)
    d, = create(apk(a))
    check("an instance can be made from another one's copy", apk(d) == apk(a) and len(copies()) == 1)
    r = answer("set", d, "--apk", str(shutil.copy(apk(a), tmp / "renamed.apk")))
    check("the same APK under another name: the copy stays, and only its own name is new", apk(d) == apk(a) and len(copies()) == 1
          and called(a, d) == ["one.apk", "renamed.apk"] and saved(d)["file"] == "renamed.apk", (r, called(a, d)))
    answer("set", d, "--apk", apk(d))
    check("given the copy it has, it keeps the name", called(d) == ["renamed.apk"], called(d))
    r = answer("set", a, "--apk", build("two.apk", 2))
    check("the APK of an open instance is not changed", r["code"] == "open" and Path(apk(a)).name == "one.apk", r)
    t.run("stop", a)
    delete(d)

    # Another version, and a file that is gone.
    slot = home.parent / "cache/data/p.app" / a
    app = holding(slot / ".lock")
    r = answer("set", a, "--apk", str(tmp / "two.apk"))
    check("nor of one whose app has outlived its launcher", r["code"] == "open" and Path(apk(a)).name == "one.apk", r)
    app.kill()
    app.wait()
    (home.parent / "cache/data/p.app" / a / "saved").write_text("its data")
    old = apk(a)
    r = answer("set", a, "--name", "newer", "--apk", str(tmp / "two.apk"))
    check("set --apk gives it another version, and its data stays", r["app"]["apk"] == apk(a) != old and r["name"] == "newer" and r["kept"]
          and r["app"]["file"] == "two.apk"
          and (home.parent / "cache/data/p.app" / a / "saved").read_text() == "its data", r)
    check("the version before stays in the library", len(copies()) == 2 and os.path.exists(old))
    drop()
    check("until it is deleted there", len(copies()) == 1 and not os.path.exists(old))
    r = answer("set", a, "--apk", build("other.apk", 3, "p.other"))
    check("but not another app's", r["code"] == "other-app" and Path(apk(a)).name == "two.apk" and len(copies()) == 1, r)
    r = answer("set", a, "--apk", str(tmp / "nowhere.apk"))
    check("nor one that is not there", r["code"] == "no-apk", r)
    shutil.rmtree(Path(apk(a)).parent)
    r = answer("start", a)[0]
    check("a copy somebody deleted: not opened, with a reason that has a name", r["code"] == "no-apk" and t.row(a)["kept"] is False
          and t.state(a) == "stopped", r)
    r = answer("set", a, "--apk", str(tmp / "two.apk"))
    check("and the file chosen again mends it", r.get("kept") is True and t.run("start", a).returncode == 0, r)
    until(lambda: t.state(a) == "running")
    t.run("stop", a)

    # Instances from before: their file is copied at the next start.
    e, f = create(str(tmp / "two.apk"), str(tmp / "two.apk"))
    before = build("before.apk", 4)
    as_before(home, e, before)
    as_before(home, f, str(tmp / "lost.apk"))
    os.unlink(tmp / "lost.apk")
    check("one from before says that nothing is kept", t.row(e)["kept"] is False and apk(e) == before and called(e) == [None])
    r = t.run("start", e)
    check("its first start keeps a copy", r.returncode == 0 and until(lambda: t.state(e) == "running") and t.row(e)["kept"] is True and launched() == apk(e) != before
          and called(e) == ["before.apk"], r.stderr)
    os.unlink(before)
    t.run("stop", e)
    check("and the next one needs the file no more", t.run("start", e).returncode == 0 and until(lambda: t.state(e) == "running"))
    t.run("stop", e)
    r = answer("start", f)[0]
    check("one whose file is lost says so", r["code"] == "no-apk" and "lost.apk" in r["error"], r)
    r = answer("set", f, "--apk", str(tmp / "two.apk"))
    check("and goes on with it chosen again", r["kept"] and apk(f) == apk(a), r)

    # Instances whose apksim kept copies and not yet their names.
    file = home / a / "instance.json"
    m = json.loads(file.read_text())
    del m["app"]["file"]
    file.write_text(json.dumps(m))
    check("one that does not say what its file was called is read", t.state(a) == "stopped" and called(a) == [None] and t.row(a)["kept"], t.row(a))
    x, = create(str(shutil.copy(tmp / "two.apk", tmp / "mine.apk")))
    y, = create(apk(a))
    delete(f)
    z, = create(apk(a))
    check("one made from a copy is called as those that have it, or as the copy when they differ", called(a, x, y, z)
          == [None, "mine.apk", Path(apk(a)).name, Path(apk(a)).name], called(a, x, y, z))
    delete(y, z)
    y, = create(apk(a))
    check("and one name is that of them all", called(y) == ["mine.apk"], called(y))
    m["app"]["file"] = "../two.apk"
    file.write_text(json.dumps(m))
    check("a name is no path", t.row(a)["state"] == "broken" and "bad app" in t.row(a)["error"], t.row(a))
    del m["app"]["file"]
    file.write_text(json.dumps(m))
    delete(x, y)
    f, = create(str(tmp / "two.apk"))

    # Nothing is deleted on a guess.
    file = home / f / "instance.json"
    good, had = file.read_text(), copies()
    file.write_text("{")
    delete(e)
    left = [json.loads(t.run("delete-apk", n, "--yes", "--json").stdout)[0].get("code") for n in had]
    check("with an instance.json that cannot be read, no copy is deleted", copies() == had and "unknown-use" in left, (had, left))
    file.write_text(good)
    (store / ".new-0123").mkdir()
    (store / ".new-0123" / "half.apk").write_text("half")
    drop()
    g, = create(str(tmp / "two.apk"))
    check("later it is, and what a copying cut short left goes too", len(copies()) == 1 and os.path.exists(apk(f)), copies())

    # The state folder is moved.
    moved = home.parent.with_name("moved")
    os.rename(home.parent, moved)
    away = Tool(t.cmd, {**t.env, "APKSIM_HOME": str(moved)})
    row = away.row(f)
    check("a state folder that was moved finds its copies", row["kept"] is True and row["app"]["apk"].startswith(str(moved)), row)
    os.rename(moved, home.parent)

    # A folder of splits: its APKs, whatever they are links to, and nothing else.
    parts = tmp / "parts"
    parts.mkdir()
    (parts / "base.apk").symlink_to(tmp / "two.apk")
    (parts / "readme.txt").write_text("no")
    h, = create(str(parts))
    shutil.rmtree(parts)
    kept = Path(apk(h))
    check("a folder's APKs are copied, not the links to them", os.listdir(kept) == ["base.apk"] and not (kept / "base.apk").is_symlink()
          and t.run("start", h).returncode == 0 and until(lambda: t.state(h) == "running"))
    t.run("stop", h)

    # A split on a disk that is not there now: the set without it is not taken for the whole of it.
    parts.mkdir()
    shutil.copy(tmp / "two.apk", parts / "base.apk")
    (parts / "split.apk").symlink_to(tmp / "no disk" / "split.apk")
    had = copies()
    r = t.run("create", str(parts))
    check("a folder with an APK that is not there is not copied without it", r.returncode == 1 and "cannot keep a copy" in r.stderr and copies() == had, r.stderr)
    as_before(home, h, str(parts))
    r = t.run("start", h)
    check("and an instance from before opens from the folder itself", r.returncode == 0 and until(lambda: t.state(h) == "running")
          and launched() == str(parts) and t.row(h)["kept"] is False, r.stderr)
    t.run("stop", h)
    delete(a, f, g, h)
    drop()
    check("nothing is left of them", copies() == [], copies())

    # No room: nothing half made. An instance from before still opens from its file.
    sys.path.insert(0, str(ROOT / "scripts"))
    script = tmp / "full.py"
    script.write_text(f"""import errno, sys
sys.path.insert(0, {str(ROOT / "scripts")!r})
import instance, kept_apks
def full(source, to):
    with open(to, "wb") as f:
        f.write(open(source, "rb").read(20))
    raise OSError(errno.ENOSPC, "No space left on device")
kept_apks.clone, kept_apks.shutil.copyfile = lambda *_: False, full
sys.exit(instance.main(sys.argv[1:]))
""")
    disk = Tool([sys.executable, "-B", str(script), *t.cmd[3:]], env)
    r = disk.run("create", "--json", given=json.dumps([{"apk": str(tmp / "two.apk")}] * 2))
    check("a full disk: no instance and no copy", json.loads(r.stdout)["code"] == "no-space" and "No space left" in r.stderr and t.rows() == [] and copies() == [], r)
    i, = create(str(tmp / "two.apk"))
    was = (home / i / "instance.json").read_text()
    r = disk.run("set", i, "--apk", build("three.apk", 5), "--json")
    check("a new version that does not fit leaves the one it has", json.loads(r.stdout)["code"] == "no-space" and (home / i / "instance.json").read_text() == was
          and len(copies()) == 1 and t.row(i)["kept"], r)
    as_before(home, i, str(tmp / "three.apk"))
    r = disk.run("start", i)
    check("one from before opens from its file", r.returncode == 0 and until(lambda: t.state(i) == "running") and launched() == str(tmp / "three.apk"), r)
    t.run("stop", i)
    check("copied plainly, on a disk without clones, it is the same", plain_copy(tmp, t, home, i))
    delete(i)
    drop()

    while_copying(t, tmp, env, build, copies)

    # `create` and `delete` of the same APK at once: whatever comes first, every instance that is there has its copy.
    many, lost = create(*[str(tmp / "two.apk")] * 6), []
    for n in range(6):
        run = [subprocess.Popen([*t.cmd, "delete", many[n], "--yes"], env=env, stderr=subprocess.PIPE),
               *(subprocess.Popen([*t.cmd, "create", str(tmp / "two.apk")], env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE) for _ in range(2))]
        said = [p.communicate(timeout=60) for p in run]
        lost += [e for p, (_, e) in zip(run, said) if p.returncode]
        if n % 2:  # down to none and up again
            lost += [r["id"] for r in t.rows() if not r["kept"]]
            delete(*[r["id"] for r in t.rows() if r["id"] not in many])
    rows = t.rows()
    check("instances created as others are deleted all have their copy", not lost and all(r["kept"] for r in rows), lost)
    racing_last(t, env, str(tmp / "two.apk"), copies)


class Slow:
    """A command whose copying of an APK stays half done until `go`, or until it is killed."""

    def __init__(self, t, tmp, env, *args):
        self.began, self.may_go = tmp / "copying began", tmp / "copying may go on"
        for f in (self.began, self.may_go):
            f.unlink(missing_ok=True)
        code = f"""import os, sys, time
sys.path.insert(0, {str(ROOT / "scripts")!r})
import instance, kept_apks
whole = kept_apks.shutil.copyfile
def slow(source, to):
    with open(to, "wb") as f:
        f.write(open(source, "rb").read(20))
    open({str(self.began)!r}, "w").close()
    while not os.path.exists({str(self.may_go)!r}):
        time.sleep(0.02)
    return whole(source, to)
kept_apks.clone, kept_apks.shutil.copyfile = lambda *_: False, slow
sys.exit(instance.main(sys.argv[1:]))
"""
        self.p = subprocess.Popen([sys.executable, "-B", "-c", code, *t.cmd[3:], *args, "--json"], env=env, stdout=subprocess.PIPE,
                                  stderr=subprocess.PIPE, text=True)
        check(f"{args[0]} copies", until(self.began.exists), args)

    def go(self):
        self.may_go.write_text("")
        out, err = self.p.communicate(timeout=60)
        return self.p.returncode, out + err

    def kill(self):
        self.p.kill()
        self.p.communicate(timeout=60)


def while_copying(t, tmp, env, build, copies):
    """An instance whose APK is being copied is as closed as before, and says why it has to wait."""
    home = Path(env["APKSIM_HOME"]) / "instances"

    def answer(*args):
        began, r = time.monotonic(), t.run(*args, "--json")
        return {**json.loads(r.stdout)[0], "took": time.monotonic() - began}

    def closed(what, state, iid, slow):
        check(f"{what}: {state} while its APK is copied", t.state(iid) == state, t.row(iid))
        for args in (("start", iid), ("delete", iid, "--yes")):
            r = answer(*args)
            check(f"{what}: {args[0]} says that it waits for the copying, at once", r["ok"] is False and r.get("code") == "copying"
                  and "its APK is being copied" in r["error"] and r["took"] < 5, r)
        r = answer("stop", iid)
        check(f"{what}: stop has nothing to do", r["ok"] is True and r["took"] < 5, r)
        check(f"{what}: and it is {state} yet", t.state(iid) == state, t.row(iid))
        code, said = slow.go()
        check(f"{what}: then it has the other APK", code == 0 and t.state(iid) == state and t.row(iid)["kept"], said)

    iid = t.create({"apk": build("first.apk", 20)})[0]["id"]
    d = home / iid
    closed("never opened", "stopped", iid, Slow(t, tmp, env, "set", iid, "--apk", build("second.apk", 21)))
    t.run("start", iid)
    until(lambda: t.state(iid) == "running")
    t.run("stop", iid)
    check("a stopped one keeps the note that it was asked to", (d / "stopping").exists() and (d / "exit").exists())
    closed("stopped", "stopped", iid, Slow(t, tmp, env, "set", iid, "--apk", build("third.apk", 22)))
    (d / "stopping").unlink()  # as one whose app ended by itself, with the log of a launch that was up
    check("its app had shown something", "first-frame" in (d / "log").read_text(), (d / "log").read_text())
    closed("ended by itself", "stopped", iid, Slow(t, tmp, env, "set", iid, "--apk", build("fourth.apk", 23)))
    code = (d / "exit").read_text()
    (d / "exit").write_text("3")
    check("one that failed", t.state(iid) == "failed", (code, t.row(iid)))
    closed("failed", "failed", iid, Slow(t, tmp, env, "set", iid, "--apk", build("fifth.apk", 24)))

    # The process that copies is killed: its sign goes with it.
    had, slow = t.row(iid)["app"]["apk"], Slow(t, tmp, env, "set", iid, "--apk", build("sixth.apk", 25))
    slow.kill()
    check("kill -9 of the copying: closed, with the APK it had", t.state(iid) == "failed" and t.row(iid)["app"]["apk"] == had and os.path.exists(had), t.row(iid))
    check("half a copy is left", any(n.startswith(".new-") for n in copies()), copies())
    import kept_apks
    seen, whole = [], kept_apks.copy
    kept_apks.copy = lambda *a: (seen.append([n for n in copies() if n.startswith(".new-")]), whole(*a))
    try:
        with kept_apks.lock(home):
            kept_apks.add(home, build("seventh.apk", 26))
    finally:
        kept_apks.copy = whole
    check("which goes before the next copying needs the room", [len(s) for s in seen] == [1], seen)
    r = answer("start", iid)
    check("and it opens", r["ok"] is True and until(lambda: t.state(iid) == "running"), r)
    t.run("stop", iid)

    # The copying of a start is an opening, whatever is left of the launch before.
    for left, note in (("ended by itself", None), ("stopped", "inf")):
        as_before(home, iid, build("eighth.apk" if note else "ninth.apk", 27 if note else 28))
        (d / "stopping").unlink(missing_ok=True) if note is None else (d / "stopping").write_text(note)
        check(f"{left} before", t.state(iid) == "stopped" and (d / "exit").exists(), t.row(iid))
        slow = Slow(t, tmp, env, "start", iid)
        check(f"{left} before: a start that copies is opening", t.state(iid) == "opening", t.row(iid))
        if note:
            stop = subprocess.Popen([*t.cmd, "stop", iid, "--json"], env=env, stdout=subprocess.PIPE, text=True)
            check("a stop meanwhile is seen", until(lambda: t.state(iid) == "stopping"), t.row(iid))
        code, said = slow.go()
        if note:
            said += stop.communicate(timeout=60)[0]
            check("and it does not open", code == 0 and stop.returncode == 0 and t.state(iid) == "stopped" and not (d / "wrapper").exists(), said)
        else:
            check("and then it opens", code == 0 and until(lambda: t.state(iid) == "running"), said)
            t.run("stop", iid)

    # A `delete` that deletes nothing has nothing to tidy up, so it does not wait for what others copy.
    other = t.create({"apk": build("tenth.apk", 29)})[0]["id"]
    slow = Slow(t, tmp, env, "set", iid, "--apk", build("eleventh.apk", 30))
    r = answer("delete", "i0123456789", "--yes")
    check("a refused delete does not wait for a copying", r["ok"] is False and r["took"] < 5, r)
    slow.go()
    # Nor does any other: the copies are not its to delete.
    slow = Slow(t, tmp, env, "set", iid, "--apk", build("twelfth.apk", 31))
    r = answer("delete", other, "--yes")
    check("nor one that deletes", r["ok"] is True and r["took"] < 5, r)
    slow.go()
    r = t.run("delete", iid, "--yes")
    t.run("delete-apk", *copies(), "--yes")
    check("nothing is left of these, nor of the copying that was killed", r.returncode == 0 and copies() == [], (r.stderr, copies()))


def racing_last(t, env, apk, copies):
    """A copy is deleted from the library while an instance is created from its file, or from the copy itself."""
    lost, kept_it, deleted = [], 0, 0
    for n in range(12):
        t.run("delete", *[r["id"] for r in t.rows()], "--yes") if t.rows() else None
        t.run("add-apk", apk)
        of, = copies()
        source = json.loads(t.run("apks", "--json").stdout)["apks"][0]["apk"] if n % 2 else apk
        run = [subprocess.Popen([*t.cmd, *a], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True)
               for a in (("delete-apk", of, "--yes"), ("create", source))]
        said = [p.communicate(timeout=60)[1] for p in run]
        rows, codes = t.rows(), [p.returncode for p in run]
        deleted, kept_it = deleted + (codes[0] == 0), kept_it + (codes[0] != 0)
        whole = len(rows) == 1 and rows[0]["kept"] and len(copies()) == 1
        # The copy it was to be made from went first: no instance, and it says why.
        gone = n % 2 and codes == [0, 1] and rows == [] and copies() == [] and ("cannot read the APK" in said[1] or "cannot keep a copy" in said[1])
        if not (whole and codes[1] == 0 and (codes[0] == 0 or "instances use it" in said[0]) or gone):
            lost.append((codes, said, rows, copies()))
    check("an APK deleted from the library as an instance is made of it: the instance has its copy, or there is none", not lost, lost)
    t.run("delete", *[r["id"] for r in t.rows()], "--yes")
    t.run("delete-apk", *copies(), "--yes")
    check("and in the end no copy is left", copies() == [], copies())


def library(t, tmp, env):
    """What `apks`, `add-apk` and `delete-apk` say and do."""
    home = Path(env["APKSIM_HOME"]) / "instances"
    store = home / ".apks"
    copies = lambda: sorted(n for n in os.listdir(store) if len(n) == 64)
    answer = lambda *args: json.loads(t.run(*args, "--json").stdout)
    listed = lambda: answer("apks")["apks"]
    icon = (1, 0x7f010000)

    def build(name, version, code, package="p.app"):
        with zipfile.ZipFile(tmp / name, "w") as z:
            z.writestr("AndroidManifest.xml", axml("manifest", {"package": package, "versionName": version, "versionCode": (0x10, code)},
                                                   ("application", {"label": "Ứng dụng", "icon": icon})))
            z.writestr("resources.arsc", table((480, "res/l.png")))
            z.writestr("res/l.png", b"\x89PNG\r\n\x1a\n" + version.encode())
        return str(tmp / name)

    check("nothing in the library", answer("apks") == {"apks": [], "bytes": 0, "unknown": []}, answer("apks"))
    old, new, bad = build("lib-1.apk", "1.0", 10), build("lib-2.apk", "2.0 beta", 20), tmp / "lib-bad.apk"
    bad.write_text("no APK")
    r = t.run("add-apk", "--json", old, str(bad), new)
    said = json.loads(r.stdout)
    check("add-apk: a damaged one is refused, and the others are added", r.returncode == 1 and [x["ok"] for x in said] == [True, False, True]
          and "cannot read the APK" in said[1]["error"] and len(copies()) == 2 and t.rows() == [], r)
    again = answer("add-apk", str(shutil.copy(old, tmp / "lib-again.apk")))[0]
    check("the same content again is the one that is there", (said[0]["new"], again["new"], again["id"]) == (True, False, said[0]["id"]) and len(copies()) == 2, again)
    rows = listed()
    check("apks: what each is, the last used first", [(x["package"], x["label"], x["version"], x["versionCode"], x["file"], x["files"], x["instances"], x["error"]) for x in rows]
          == [("p.app", "Ứng dụng", "1.0", 10, "lib-1.apk", 1, [], None), ("p.app", "Ứng dụng", "2.0 beta", 20, "lib-2.apk", 1, [], None)], rows)
    check("its size, and that of them all", rows[0]["bytes"] == os.path.getsize(old) and answer("apks")["bytes"] == sum(map(os.path.getsize, (old, new))), rows)
    check("and its icon, as a file", Path(rows[1]["icon"]).suffix == ".png" and Path(rows[1]["icon"]).read_bytes().endswith(b"2.0 beta"), rows)
    text = t.run("apks").stdout
    check("apks: for people", "2.0 beta" in text and "not used" in text and text.strip().endswith("MB") and "2 APKs" in text, text)

    # What a copy says is read once.
    info = store / ".info" / f"{rows[0]['id']}.json"
    kept = json.loads(info.read_text())
    info.write_text(json.dumps({**kept, "label": "as it was read"}))
    check("a copy is not read again", listed()[0]["label"] == "as it was read")
    info.write_text(json.dumps({**kept, "label": "from another version", "reader": -1}))
    check("but by another version of the reader it is", listed()[0]["label"] == "Ứng dụng")
    for harm in (lambda: info.write_text("{"), lambda: info.write_text(json.dumps({**kept, "icon": 3})), lambda: Path(rows[0]["icon"]).unlink(),
                 lambda: shutil.rmtree(info.parent)):
        harm()
        check("and what was kept of it can be lost", listed() == rows, listed())

    # Instances use it, and are deleted.
    os.unlink(old)
    os.unlink(tmp / "lib-again.apk")
    iid = t.create({"apk": rows[0]["apk"]})[0]["id"]
    check("an instance is made from the library, with no file but the copy", t.row(iid)["kept"] and t.row(iid)["app"] == {"package": "p.app", "apk": rows[0]["apk"], "file": "lib-1.apk"}
          and len(copies()) == 2 and [x["instances"] for x in listed()] == [[iid], []], t.row(iid))
    r = answer("delete-apk", rows[0]["id"], "--yes")[0]
    check("delete-apk: not one an instance uses", r["ok"] is False and r["code"] == "in-use" and iid in r["error"] and len(copies()) == 2, r)
    check("nor without --yes", t.run("delete-apk", rows[1]["id"]).returncode == 2 and len(copies()) == 2)
    for name, code in (("../../x", None), ("0" * 64, "no-apk"), ("abc", None)):
        r = answer("delete-apk", name, "--yes")[0]
        check("nor one that is no id there", r["ok"] is False and r.get("code") == code and len(copies()) == 2, r)
    aged = store / rows[0]["id"]
    os.utime(aged, (1_600_000_000, 1_600_000_000))
    check("the one used longest ago is last", [x["id"] for x in listed()] == [rows[1]["id"], rows[0]["id"]])
    t.run("start", iid)
    check("a start is a use", until(lambda: t.state(iid) == "running") and listed()[0]["id"] == rows[0]["id"], listed())
    os.utime(aged, (1_600_000_000, 1_600_000_000))
    check("also one by an apksim that does not say so to the library", listed()[0]["id"] == rows[0]["id"])
    t.run("stop", iid)
    t.run("delete", iid, "--yes")
    check("the instance goes, and its APK stays", t.rows() == [] and len(copies()) == 2)
    r = answer("delete-apk", rows[0]["id"][:12], "--yes")[0]
    check("delete-apk: by the start of its id", r["ok"] and r["id"] == rows[0]["id"] and [x["id"] for x in listed()] == [rows[1]["id"]]
          and [n for n in os.listdir(info.parent) if n.startswith(r["id"])] == [], r)

    # What a hostile APK says of itself: nothing that a terminal obeys, and no number that the manager cannot read.
    hostile = []
    for major, arsc in ((0x7fffffff, table((480, "res/l.png"))), (0x80000000, b"\x02\0\x0c")):
        with zipfile.ZipFile(tmp / "lib-hostile.apk", "w") as z:
            z.writestr("AndroidManifest.xml", axml("manifest", {"package": "p.hostile", "versionName": "1\x1b]0;x\x07\x9b2J\n2\u202e", "versionCode": (0x10, 5),
                                                                "versionCodeMajor": (0x10, major)}, ("application", {"label": "a\x1b[2Jb"})))
            z.writestr("resources.arsc", arsc)
        added = answer("add-apk", str(tmp / "lib-hostile.apk"))[0]["id"]
        hostile.append(next((x["version"], x["versionCode"], x["error"]) for x in listed() if x["id"] == added))
        text = t.run("apks").stdout
        check("apks: no control characters from an APK", "1]0;x2J 2" in text and all(c.isprintable() or c == "\n" for c in text), text)
        t.run("delete-apk", added, "--yes")
    check("nor a version code that is no signed 64-bit number", hostile == [("1]0;x2J 2", 0x7fffffff << 32 | 5, None), ("1]0;x2J 2", None, None)], hostile)

    # The state folder is not a link to somewhere else.
    away = home.with_name("away")
    home.rename(away)
    home.symlink_to(away)
    said = [answer(cmd, given, *more)[0] for cmd, given, *more in (("add-apk", new), ("delete-apk", rows[1]["id"], "--yes"))]
    home.unlink()
    away.rename(home)
    check("a folder that is a link is refused", all(x["ok"] is False and x["error"].endswith("is a link") for x in said) and copies() == [rows[1]["id"]], said)

    # A copy that is deleted while its size is added up, as one that cannot be read.
    import kept_apks
    of, was = answer("add-apk", build("lib-3.apk", "3.0", 30))[0]["id"], kept_apks.room

    def unreadable(path):
        raise ValueError("cut short")

    def deleted(entry):
        size = was(entry)
        if entry.name == of:
            kept_apks.remove(home, of)
        return size
    shutil.rmtree(info.parent)
    try:
        kept_apks.room = deleted
        left = kept_apks.library(home, unreadable)[0]
    finally:
        kept_apks.room = was
    check("one that is deleted while they are listed is left out", [(x["id"], x["error"], x["bytes"]) for x in left] == [(rows[1]["id"], "cut short", os.path.getsize(new))], left)

    # A failure leaves the library as it was.
    r = t.run("create", "--json", given=json.dumps([{"apk": new}, {"apk": str(bad)}]))
    check("a create that is refused adds nothing", r.returncode == 1 and copies() == [rows[1]["id"]])

    # Sets of splits, and a copy somebody took apart.
    parts = tmp / "lib parts"
    parts.mkdir()
    shutil.copy(new, parts / "base.apk")
    with zipfile.ZipFile(parts / "vi.apk", "w") as z:
        z.writestr("AndroidManifest.xml", manifest("p.app", "config.vi"))
    of = answer("add-apk", str(parts))[0]["id"]
    row = next(x for x in listed() if x["id"] == of)
    check("a set of splits is one APK there", (row["files"], row["file"], row["version"]) == (2, "lib parts", "2.0 beta")
          and row["bytes"] == sum(f.stat().st_size for f in parts.iterdir()), row)
    (store / of / "more").write_text("more")
    shutil.rmtree(store / rows[1]["id"])
    (store / rows[1]["id"]).mkdir()
    (store / rows[1]["id"] / "lib-2.apk").write_text("cut")
    broken = {x["id"]: x for x in listed()}
    check("one that is not whole says so", broken[of]["error"] and broken[of]["apk"] is None and "cannot" not in str(broken[of]["bytes"])
          and broken[rows[1]["id"]]["error"] and len(broken) == 2, broken)
    r = answer("add-apk", new)[0]
    check("and the file added again mends it", r["ok"] and next(x for x in listed() if x["id"] == r["id"])["version"] == "2.0 beta", r)
    r = answer("delete-apk", *copies(), "--yes")
    check("all of them can be deleted, whole or not", all(x["ok"] for x in r) and copies() == [] and os.listdir(info.parent) == [], (r, os.listdir(info.parent)))


def holding(lock):
    """A process that has this lock, as an app has its data slot's."""
    p = subprocess.Popen([sys.executable, "-c", "import fcntl,sys,time; f=open(sys.argv[1],'w'); fcntl.lockf(f,fcntl.LOCK_EX);"
                          "print(1,flush=True); time.sleep(60)", str(lock)], stdout=subprocess.PIPE)
    p.stdout.readline()
    return p


@contextlib.contextmanager
def held(lock):
    p = holding(lock)
    try:
        yield
    finally:
        p.kill()
        p.communicate()


def plain_copy(tmp, t, home, iid):
    import kept_apks
    source, to, was = t.row(iid)["app"]["apk"], tmp / "plain.apk", kept_apks.clone
    kept_apks.clone = lambda *_: False
    try:
        kept_apks.copy(source, to)
    finally:
        kept_apks.clone = was
    same = kept_apks.digest(str(to)) == kept_apks.digest(source) and os.stat(to).st_mtime_ns == os.stat(source).st_mtime_ns
    os.unlink(to)
    return same


def phone_instances(t, tmp, home, state, new, refused, apk):
    """Simulated phone profiles on instances: generated, explicit, validated, stored, applied, kept across restore and absent from older files."""
    saved = lambda i: json.loads((home / i / "instance.json").read_text())
    def launch(i):
        lines = (state / "launches").read_text().splitlines() if (state / "launches").exists() else []
        return next((json.loads(x)["args"] for x in reversed(lines) if i in json.loads(x)["args"]), [])

    def luhn(s):
        total, dbl = 0, False
        for c in reversed(s):
            d = int(c)
            if dbl:
                d *= 2
                if d > 9: d -= 9
            total += d; dbl = not dbl
        return total % 10 == 0

    a, b = new(name="phone-one"), new(name="phone-two")
    pa, pb = saved(a)["phone"], saved(b)["phone"]
    check("a new instance stores a complete fictional phone profile", set(pa) == set(phone_profile.KEYS) and pa["sim"] is True
          and phone_profile.validate_saved(pa) == pa, pa)
    check("its generated values pass their checks", len(pa["imei"]) == 15 and luhn(pa["imei"]) and len(pa["imsi"]) == 15
          and pa["imsi"].startswith(pa["simOperator"]) and len(pa["iccid"]) in (19, 20)
          and luhn(pa["iccid"]) and pa["iccid"].startswith(phone_profile.iccid_prefix(pa["simCountryIso"]))
          and pa["networkOperator"] == pa["simOperator"], pa)
    check("two instances get different phone identities", len({pa["imei"], pb["imei"]}) == 2 and pa["imsi"] != pb["imsi"]
          and pa["iccid"] != pb["iccid"] and pa["meid"] != pb["meid"], (pa, pb))

    r = t.run("start", a, "--headless")
    check("the launcher is given every saved phone field", r.returncode == 0 and until(lambda: t.state(a) == "running")
          and " ".join(phone_profile.args(pa)) in " ".join(launch(a)), r.stderr)
    t.run("stop", a)
    until(lambda: t.state(a) == "stopped")
    first = launch(a)
    r = t.run("start", a, "--headless")
    check("reopening the instance keeps the same profile and options", r.returncode == 0 and until(lambda: t.state(a) == "running")
          and launch(a) == first and saved(a)["phone"] == pa, r.stderr)
    t.run("stop", a)
    until(lambda: t.state(a) == "stopped")

    # Backup and restore of the instance folder: the profile saved before comes back, changed profile is discarded.
    backup = tmp / "phone-backup"
    if backup.exists(): shutil.rmtree(backup)
    shutil.copytree(home / a, backup)
    r = t.run("set", a, "--json", "--phone", "imei=353885102021794", "--phone", "networkType=nr")
    changed = json.loads(r.stdout) if r.returncode == 0 else {}
    check("set changes the phone profile and keeps the other fields", r.returncode == 0 and changed.get("phone", {}).get("imei") == "353885102021794"
          and changed["phone"]["imsi"] == pa["imsi"] and changed["phone"]["networkType"] == "nr", r.stderr or r.stdout)
    shutil.rmtree(home / a)
    shutil.copytree(backup, home / a)
    r = t.run("start", a, "--headless")
    check("restoring the instance folder restores its phone profile", r.returncode == 0 and until(lambda: t.state(a) == "running")
          and saved(a)["phone"] == pa and " ".join(phone_profile.args(pa)) in " ".join(launch(a)), r.stderr)
    t.run("stop", a)
    until(lambda: t.state(a) == "stopped")

    # An older instance.json without phone still opens; its profile is derived from its id by the runtime.
    old = new(name="old-phone")
    m = saved(old)
    m.pop("phone")
    (home / old / "instance.json").write_text(json.dumps(m, indent=2, sort_keys=True) + "\n")
    slot = home.parent / "cache/data/p.app" / old
    slot.mkdir(parents=True, exist_ok=True)
    (slot / "kept.txt").write_text("kept")
    r = t.run("start", old, "--headless")
    opened = r.returncode == 0 and until(lambda: t.state(old) == "running")
    args = launch(old)
    check("an instance from before phone profiles opens without phone options, and its data stays", opened
          and "--phone" not in args and "--no-sim" not in args
          and (slot / "kept.txt").read_text() == "kept" and "phone" not in saved(old), (r.returncode, r.stderr, args))
    check("its list row has no phone until it is set", "phone" not in t.row(old))
    t.run("stop", old)
    until(lambda: t.state(old) == "stopped")

    # Explicit values from the command line and JSON, and no SIM.
    r = t.run("create", apk, "--name", "cli-phone", "--phone", "imei=353885102021794", "--phone", "networkType=nr",
              "--phone", "simOperatorName=Test Mobile", "--phone", "simCountryIso=us", "--phone", "simCountryIso=us")
    made = r.stdout.strip()
    if r.returncode == 0:
        m = saved(made)
        check("create --phone applies explicit fields and generates the rest", m["phone"]["imei"] == "353885102021794"
              and m["phone"]["networkType"] == "nr" and m["phone"]["simOperatorName"] == "Test Mobile"
              and m["phone"]["networkCountryIso"] == "us", m["phone"])
        t.run("delete", made, "--yes")
    else:
        check("create --phone applies explicit fields and generates the rest", False, r.stderr)

    r = t.run("create", apk, "--name", "no-sim-cli", "--no-sim")
    ns = r.stdout.strip()
    if r.returncode == 0:
        pn = saved(ns)["phone"]
        check("--no-sim saves a profile with no SIM fields", pn["sim"] is False and all(pn[k] == "" for k in phone_profile.SIM_FIELDS)
              and len(pn["imei"]) == 15 and luhn(pn["imei"]), pn)
        r = t.run("start", ns, "--headless")
        opened = r.returncode == 0 and until(lambda: t.state(ns) == "running")
        args = launch(ns)
        check("its launch tells the launcher --no-sim and no SIM fields", opened
              and "--no-sim" in args and "--phone" in args and not any(x.startswith("iccid=") or x.startswith("imsi=") for x in args), (r.returncode, r.stderr, args))
        t.run("stop", ns)
        t.run("delete", ns, "--yes")
    else:
        check("--no-sim saves a profile with no SIM fields", False, r.stderr)

    # Invalid options are refused before anything is written.
    before = (home / a / "instance.json").read_bytes()
    bads = [
        {"imei": "12345"}, {"imei": "352321127878224"}, {"imeiSv": "1"}, {"meid": "xyz"},
        {"iccid": "123"}, {"imsi": "123456789012345"}, {"simOperator": "310"}, {"simOperator": "12345"},
        {"simCountryIso": "USA"}, {"networkType": "wifi"}, {"phoneType": "wimax"},
        {"phoneNumber": "abc"}, {"sim": False, "iccid": "8944083749414971489"}, {"unknown": "x"},
    ]
    for bad in bads:
        refused({"apk": apk, "phone": bad}, f"phone {bad}")
    r = t.run("set", a, "--json", "--phone", "imei=352321127878224")
    check("set refuses an invalid phone and leaves instance.json alone", r.returncode != 0 and (home / a / "instance.json").read_bytes() == before
          and (t.row(a).get("error") or "").find("phone") == -1, r.stdout + r.stderr)
    r = t.run("set", a, "--json", "--phone", "bogus=1")
    check("set refuses an unknown phone field too", r.returncode != 0 and (home / a / "instance.json").read_bytes() == before, r.stdout + r.stderr)

    # Setting no SIM on an existing instance and back again.
    r = t.run("set", b, "--json", "--no-sim")
    pn = json.loads(r.stdout).get("phone", {}) if r.returncode == 0 else {}
    check("set --no-sim clears the SIM fields and keeps the device ones", r.returncode == 0 and pn.get("sim") is False
          and all(pn.get(k) == "" for k in phone_profile.SIM_FIELDS) and pn.get("imei") == pb["imei"], r.stderr or r.stdout)
    r = t.run("set", b, "--json", "--phone", "sim=true")
    p2 = json.loads(r.stdout).get("phone", {}) if r.returncode == 0 else {}
    check("and sim=true gives it a SIM again", r.returncode == 0 and p2.get("sim") is True and len(p2.get("imsi", "")) == 15
          and p2.get("imei") == pb["imei"], r.stderr or r.stdout)
    r = t.run("set", b, "--json", "--phone", "simOperator=310260")
    p3 = json.loads(r.stdout).get("phone", {}) if r.returncode == 0 else {}
    check("set changes a carrier and its dependent fields cleanly", r.returncode == 0 and p3.get("simOperator") == "310260"
          and p3.get("networkOperator") == "310260" and p3.get("simCountryIso") == "us"
          and p3.get("networkCountryIso") == "us" and p3.get("imsi", "").startswith("310260")
          and p3.get("imei") == pb["imei"], r.stderr or r.stdout)

    t.run("delete", a, b, old, "--yes")


def native_settings(t, tmp, home, state, new, refused):
    """Translated libraries and /proc/self/maps: an app's own by its package, an instance's own before them, no other app's."""
    known, settings = next(iter(instance.KNOWN_APPS.items()))
    apk = str(tmp / "known.apk")
    with zipfile.ZipFile(apk, "w") as z:
        z.writestr("AndroidManifest.xml", manifest(known))

    launches = lambda: [l for l in (json.loads(x)["args"] for x in (state / "launches").read_text().splitlines())]

    def launched(iid):
        before = len(launches())
        t.run("start", iid, "--headless")
        args = until(lambda: launches()[before:])[0]
        until(lambda: t.state(iid) not in ("opening", "running"))
        return [args[i + 1] for i, x in enumerate(args) if x == "--translate-library"], "--proc-maps" in args

    saved = lambda i: json.loads((home / i / "instance.json").read_text())
    a, plain = new(apk=apk, name="refuses"), new(name="refuses")  # "refuses": the launch only says what it was given
    check("an app that is known gets its settings, saved nowhere", launched(a) == (settings["translate"], True)
          and "native" not in saved(a) and t.row(a)["native"] == settings, launched(a))
    check("another app gets none", launched(plain) == ([], False) and "native" not in saved(plain) and "native" not in t.row(plain), launched(plain))
    r = t.run("set", a, "--translate-library", "none")
    check("an instance can have none of them, and the other setting still", r.returncode == 0 and launched(a) == ([], True)
          and saved(a)["native"] == {"translate": []}, (r.stderr, saved(a)))
    t.run("set", a, "--proc-maps", "off", "--translate-library", "libone.so", "--translate-library", "libtwo.so")
    check("or others", launched(a) == (["libone.so", "libtwo.so"], False), launched(a))
    r = t.run("set", a, "--proc-maps", "off", "--apk", apk)
    check("they are given with a new APK too", r.returncode == 0 and saved(a)["native"] == {"translate": ["libone.so", "libtwo.so"], "procMaps": False},
          (r.stderr, saved(a)))
    # another command saves the other setting after the new APK was taken in hand and before it is recorded
    was, instance.ctl.STATE = instance.ctl.STATE, str(home.parent)
    take, instance.take_apk = instance.take_apk, lambda d, m, *x, **k: (instance.edit(a, {}, None, (["libother.so"], None)), take(d, m, *x, **k))[1]
    try:
        instance.replace_apk(a, apk, {}, None, (None, "on"))
    finally:
        instance.take_apk, instance.ctl.STATE = take, was
    check("and take nothing back that another command saved meanwhile", saved(a)["native"] == {"translate": ["libother.so"], "procMaps": True}, saved(a))
    t.run("set", a, "--proc-maps", "default", "--translate-library", "default")
    check("and the app's again", launched(a) == (settings["translate"], True) and "native" not in saved(a), saved(a))
    t.run("set", plain, "--translate-library", "libone.so")
    check("one of another app can be given some", launched(plain) == (["libone.so"], False), launched(plain))
    r = t.run("set", plain, "--apk", apk)
    check("and does not become the known app", r.returncode == 1 and launched(plain) == (["libone.so"], False), r.stderr)
    for bad in ({"translate": "libone.so"}, {"translate": ["../libone.so"]}, {"translate": ["a,b.so"]}, {"procMaps": 1}, {"other": 1}, ["x"]):
        refused({"apk": apk, "native": bad}, f"native {bad}")
    refused({"apk": apk, "identitySeed": "default"}, "an identity seed from outside")
    check("--translate-library takes no path", t.run("set", a, "--translate-library", "/x/libone.so").returncode == 1)
    t.run("delete", a, plain, "--yes")


def tree(top):
    """All there is in a folder, by name, but for its lock files."""
    return app_data.manifest(top) if top.is_dir() else None


def make_data(slot, device, browser):
    """An app's data with what a plain copy loses."""
    (slot / "files/closed").mkdir(parents=True)
    (slot / "databases").mkdir()
    (slot / "files/closed/key").write_bytes(b"\0key")
    os.chmod(slot / "files/closed/key", 0o400)
    os.symlink(str(slot / "files/closed/key"), slot / "files/link")
    os.symlink("closed", slot / "files/near")
    with contextlib.closing(sqlite3.connect(slot / "databases/a.db")) as db:
        db.execute("PRAGMA journal_mode=WAL")
        db.execute("CREATE TABLE t(x)")
        db.execute("INSERT INTO t VALUES ('kept')")
        db.commit()
        for end in ("", "-wal"):  # as a killed app leaves it: the last commit is in the -wal
            shutil.copyfile(slot / f"databases/a.db{end}", slot / f"databases/b.db{end}")
    os.utime(slot / "databases/b.db", (1_600_000_000, 1_600_000_000))
    os.chmod(slot / "files/closed", 0o500)
    device.mkdir(exist_ok=True)
    (device / "settings.properties").write_text("#x\nsecure/android_id=0123456789abcdef\nglobal/a=b\n")
    (device / "boot.properties").write_text("count=3\n")
    browser.mkdir(parents=True, exist_ok=True)
    (browser / "cookies").write_text("cookie")


def reads(db):
    """A database's rows, from a copy: opening one changes it."""
    with tempfile.TemporaryDirectory() as d:
        for end in ("", "-wal"):
            if Path(f"{db}{end}").exists():
                shutil.copyfile(f"{db}{end}", f"{d}/db{end}")
        with contextlib.closing(sqlite3.connect(f"{d}/db")) as c:
            return c.execute("SELECT x FROM t").fetchall()


def cut_off(t, home, state, new):
    """Ctrl-C of a `backup` or `restore`, a `delete` while files are pushed, and a restore killed in the middle of a move."""
    iid, other = new(name="cut off"), new(name="cut off too")
    d, photo = home / iid, state.parent / "pushed late.jpg"
    photo.write_bytes(b"photo")
    lives = {i: {"slot": state / "cache/data/p.app" / i, "slot.device": state / f"cache/data/p.app/{i}.device",
                 "browser": state / "browser/p.app" / i} for i in (iid, other)}
    live = lives[iid]
    now = lambda: {(i, n): tree(p) for i, parts in lives.items() for n, p in parts.items()}
    for i, parts in lives.items():
        make_data(*parts.values())
        (parts["slot"] / "sealed").mkdir()
        (parts["slot"] / "sealed/a").write_text("a")
        os.chmod(parts["slot"] / "sealed", 0o500)
        for part in ("slot", "slot.device"):
            (parts[part] / ".lock").touch()  # as a launch leaves them: making one changes its folder's time
        t.run("backup", i)
        (parts["slot"] / "saved").write_text("later")
    before = now()
    reached, go_on = state.parent / "reached", state.parent / "go on"
    # An instance.py that says when it has got to a place, and stays there if asked to.
    patched = lambda body: f"""import os, signal, sys, time
sys.path.insert(0, {str(ROOT / "scripts")!r})
import app_data, instance, media_push
signal.signal(signal.SIGINT, signal.default_int_handler)  # a check run in the background ignores it
def reach():
    open({str(reached)!r}, "w").close()
def wait():
    reach()
    while not os.path.exists({str(go_on)!r}):
        time.sleep(0.02)
{body}
sys.exit(instance.main(sys.argv[1:]))
"""

    def begin(body, *args):
        for f in (reached, go_on):
            f.unlink(missing_ok=True)
        return subprocess.Popen([sys.executable, "-B", "-c", patched(body), *t.cmd[3:], *args], env=t.env,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)

    def end(p):
        go_on.write_text("")
        out, err = p.communicate(timeout=60)
        return p.returncode, out, err

    waiting = """lock = instance.data_lock
def told(d, how):
    reach()
    return lock(d, how)
instance.data_lock = told"""
    for sig in (signal.SIGINT, signal.SIGTERM):
        pushing = os.open(d / "push.lock", os.O_RDWR | os.O_CREAT, 0o600)
        fcntl.flock(pushing, fcntl.LOCK_SH)  # as a push under way holds it
        try:
            p = begin(waiting, "restore", iid, other, "--yes")
            until(reached.exists)
            p.send_signal(sig)
            gone = until(lambda: p.poll() is not None)
        finally:
            os.close(pushing)
        code, out, err = end(p)
        check(f"{sig.name} while a restore waits for a push ends it, with nothing written, also of the next instance",
              gone and code == 130 and "cancelled" in err and now() == before, (gone, code, out, err))

    # The first of two is done when the cancel arrives: it is named.
    second = f"""lock = instance.data_lock
def told(d, how):
    if d.name == {other!r}:
        reach()
    return lock(d, how)
instance.data_lock = told"""
    pushing = os.open(home / other / "push.lock", os.O_RDWR | os.O_CREAT, 0o600)
    fcntl.flock(pushing, fcntl.LOCK_SH)
    try:
        p = begin(second, "backup", iid, other)
        until(reached.exists)
        p.send_signal(signal.SIGINT)
        gone = until(lambda: p.poll() is not None)
    finally:
        os.close(pushing)
    code, out, err = end(p)
    check("a cancelled backup of two names the one that was done",
          gone and code == 130 and f"already done: {iid}" in err and other not in err, (gone, code, out, err))
    before = now()

    # Halfway through the exchange; a second Ctrl-C as the old data is taken back does not cut that short.
    writing = """move, moves = app_data.move, []
def held(source, to):
    moves.append(source)
    if len(moves) == 3:
        wait()
    elif len(moves) > 3:
        os.kill(os.getpid(), signal.SIGINT)
    move(source, to)
app_data.move = held"""
    p = begin(writing, "restore", iid, "--yes")
    until(reached.exists)
    p.send_signal(signal.SIGINT)
    gone = until(lambda: p.poll() is not None)
    code, out, err = end(p)
    check("Ctrl-C while a restore writes takes back what it did", gone and code == 130 and now() == before
          and sorted(n for n in os.listdir(d) if n.startswith(("backup", "restore"))) == ["backup"],
          (gone, code, out, err, os.listdir(d)))

    # A signal that arrives once the new data is in its place comes too late: it says that all is done, not "cancelled".
    for what, last in (("backup", "backup"), ("restore", "restore.done")):
        committed = f"""rename = os.rename
def held(source, to, *a, **k):
    rename(source, to, *a, **k)
    if os.path.basename(os.fspath(to)) == {last!r}:
        wait()
os.rename = held"""
        for sig in (signal.SIGINT, signal.SIGTERM):
            (live["slot"] / "saved").write_text(f"{what} {sig.name}")
            wanted = tree(live["slot"]) if what == "backup" else tree(d / "backup" / "slot")
            p = begin(committed, what, iid, "--json", *["--yes"] * (what == "restore"))
            until(reached.exists)
            p.send_signal(sig)
            code, out, err = end(p)
            got = tree(d / "backup" / "slot") if what == "backup" else tree(live["slot"])
            check(f"{sig.name} once a {what} is committed says it is done, not cancelled, and nothing is left over",
                  code == 0 and "came too late" in err and "cancelled" not in err and '"ok": true' in out and got == wanted
                  and sorted(n for n in os.listdir(d) if n.startswith(("backup", "restore"))) == ["backup"],
                  (code, out, err, os.listdir(d)))

        # Of two, the first is done and the second is not started.
        first = f"""rename = os.rename
def held(source, to, *a, **k):
    rename(source, to, *a, **k)
    if os.path.basename(os.fspath(to)) == {last!r}:
        os.kill(os.getpid(), signal.SIGINT)
os.rename = held"""
        untouched = {k: v for k, v in now().items() if k[0] == other}
        code, out, err = end(begin(first, what, iid, other, *["--yes"] * (what == "restore")))
        check(f"a {what} of two cancelled as the first one is committed names it and leaves the other",
              code == 130 and f"cancelled; already done: {iid}" in err and other not in err
              and {k: v for k, v in now().items() if k[0] == other} == untouched, (code, out, err))
    before = now()

    # Killed between the two halves of moving a read-only folder: it has its owner's write bit then.
    for after in (False, True):
        dies = f"""rename = os.rename
def cut(source, to, *a, **k):
    if os.path.basename(os.fspath(source)) == "sealed":
        if {after}:
            rename(source, to, *a, **k)
        os._exit(9)
    rename(source, to, *a, **k)
os.rename = cut"""
        code, out, err = end(begin(dies, "restore", iid, "--yes"))
        r = t.run("backup", iid)  # which takes it back first, as anything does that comes next
        check(f"a restore killed {'after' if after else 'before'} it renamed a read-only folder leaves its mode",
              code == 9 and r.returncode == 0 and now() == before, (code, r.stderr, stat.S_IMODE(os.lstat(live["slot"] / "sealed").st_mode)))

    # A data folder that cannot be listed as it is: a restore opens it up first.
    mode = stat.S_IMODE(os.lstat(live["slot"]).st_mode)
    os.chmod(live["slot"], 0o300)
    r = t.run("restore", iid, "--yes")
    os.chmod(live["slot"], mode)
    check("a restore into a folder that cannot be read", r.returncode == 0, (r.returncode, r.stderr))

    # A push under way: what it wrote after a delete would be left with no instance.
    pushing = """real = media_push.to_storage
def held(*given):
    wait()
    return real(*given)
media_push.to_storage = held"""
    refused = """lock = instance.data_lock
def told(d, how):
    try:
        return lock(d, how)
    except BlockingIOError:
        reach()
        raise
instance.data_lock = told"""
    left = lambda: sorted(os.listdir(state / "cache/data/p.app"))
    p = begin(pushing, "push", "--json", iid, str(photo))
    try:
        until(reached.exists)
        r = t.run("delete", iid, "--yes")
        check("delete refuses while files are pushed, and leaves all of it",
              r.returncode == 1 and "being copied into it" in r.stderr and d.is_dir() and live["slot"].is_dir(), (r.returncode, r.stderr))
    finally:
        code, out, err = end(p)
    check("and the push ends well", code == 0, (out, err))
    pushed = os.open(d / "push.lock", os.O_RDWR | os.O_CREAT, 0o600) if d.is_dir() else None
    if pushed is not None:
        fcntl.flock(pushed, fcntl.LOCK_SH)
    try:
        p = begin(refused, "delete", iid, "--yes")
        until(reached.exists, 10)
        # While it waits, the instance is as closed as it was: it has not taken the lock of a launch.
        held_run = []
        for _ in range(20):
            fd = os.open(d / "run.lock", os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)  # not in the way of the delete's own look
            except BlockingIOError:
                held_run.append(True)
            finally:
                os.close(fd)
            time.sleep(0.02)
        row = t.row(iid)
        check("a delete that waits for a push leaves the instance stopped, not running",
              row["state"] == "stopped" and not held_run, (row["state"], len(held_run)))
    finally:
        if pushed is not None:
            os.close(pushed)
    code, out, err = end(p)
    check("a delete waits for a push that ends soon, and nothing is left",
          reached.exists() and code == 0 and not d.exists() and not any(n.startswith(iid) for n in left()), (code, err, left()))
    t.run("delete", other, "--yes")


UNWRITABLE = "cannot be written to (it is read-only or locked), so nothing is deleted"


def delete_races(t, home, state, new):
    """A `delete` that a `start`, a `backup` or a second `delete` runs into, and one that was cut short. Each moment that
    chance would seldom hit is forced."""
    tmp = state.parent
    at = lambda name: tmp / f"delete race {name}"
    head = f"""import os, sys, time
sys.path.insert(0, {str(ROOT / "scripts")!r})
import ctl, instance
def reach(name):
    open({str(at(""))!r} + name, "w").close()
def wait(name):
    while not os.path.exists({str(at(""))!r} + name):
        time.sleep(0.02)
"""

    def begin(body, *args):
        return subprocess.Popen([sys.executable, "-B", "-c", head + body + "\nsys.exit(instance.main(sys.argv[1:]))", *t.cmd[3:], *args],
                                env=t.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)

    def end(p):
        err = p.communicate(timeout=60)[1]
        return p.returncode, err

    def clear():
        for f in tmp.glob("delete race *"):
            f.unlink()

    def left(iid):
        return sorted(str(p.relative_to(home)) for p in home.glob(f"*{iid}*/**/*")) + [p.name for p in home.glob(f"*{iid}*")]

    # The delete stops at the last step: the folder is empty, its locks and instance.json gone with the rest.
    halfway = """rmdir = os.rmdir
def stop(path, *a, **k):
    p = instance.Path(os.fsdecode(path))
    if p.parent == instance.root() and p.name.endswith(IID):
        reach("halfway")
        wait("finish")
    return rmdir(path, *a, **k)
os.rmdir = stop"""
    # The other command stops after it read instance.json, before it takes run.lock.
    looked = """lock = instance.run_lock
def late(d):
    reach("looked")
    wait("go on")
    return lock(d)
instance.run_lock = late"""
    for args in (["start", None, "--headless"], ["backup", None]):
        clear()
        iid = new(name="raced")
        args[1] = iid
        other = begin(looked, *args)
        try:
            until(at("looked").exists)
            deleting = begin(f"IID = {iid!r}\n" + halfway, "delete", iid, "--yes")
            until(lambda: at("halfway").exists() or deleting.poll() is not None)
            at("go on").touch()
            code, err = end(other)
        finally:
            at("go on").touch()
            at("finish").touch()
        done = end(deleting)
        check(f"a `{args[0]}` that a `delete` overtakes says the instance is gone, and the delete takes all of it",
              code == 1 and f"no instance {iid}" in err and done[0] == 0 and left(iid) == [], (code, err, done, left(iid)))

    # It stops at its last steps instead, with all of its locks held.
    clear()
    iid = new(name="raced")
    deleting = begin("""shells = instance.ctl.remove_tree
def stop(path):
    if instance.Path(path).name.endswith(IID):
        reach("holding")
        wait("finish")
    return shells(path)
ctl.remove_tree = stop""".replace("IID", repr(iid)), "delete", iid, "--yes")
    try:
        until(lambda: at("holding").exists() or deleting.poll() is not None)
        said = [t.run(*x) for x in (("start", iid, "--headless"), ("backup", iid), ("delete", iid, "--yes"))]
    finally:
        at("finish").touch()
    done = end(deleting)
    check("and so do a `start`, a `backup` and a second `delete` that come later",
          all(r.returncode == 1 and f"no instance {iid}" in r.stderr for r in said) and done[0] == 0 and left(iid) == [],
          ([(r.returncode, r.stderr) for r in said], done, left(iid)))

    # Killed there: the next delete goes on with it.
    clear()
    iid = new(name="cut")
    deleting = begin(f"IID = {iid!r}\n" + halfway, "delete", iid, "--yes")
    until(lambda: at("halfway").exists() or deleting.poll() is not None)
    deleting.kill()
    deleting.communicate(timeout=60)
    r = t.run("delete", iid, "--yes")
    check("a delete that was killed while it took the folder is finished by the next", r.returncode == 0 and left(iid) == [],
          (r.returncode, r.stderr, left(iid)))

    # What a delete of an earlier version left: a folder with lock files and no instance.json.
    iid = new(name="half")
    for name in ("run.lock", "push.lock"):
        (home / iid / name).touch()
    (home / iid / "instance.json").unlink()
    with held_flock(home / iid / "run.lock"):
        r = t.run("delete", iid, "--yes")
    check("a half deleted instance that something holds is left", r.returncode == 1 and (home / iid).is_dir(), r.stderr)
    r = t.run("delete", iid, "--yes")
    check("a half deleted instance is deleted", r.returncode == 0 and left(iid) == [], (r.returncode, r.stderr, left(iid)))

    # Without instance.json and with data left, it is no delete's leftover: nothing is deleted.
    for what in ("cache/data/p.app/{}", "cache/data/p.app/{}.device", "browser/p.app/{}", "instances/{}/backup",
                 "instances/{}/avd", "instances/{}/restore.old"):
        iid = new(name="lost")
        kept = state / what.format(iid) / "kept"
        kept.parent.mkdir(parents=True)
        kept.write_text("x")
        (home / iid / "instance.json").unlink()
        r = t.run("delete", iid, "--yes")
        check(f"a delete without instance.json leaves all while there is {what.format('ID')}",
              r.returncode == 1 and kept.exists() and (home / iid).is_dir()
              and "instance.json is missing" in r.stderr and str(kept.parent) in r.stderr, (r.returncode, r.stderr))
        shutil.rmtree(kept.parent, ignore_errors=True)
        r = t.run("delete", iid, "--yes")
        check("and takes the folder once that is gone", r.returncode == 0 and left(iid) == [], (r.returncode, r.stderr, left(iid)))

    # Cut short by a signal, an instance is whole or gone, and the next delete takes what is left.
    def filled():
        iid = new(name="cut")
        parts = [state / "cache/data/p.app" / iid, state / "cache/data/p.app" / f"{iid}.device", state / "browser/p.app" / iid,
                 home / iid / "backup"]
        for p in parts:
            p.mkdir(parents=True)
            (p / "kept").write_text("x")
        return iid, parts

    stop_at = """real = instance.MODULE.NAME
def stop(*a, **k):
    if WHEN:
        reach("cut")
        wait("finish")
    return real(*a, **k)
instance.MODULE.NAME = stop"""
    before = stop_at.replace("instance.MODULE.NAME", "os.rename").replace("WHEN", "str(a[1]).endswith(instance.DELETED + IID)")
    amid = (stop_at.replace("instance.MODULE.NAME", "ctl.remove_tree")
            .replace("WHEN", "instance.Path(a[0]).name == IID + '.device'"))
    for sig, hook in itertools.product((signal.SIGTERM, signal.SIGKILL), (before, amid)):
        clear()
        iid, parts = filled()
        whole = hook is before
        deleting = begin(f"IID = {iid!r}\n" + hook, "delete", iid, "--yes")
        until(lambda: at("cut").exists() or deleting.poll() is not None)
        deleting.send_signal(sig)
        deleting.communicate(timeout=60)
        listed = [r["id"] for r in t.rows()]
        if whole:
            good = iid in listed and all((p / "kept").exists() for p in parts)
        else:
            r = t.run("start", iid, "--headless")
            good = iid not in listed and r.returncode == 1 and f"no instance {iid}" in r.stderr
        check(f"a delete ended by {sig.name} {'before it began' if whole else 'as it removed the data'} leaves the instance "
              f"{'whole' if whole else 'gone'}", at("cut").exists() and good, (iid in listed, left(iid)))
        r = t.run("delete", iid, "--yes")
        check("and the next delete takes its data slot, its browser and its folder", r.returncode == 0 and left(iid) == []
              and not any(p.exists() for p in parts), (r.returncode, r.stderr, left(iid), [str(p) for p in parts if p.exists()]))

    # A leftover's data goes too when another instance is deleted, but not while something holds it. A delete cut
    # short after the data slot leaves only the folder beside it, whose lock is then the one that says so.
    for of, what in ((0, "data is"), (1, "settings and storage alone are")):
        clear()
        iid, parts = filled()
        os.rename(home / iid, home / f".deleted-{iid}")
        if of:
            shutil.rmtree(parts[0])
        kept = parts[of:3]
        (parts[of] / ".lock").touch()
        holder = begin(f"import fcntl\nfd = os.open({str(parts[of] / '.lock')!r}, os.O_RDWR)\nfcntl.lockf(fd, fcntl.LOCK_EX)\n"
                       "reach('held')\nwait('finish')\nsys.exit(0)")
        try:
            until(at("held").exists)
            t.run("delete", new(name="other"), "--yes")
            check(f"a leftover whose {what} in use is left", all(p.exists() for p in kept), left(iid))
            r = t.run("delete", iid, "--yes")
            check("and its own delete says in words that it is in use", r.returncode == 1 and "Errno" not in r.stderr
                  and f"{iid}: what is left of its data is in use, so nothing is deleted" in r.stderr
                  and all(p.exists() for p in kept), (r.returncode, r.stderr))
        finally:
            at("finish").touch()
            holder.communicate(timeout=60)
        t.run("delete", new(name="other"), "--yes")
        check("and goes with the next delete of any instance", left(iid) == [] and not any(p.exists() for p in parts), left(iid))

    # A folder that something of the instance has to leave cannot be written: nothing of it is deleted. An earlier delete
    # emptied what it could and then failed on the folder itself.
    for where in ("instances", "cache/data/p.app", "browser/p.app"):
        iid, parts = filled()
        locked = home if where == "instances" else state / where
        mode = stat.S_IMODE(os.lstat(locked).st_mode)
        locked.chmod(0o500)
        try:
            r = t.run("delete", iid, "--yes")
        finally:
            locked.chmod(mode)
        check(f"a delete with {where} read-only says so and deletes nothing",
              r.returncode == 1 and f"{locked} {UNWRITABLE}" in r.stderr and "Errno" not in r.stderr
              and (home / iid / "instance.json").is_file() and all((p / "kept").exists() for p in parts),
              (r.stderr, [str(p) for p in parts if not (p / "kept").exists()]))
        # The same of what a delete that was cut short left: the next one, of this id or of another, leaves it whole.
        os.rename(home / iid, home / f".deleted-{iid}")
        locked.chmod(0o500)
        try:
            r = t.run("delete", iid, "--yes")
        finally:
            locked.chmod(mode)
        left_over = [p for p in parts[:3]] + [home / f".deleted-{iid}" / "backup"]
        check(f"and so does finishing one with {where} read-only",
              r.returncode == 1 and UNWRITABLE in r.stderr and all((p / "kept").exists() for p in left_over),
              (r.stderr, [str(p) for p in left_over if not (p / "kept").exists()]))
        r = t.run("delete", iid, "--yes")
        check("which the next delete does once it can be written", r.returncode == 0 and left(iid) == []
              and not any(p.exists() for p in parts), (r.returncode, r.stderr, left(iid)))

    # The instance's own folder read-only, or locked (`chflags uchg`, a Mac's): said in words, before a lock file is made.
    lockers = [("read-only", lambda p: p.chmod(0o500), lambda p: p.chmod(0o700))]
    if sys.platform == "darwin":
        lockers.append(("locked", lambda p: os.chflags(p, stat.UF_IMMUTABLE), lambda p: os.chflags(p, 0)))
    for how, lock, unlock in lockers:
        iid, parts = filled()
        lock(home / iid)
        try:
            r = t.run("delete", iid, "--yes")
        finally:
            unlock(home / iid)
        check(f"a delete of an instance whose folder is {how} says so and deletes nothing",
              r.returncode == 1 and f"{home / iid} {UNWRITABLE}" in r.stderr and "Errno" not in r.stderr
              and all((p / "kept").exists() for p in parts), (r.returncode, r.stderr))
        t.run("delete", iid, "--yes")

    # A half deleted instance goes the way of an Android emulator instance's delete, which asks the same first.
    iid = new(name="half")
    (home / iid / "instance.json").unlink()
    home.chmod(0o500)
    try:
        r = t.run("delete", iid, "--yes")
    finally:
        home.chmod(0o700)
    check("a delete of a folder alone, where it cannot leave instances/, says so and leaves it as it was",
          r.returncode == 1 and f"{home} {UNWRITABLE}" in r.stderr and "Errno" not in r.stderr and (home / iid).is_dir()
          and not (home / iid / "copy.lock").exists(), (r.returncode, r.stderr, left(iid)))
    t.run("delete", iid, "--yes")

    # A leftover whose id has an instance again: what is found by the id is that instance's.
    clear()
    iid, parts = filled()
    gone = home / f".deleted-{iid}"
    shutil.copytree(home / iid, gone)
    t.run("delete", new(name="other"), "--yes")
    check("a delete of another instance leaves the data of an id that has an instance, whatever was left under that id",
          (home / iid / "instance.json").is_file() and all((p / "kept").exists() for p in parts) and (gone / "backup/kept").exists(),
          (left(iid), [str(p) for p in parts if not (p / "kept").exists()]))
    r = t.run("delete", iid, "--yes")
    check("and the delete of that instance takes the leftover with it", r.returncode == 0 and left(iid) == []
          and not any(p.exists() for p in parts), (r.returncode, r.stderr, left(iid)))

    # Two deletes that wait for one push.
    clear()
    iid = new(name="pushed into")
    pushing = os.open(home / iid / "push.lock", os.O_RDWR | os.O_CREAT, 0o600)
    fcntl.flock(pushing, fcntl.LOCK_SH)
    waiting = """lock, seen = instance.data_lock, []
def told(d, how):
    if seen:  # the second time it asks, the push has ended for it
        wait(NAME + " goes")
    seen.append(1)
    try:
        return lock(d, how)
    finally:
        reach(NAME)  # after the first try, which the push refused
instance.data_lock = told"""
    try:
        both = [begin(f"NAME = {n!r}\n" + waiting, "delete", iid, "--yes") for n in ("first", "second")]
        until(lambda: at("first").exists() and at("second").exists())
    finally:
        os.close(pushing)
    at("first goes").touch()
    first = end(both[0])
    at("second goes").touch()
    second = end(both[1])
    check("of two deletes that waited for a push, the second says in words that the instance is gone",
          first[0] == 0 and second[0] == 1 and f"no instance {iid}" in second[1] and "Errno" not in second[1], (first, second))


@contextlib.contextmanager
def held_flock(path):
    fd = os.open(path, os.O_RDWR)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield
    finally:
        os.close(fd)


def backups(t, home, state, new):
    """`backup` and `restore` of an instance's data, and what an interrupted restore leaves."""
    sys.path.insert(0, str(ROOT / "scripts"))
    import app_data
    iid = new(name="kept")
    d = home / iid
    live = {"slot": state / "cache/data/p.app" / iid, "slot.device": state / f"cache/data/p.app/{iid}.device", "browser": state / "browser/p.app" / iid}
    now = lambda: {n: tree(p) for n, p in live.items()}
    r = t.run("backup", iid)
    check("one that was never opened has nothing to back up", r.returncode == 1 and "never opened" in r.stderr and not (d / "backup").exists(), r.stderr)
    t.run("start", iid, "--headless")
    until(lambda: t.state(iid) == "running")
    r = t.run("backup", iid)
    check("one that is open is not backed up", r.returncode == 1 and "stop it first" in r.stderr, r.stderr)
    t.run("stop", iid)
    until(lambda: t.state(iid) == "stopped")
    make_data(*live.values())
    # Names like a lock's that are the app's own: only apksim's lock files stay out of a copy.
    for part in ("slot", "slot.device"):
        (live[part] / ".lockdir").mkdir()
        (live[part] / ".lockdir/a").write_text("a")
    (live["slot"] / ".lockfile").write_text("mine")
    r = t.run("restore", iid, "--yes", "--json")
    check("nothing to restore without a backup, said with a code", r.returncode == 1 and json.loads(r.stdout)[0]["code"] == "no-backup", r.stdout)
    first = now()
    r = t.run("backup", iid)
    check("a backup changes nothing, and the row says when", r.returncode == 0 and now() == first and time.time() - t.row(iid)["backup"] < 60
          and sorted(os.listdir(d / "backup")) == ["about.json", "browser", "slot", "slot.device"], r.stderr)
    check("the app's own names that start like a lock's are in it, apksim's lock files are not",
          (d / "backup/slot/.lockdir/a").read_text() == "a" and (d / "backup/slot.device/.lockdir/a").is_file()
          and (d / "backup/slot/.lockfile").read_text() == "mine" and not (d / "backup/slot/.lock").exists(), os.listdir(d / "backup/slot"))

    while_copied(t, iid, state.parent)
    check("a copy that ran to its end, or was killed, leaves the data as it was", now() == first)

    def spoil():
        shutil.rmtree(live["slot"] / ".lockdir")
        (live["slot"] / ".lockfile").unlink()
        (live["slot"] / ".lock-later").write_text("later")
        (live["slot"] / "files/near").unlink()
        (live["slot"] / "saved").write_text("later")
        (live["browser"] / "cookies").unlink()
        if sys.platform == "linux":
            os.setxattr(live["slot"], "user.later", b"1")
        else:
            subprocess.run(["xattr", "-w", "user.later", "1", str(live["slot"])], check=True)

    spoil()
    later = now()
    check("restore wants --yes", t.run("restore", iid).returncode == 2 and now() == later)
    with held(live["slot"] / ".lock"):
        r = t.run("restore", iid, "--yes")
    check("and that nobody uses the data", r.returncode == 1 and now() == later, r.stderr)
    # Before and after every move of a restore, another process finds the slot taken, as a launch by hand would.
    script = state.parent / "looking.py"
    script.write_text(f"""import os, subprocess, sys
sys.path.insert(0, {str(ROOT / "scripts")!r})
import app_data, instance
move = app_data.move
def look():
    tried = subprocess.run([sys.executable, "-B", "-c", "import sys; sys.path.insert(0, sys.argv[1]); import ctl; ctl.hold(sys.argv[2])",
                            {str(ROOT / "scripts")!r}, {str(live["slot"])!r}], capture_output=True)
    if tried.returncode == 0 or b"BlockingIOError" not in tried.stderr:
        sys.exit("the slot is free during a restore")
    if not os.path.isfile({str(live["slot"] / ".lock")!r}):
        sys.exit("the lock file left its place")
def looking(source, to):
    look(); move(source, to); look()
app_data.move = looking
sys.exit(instance.main(sys.argv[1:]))
""")
    r = Tool([sys.executable, "-B", str(script), *t.cmd[3:]], t.env).run("restore", iid, "--yes")
    check("and holds the slot's lock where it is all the while", r.returncode == 0 and now() == first, r.stderr)
    spoil()
    # The first move fails, with the slot's folder one that its owner cannot write to.
    failing = state.parent / "failing.py"
    failing.write_text(f"""import errno, sys
sys.path.insert(0, {str(ROOT / "scripts")!r})
import app_data, instance
move, moves = app_data.move, []
def fail(source, to):
    moves.append(source)
    if len(moves) == 1:
        raise OSError(errno.EIO, "injected")
    move(source, to)
app_data.move = fail
sys.exit(instance.main(sys.argv[1:]))
""")
    os.chmod(live["slot"], 0o500)
    before = now()
    r = Tool([sys.executable, "-B", str(failing), *t.cmd[3:]], t.env).run("restore", iid, "--yes")
    check("one that fails halfway leaves the folders' modes and times too", r.returncode != 0 and now() == before, r.stderr)
    os.chmod(live["slot"], 0o700)
    r = t.run("restore", iid, "--yes")
    check("it brings all of it back: content, mode, time, links", r.returncode == 0 and now() == first, r.stderr)
    check("and leaves nothing beside the backup", sorted(n for n in os.listdir(d) if n.startswith(("backup", "restore"))) == ["backup"], os.listdir(d))
    spoil()
    later = now()
    key = d / "backup/slot/files/closed/key"
    os.chmod(key, 0o600)
    key.write_bytes(b"\0KEY")
    r = t.run("restore", iid, "--yes")
    check("a damaged backup is not put back", r.returncode == 1 and "damaged" in r.stderr and now() == later, r.stderr)
    r = t.run("backup", iid)
    check("the next backup takes its place", r.returncode == 0 and tree(d / "backup/slot") == later["slot"], r.stderr)
    # A restore that was killed halfway: one part exchanged, one with its old half moved out, one new.
    (d / "restore.old").mkdir()
    (d / "restore.old/about.json").write_text(json.dumps({"had": ["slot", "slot.device"], "roots": {}}))
    (d / "restore.old/slot").mkdir()
    app_data.shift(live["slot"], d / "restore.old/slot")
    (d / "restore.old/slot.out").touch()
    make_data(live["slot"], live["slot"].with_name("other.device"), live["browser"].with_name("other"))
    (d / "restore.old/slot.device").mkdir()
    os.rename(live["slot.device"] / "boot.properties", d / "restore.old/slot.device/boot.properties")
    r = t.run("start", iid, "--headless")
    until(lambda: t.state(iid) == "running")
    t.run("stop", iid)
    got = now()
    check("one that was cut short is taken back at the next start", r.returncode == 0 and got["browser"] is None
          and got["slot"]["files/closed/key"] == later["slot"]["files/closed/key"] and "boot.properties" in got["slot.device"]
          and "settings.properties" in got["slot.device"] and not (d / "restore.old").exists(), (r.stderr, os.listdir(d)))
    # The app deleted the slot's lock file and made a folder of that name, and then all of the slot went.
    (live["slot"] / ".lock").unlink(missing_ok=True)
    (live["slot"] / ".lock").mkdir()
    (live["slot"] / ".lock/a").write_text("a")
    r = t.run("backup", iid)
    shutil.rmtree(live["slot"] / ".lock")
    again = t.run("restore", iid, "--yes")
    check("a folder called .lock is the app's, copied and put back", r.returncode == 0 and again.returncode == 0
          and (live["slot"] / ".lock/a").read_text() == "a", (r.stderr, again.stderr))
    r = t.run("delete", iid, "--yes")
    check("delete takes the backup too, read-only folders in it", r.returncode == 0 and not d.exists() and not live["slot"].exists(), r.stderr)


def while_copied(t, iid, tmp):
    """What `list`, `events`, `push` and `stop` say while a backup or a restore is copying, and after it, or after it was killed."""
    began, may_go = tmp / "data copy began", tmp / "data copy may go on"
    code = f"""import os, sys, time
sys.path.insert(0, {str(ROOT / "scripts")!r})
import app_data, instance
def held(real):
    def wait(*given):
        open({str(began)!r}, "w").close()
        while not os.path.exists({str(may_go)!r}):
            time.sleep(0.02)
        return real(*given)
    return wait
app_data.backup, app_data.restore = held(app_data.backup), held(app_data.restore)
sys.exit(instance.main(sys.argv[1:]))
"""
    ev = subprocess.Popen([*t.cmd, "events"], env=t.env, stdout=subprocess.PIPE, text=True)
    lines = queue.Queue()  # read aside, so that an `events` which says nothing more cannot hold the check

    def read():
        for line in ev.stdout:
            lines.put(line)

    reader = threading.Thread(target=read, daemon=True)
    reader.start()
    lines.get(timeout=30)  # the snapshot

    def told(stage):
        end = time.monotonic() + 30
        while (left := end - time.monotonic()) > 0:
            try:
                row = json.loads(lines.get(timeout=left)).get("instance")
            except queue.Empty:
                break
            if row and row["id"] == iid:
                return (row["state"], row.get("stage"), row["pid"]) == ("stopped", stage, None) or row
        return None

    # What a push and one look at the row do at moments that chance would seldom hit, each forced in its own process.
    photo = tmp / "pushed during a copy.jpg"
    photo.write_bytes(b"photo")

    def forced(body):
        r = subprocess.run([sys.executable, "-B", "-c", code.split("app_data.backup, app_data.restore =")[0] + body,
                            iid, str(may_go), str(photo)], env=t.env, capture_output=True, text=True, timeout=60)
        try:
            return json.loads(r.stdout.splitlines()[-1])
        except (ValueError, IndexError):
            return r.stderr

    ends = """import json
iid, may_go = sys.argv[1], sys.argv[2]
d, real = instance.folder(iid), instance.launched
def ends(d):
    open(may_go, "w").close()
    while instance.copying(d):
        time.sleep(0.02)
    return real(d)
instance.launched = ends
row = instance.view(iid)
print(json.dumps([row["state"], row.get("stage"), row["pid"]]))
"""
    begins = """import json
iid = sys.argv[1]
instance.launched = lambda d: True  # as it answered when run.lock was held and copy.lock not yet
row = instance.view(iid)
print(json.dumps([row["state"], row.get("stage"), row["pid"]]))
"""

    for args, killed in ((["backup", iid], False), (["restore", iid, "--yes"], False),
                         (["backup", iid], True), (["restore", iid, "--yes"], True)):
        what = args[0]
        for f in (began, may_go):
            f.unlink(missing_ok=True)
        p = subprocess.Popen([sys.executable, "-B", "-c", code, *t.cmd[3:], *args], env=t.env,
                             stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, text=True)
        try:
            until(began.exists)
            row = t.row(iid)
            check(f"while a {what} copies, the row is stopped and says so, with no process",
                  (row["state"], row.get("stage"), row["pid"]) == ("stopped", what, None), row)
            got = told(what)
            check("and `events` says it", got is True, got)
            got = forced(begins)
            check("and a look that began as the copy took its locks says the same", got == ["stopped", what, None], got)
            r = t.run("push", "--json", iid, str(photo))
            data = Path(row["data"])
            there = list(data.with_name(data.name + ".device").glob("sdcard/*/pushed*"))
            check("and `push` refuses, with nothing written", r.returncode == 1 and "being backed up or restored" in r.stderr
                  and not there, (r.returncode, r.stdout, r.stderr, there))
            said = [t.run("stop", iid, *more) for more in ([], ["--force"])]
            check("and `stop` refuses, forced or not", p.poll() is None
                  and all(r.returncode == 1 and "being backed up or restored" in r.stderr for r in said),
                  [(r.returncode, r.stderr) for r in said])
            if not killed:
                got = forced(ends)
                check("and a look that the copy ends in the middle of finds nobody there", got == ["stopped", None, None], got)
        finally:
            if killed:
                p.kill()
            else:
                may_go.write_text("")
            err = p.communicate(timeout=60)[1]
        row = t.row(iid)
        check(f"a {what} that was {'killed' if killed else 'done'} leaves the instance stopped",
              (p.returncode == 0) != killed and (row["state"], row.get("stage")) == ("stopped", None), (row, err))
        got = told(None)
        check("and `events` says that too", got is True, got)
    ev.kill()
    ev.wait(10)
    reader.join(10)
    ev.stdout.close()

    # A push under way when a restore is asked for: the restore says so, and waits for it.
    pushing, go_on = tmp / "push began", tmp / "push may go on"
    slow = f"""import os, sys, time
sys.path.insert(0, {str(ROOT / "scripts")!r})
import instance, media_push
real = media_push.to_storage
def held(*given):
    open({str(pushing)!r}, "w").close()
    while not os.path.exists({str(go_on)!r}):
        time.sleep(0.02)
    return real(*given)
media_push.to_storage = held
sys.exit(instance.main(sys.argv[1:]))
"""
    quiet = {"env": t.env, "stdout": subprocess.PIPE, "stderr": subprocess.PIPE, "text": True}
    first = subprocess.Popen([sys.executable, "-B", "-c", slow, *t.cmd[3:], "push", "--json", iid, str(photo)], **quiet)
    second = None
    try:
        until(pushing.exists)
        second = subprocess.Popen([*t.cmd, "restore", iid, "--yes"], **quiet)
        until(lambda: t.row(iid).get("stage") == "restore")
        time.sleep(0.5)
        check("a restore waits for a push under way, and says it is restoring",
              second.poll() is None and t.row(iid).get("stage") == "restore", second.poll())
        r = t.run("push", "--json", iid, str(photo))
        check("and takes no other push meanwhile", r.returncode == 1 and "being backed up or restored" in r.stderr,
              (r.returncode, r.stdout, r.stderr))
    finally:
        go_on.write_text("")
        out = first.communicate(timeout=60)
        err = second.communicate(timeout=60)[1] if second else None
    check("then both end well", (first.returncode, second.returncode) == (0, 0), (out, err))


def brought_in(t, tmp, home, state, apk):
    """`import`: a copy of the data in another state folder, which is only read."""
    source = tmp / "another state"
    data = source / "cache/data/p.app"
    slot, device, browser = data / "default", data / "default.device", source / "browser/p.app/default"
    make_data(slot, device, browser)
    (slot / "files/where").write_text(f'{{"dir":"{slot}/files"}}')
    os.symlink("../../default.device/boot.properties", slot / "files/over")  # relative, into another of the folders
    (slot / ".lock").touch()
    (device / ".lock").touch()
    every = lambda: {str(p.relative_to(source)): (p.lstat().st_ino, p.lstat().st_mode, p.lstat().st_size, p.lstat().st_mtime_ns, p.lstat().st_ctime_ns)
                     for p in source.rglob("*")}
    before, count = every(), len(t.rows())
    data_of = lambda: sorted(os.listdir(state / "cache/data/p.app")) if (state / "cache/data/p.app").exists() else []
    there = lambda: (len(t.rows()), data_of(), sorted(os.listdir(home)), sorted(os.listdir(home / ".apks")),
                     sorted(os.listdir(state / "browser/p.app")) if (state / "browser/p.app").exists() else [])
    nothing = there()

    def refuses(what, why, *args):
        r = t.run("import", *(args or (str(source), "--apk", apk)))
        check(f"import refuses {what}, and leaves nothing", r.returncode == 1 and why in r.stderr and "Traceback" not in r.stderr
              and there() == nothing, (r.stderr, there(), nothing))

    for lock in (slot / ".lock", device / ".lock"):
        with held(lock):
            refuses(f"while the app is open ({lock.parent.name})", "the app is open there")
    refuses("a slot that is not there", "there are: default", str(source), "--apk", apk, "--slot", "other")
    refuses("a slot's name that is a path", "not a data slot's name", str(source), "--apk", apk, "--slot", "../x")
    good = (device / "settings.properties").read_text()
    (device / "settings.properties").write_text("secure/android_id=short\n")
    refuses("an ANDROID_ID that an instance cannot have", "16 hexadecimal")
    (device / "settings.properties").write_text(good)
    whole = (slot / "databases/a.db").read_bytes()
    (slot / "databases/a.db").write_bytes(whole[:4096] + b"\x55" * (len(whole) - 4096))
    refuses("a damaged database", "damaged there already")
    (slot / "databases/a.db").write_bytes(whole)
    os.chmod(slot / "files/closed/key", 0)
    refuses("a file that cannot be read", "cannot be read")
    os.chmod(slot / "files/closed/key", 0o400)
    before = every()

    r = t.run("import", str(source), "--apk", apk, "--name", "brought", "--json")
    row = json.loads(r.stdout) if r.returncode == 0 else {}
    check("import makes one instance", r.returncode == 0 and len(t.rows()) == count + 1 and row["name"] == "brought", r.stderr)
    if not row:
        return
    check("the source is as it was: every file, time and mode", every() == before)
    iid, m = row["id"], json.loads((home / row["id"] / "instance.json").read_text())
    mine = state / "cache/data/p.app" / iid
    kept, own = tree(slot), tree(mine)
    links = kept.pop("files/link"), own.pop("files/link")
    over = kept.pop("files/over"), own.pop("files/over")
    check("its data is the source's: content, mode, time", own == kept and tree(mine.with_name(iid + ".device")) == tree(device)
          and tree(state / "browser/p.app" / iid) == tree(browser))
    check("a link into the data leads to its own", links[1] == ["link", str(mine / "files/closed/key")], links)
    check("so does a relative one into another folder of it",
          over[1] == ["link", str(mine.with_name(iid + ".device") / "boot.properties")], over)
    check("the last commit is in its database", reads(mine / "databases/b.db") == [("kept",)])
    check("no lock file came along", not list(mine.glob(".lock*")))
    check("it is the same phone", m["identity"]["androidID"] == "0123456789abcdef" and m["identity"]["serial"] == instance.slot_serial("default")
          and m["phone"] == phone_profile.generate("default") and m["identitySeed"] == "default" and m["adb"] is False, m)
    check("it says what it copied, and that a file names the source", row["import"]["databases"] == 2 and row["import"]["sourcePaths"] == 1
          and "imported.json" in r.stderr and str(source) not in r.stderr, (row["import"], r.stderr))
    r = t.run("start", iid, "--headless")
    until(lambda: t.state(iid) == "running")
    args = next(l for l in (json.loads(x)["args"] for x in reversed((state / "launches").read_text().splitlines())) if iid in l)
    check("it opens, as that phone", r.returncode == 0 and args[args.index("--identity-seed") + 1] == "default"
          and "secure:android_id=0123456789abcdef" in args and "--adb" not in args, args)
    t.run("stop", iid)
    r = t.run("import", str(state), "--apk", apk, "--slot", iid)
    check("a saved instance's own slot is not brought in", r.returncode == 1 and "saved instance's" in r.stderr, r.stderr)
    t.run("delete", iid, "--yes")
    check("and the source still is as it was", every() == before)
    cut_short(t, tmp, state, apk, source, there)
    check("after all that the source is as it was", every() == before)
    said_of_import(t, tmp, home, source, apk, refuses, there, nothing)


class Cut:
    """`import` that waits at one point of its way, for a signal: `patch` is code that calls wait() there."""

    def __init__(self, t, tmp, patch, *args):
        began = tmp / "import waits"
        began.unlink(missing_ok=True)
        code = f"""import os, sys, time
sys.path.insert(0, {str(ROOT / "scripts")!r})
import app_data, instance, kept_apks
def wait():
    open({str(began)!r}, "w").close()
    time.sleep(60)
{patch}
sys.exit(instance.main(sys.argv[1:]))
"""
        self.p = subprocess.Popen([sys.executable, "-B", "-c", code, *t.cmd[3:], "import", *args], env=t.env,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        self.waits = until(began.exists)

    def send(self, signum):
        self.p.send_signal(signum)
        out, err = self.p.communicate(timeout=60)
        return self.p.returncode, out + err


# Where an import can be cut off: all copied, but nothing in place; one folder of the data in place; all of them; and
# the instance published, with nothing tidied yet.
CUTS = {"copied": """real = app_data.databases
def databases(top, scratch):
    out = real(top, scratch)
    if str(top).endswith("browser"):
        wait()
    return out
app_data.databases = databases""",
        "moving": """real = app_data.move
def move(source, to):
    real(source, to)
    wait()
app_data.move = move""",
        "moved": """real = instance.save
def save(folder, m):
    wait()
    real(folder, m)
instance.save = save""",
        "published": """real = os.rename
def rename(source, to, *a, **k):
    real(source, to, *a, **k)
    if os.path.basename(os.path.dirname(str(to))) == "instances":
        wait()
os.rename = rename"""}


def cut_short(t, tmp, state, apk, source, there):
    """An import that is ended from outside leaves no copy of the data, and takes no other's with it."""
    home = state / "instances"
    given = (str(source), "--apk", apk)
    keeper = json.loads(t.run("import", *given, "--name", "keeper", "--json").stdout)["id"]
    def kept(i):
        """An instance's data, but for its links into its own, which differ from one instance to the next."""
        all = [tree(p) for p in (state / "cache/data/p.app" / i, state / "cache/data/p.app" / f"{i}.device",
                                 state / "browser/p.app" / i)]
        for link in ("files/link", "files/over"):
            (all[0] or {}).pop(link, None)
        return all
    whole, nothing = kept(keeper), there()

    def later():
        """A later command that sweeps what a copying left."""
        made = t.run("create", apk)
        t.run("delete", made.stdout.strip(), "--yes")
        return made

    for signum in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT):
        for where in ("copied", "moving", "moved", "published"):
            c = Cut(t, tmp, CUTS[where], *given)
            code, said = c.send(signum)
            check(f"an import ended by {signum.name} when {where} leaves nothing", c.waits and code != 0 and there() == nothing,
                  (code, said, there(), nothing))
            later()
    for where in ("copied", "moving", "moved"):
        c = Cut(t, tmp, CUTS[where], *given)
        c.send(signal.SIGKILL)
        r = later()
        check(f"what an import killed when {where} left is deleted by the next command", c.waits and r.returncode == 0
              and there() == nothing, (r.stderr, there(), nothing))
    ids = {r["id"] for r in t.rows()}
    c = Cut(t, tmp, CUTS["published"], *given)
    c.send(signal.SIGKILL)
    later()
    new = [r["id"] for r in t.rows() if r["id"] not in ids]
    check("one killed once its instance is there leaves it, with its data", c.waits and len(new) == 1 and kept(new[0]) == whole
          and not list((home / ".apks").glob(".new-*")), (new, there()))
    for i in new:
        t.run("delete", i, "--yes")
    check("and no other instance's data was touched", kept(keeper) == whole and there() == nothing, (there(), nothing))
    # What was written down holds in whichever folder the state is by then, and nowhere else.
    other = tmp / "a copy of the state"
    away = Tool(t.cmd, {**t.env, "APKSIM_HOME": str(other)})
    data_in = lambda top: {str(p.relative_to(top)) for p in (*top.glob("cache/data/p.app/*"), *top.glob("browser/p.app/*"))}
    had = data_in(state)
    c = Cut(t, tmp, CUTS["moved"], *given)
    moved = data_in(state) - had
    shutil.copytree(state, other, symlinks=True)
    r = away.run("create", apk)
    check("a copy of the state folder deletes its own leftovers, not the first one's", c.waits and r.returncode == 0 and len(moved) == 3
          and data_in(state) - had == moved and not data_in(other) & moved, (r.stderr, moved, data_in(state) - had, data_in(other) & moved))
    c.send(signal.SIGKILL)
    shutil.rmtree(other, onerror=lambda f, path, e: (os.chmod(os.path.dirname(path), 0o700), f(path)))
    later()
    had = data_in(state)
    c = Cut(t, tmp, CUTS["moved"], *given)
    moved = data_in(state) - had
    c.send(signal.SIGKILL)
    os.rename(state, other)
    r = away.run("create", apk)
    left = data_in(other) & moved
    if r.returncode == 0:
        away.run("delete", r.stdout.strip(), "--yes")
    os.rename(other, state)
    check("what a killed import left goes after the state folder was renamed", len(moved) == 3 and r.returncode == 0 and not left
          and not list((home / ".apks").glob(".new-*")), (r.stderr, left))
    outside = tmp / "not of the store" / "i0123456789"
    outside.mkdir(parents=True)
    (state / "cache/data/p.app/i0123456789").symlink_to(outside)
    stuck = home / ".apks/.new-broken"
    for what, said in (("an object", '{"a": 1}'), ("cut short", '["cache/da'), ("a whole path", json.dumps([str(outside)])),
                       ("a way out", '["cache/data/../../../not of the store/i0123456789"]'), ("a link", '["cache/data/p.app/i0123456789"]')):
        stuck.mkdir()
        (stuck / "moves-i0123456789.json").write_text(said)
        r = t.run("import", *given, "--json")  # sweeps twice: before its copy of the APK and at the end
        check(f"a record that is {what} deletes nothing, and is said once with what to delete", r.returncode == 0 and outside.is_dir()
              and stuck.is_dir() and r.stderr.count("by hand") == 1 and str(stuck) in r.stderr and "i0123456789" in r.stderr, r.stderr)
        if r.returncode == 0:
            t.run("delete", json.loads(r.stdout)["id"], "--yes")
        shutil.rmtree(stuck, ignore_errors=True)
    (state / "cache/data/p.app/i0123456789").unlink()
    if sys.platform == "darwin":  # a folder that cannot be deleted
        stuck = home / ".apks/.new-stuck"
        stuck.mkdir()
        (stuck / "locked").write_text("")
        os.chflags(stuck / "locked", stat.UF_IMMUTABLE)
        r = later()
        check("what cannot be deleted is said, and the command goes on", r.returncode == 0 and ".new-stuck" in r.stderr, r.stderr)
        os.chflags(stuck / "locked", 0)
        later()
        check("and it is tried again", not stuck.exists())
    t.run("delete", keeper, "--yes")


def said_of_import(t, tmp, home, source, apk, refuses, there, nothing):
    """What `import` says when it cannot, and when it brings the same data in twice."""
    given = (str(source), "--apk", apk)
    slot = source / "cache/data/p.app/default"
    lock = slot / ".lock"
    os.chmod(lock, 0o400)
    refuses("a lock file that cannot be opened, and says that", "cannot open its lock file", *given)
    os.chmod(lock, 0o600)
    number = "123456789012"
    (slot / "files" / number).mkdir(mode=0)
    r = t.run("import", *given)
    check("a folder that cannot be read is named without its account number", r.returncode == 1 and number not in r.stderr
          and "files/#" in r.stderr and "Traceback" not in r.stderr and there() == nothing, r.stderr)
    (slot / "files" / number).rmdir()
    full = f"""def copy_file(source, to):
    raise OSError(28, os.strerror(28), "/x/{number}/key")
app_data.copy_file = copy_file
open({str(tmp / "import waits")!r}, "w").close()"""
    c = Cut(t, tmp, full, *given)
    out, err = c.p.communicate(timeout=60)
    check("and so is one of any other error", c.p.returncode == 1 and number not in err and "No space left" in err and "/x/#/key" in err
          and there() == nothing, err)
    first, second = (t.run("import", *given, "--json") for _ in range(2))
    ids = [json.loads(r.stdout)["id"] for r in (first, second) if r.returncode == 0]
    check("the same data brought in twice is warned of", len(ids) == 2 and "same phone" not in first.stderr
          and "same phone" in second.stderr and ids[0] in second.stderr, (first.stderr, second.stderr))
    another = tmp / "another.apk"
    with zipfile.ZipFile(another, "w") as z:
        z.writestr("AndroidManifest.xml", manifest("p.other"))
    for name in ("default", "default.device"):
        shutil.copytree(slot.with_name(name), source / "cache/data/p.other" / name, symlinks=True)
    r = t.run("import", str(source), "--apk", str(another), "--json")
    check("another app's data from the same folder and slot is not", r.returncode == 0 and "same phone" not in r.stderr, r.stderr)
    if r.returncode == 0:
        t.run("delete", json.loads(r.stdout)["id"], "--yes")
    shutil.rmtree(source / "cache/data/p.other", onerror=lambda f, path, e: (os.chmod(os.path.dirname(path), 0o700), f(path)))
    if ids:
        t.run("delete", *ids, "--yes")


def adb_switch(t, home, state, new, refused, apk):
    """Whether adb sees an instance, and the serial it is listed under."""
    def told(iid):
        """What the launcher was told of adb at the instance's last start."""
        last = [l for l in (json.loads(x)["args"] for x in (state / "launches").read_text().splitlines()) if iid in l][-1]
        return last[last.index("--adb") + 1] if "--adb" in last else None

    def opened(*some):
        r = t.run("start", *some, "--headless")
        until(lambda: all(t.state(i) == "running" for i in some))
        return r.returncode == 0 and [t.row(i)["adbSerial"] for i in some]

    saved = lambda i: json.loads((home / i / "instance.json").read_text())
    three = [new(name=n) for n in ("a1", "a2", "no room")]
    check("adb sees a new instance, and one saved before there was a switch", all(t.row(i)["adb"] is True and "adb" not in saved(i) for i in three))
    check("a stopped one has no serial", t.row(three[0])["adbSerial"] is None)
    first = opened(*three)
    ports = [int(told(i).removeprefix("emulator:")) for i in three]
    check("each asks for a place of its own", len(set(ports)) == 3 and all(n in range(5554, 5585, 2) for n in ports), ports)
    check("list says each one's serial, on an ordinary port too", first == [f"emulator-{ports[0]}", f"emulator-{ports[1]}", "localhost:40001"], first)
    check("and so does its text", f", emulator-{ports[0]}]" in t.run("list", three[0]).stdout, t.run("list", three[0]).stdout)
    t.run("stop", *three)
    check("the same serial at the next start, in another order too", opened(*reversed(three[:2])) == first[1::-1], first)
    t.run("stop", *three)

    with socket.socket() as other:  # at every address, where a listener with SO_REUSEADDR could take 127.0.0.1 from it
        spot = next((n for n in range(min(ports) - 2, 5552, -2) if bound(other, n + 1)), None)
        four = new(name="a4")
        opened(four)
        check("a place somebody listens on is not chosen", spot is None or told(four) != f"emulator:{spot}", (spot, told(four)))
        t.run("stop", four)

    r = t.run("set", four, "--adb", "off", "--json")
    check("switched off", r.returncode == 0 and json.loads(r.stdout)["adb"] is False and saved(four)["adb"] is False, r.stderr)
    check("the launch has no adb port", opened(four) == [None] and told(four) is None, told(four))
    t.run("stop", four)
    r = t.run("set", four, "--adb", "on", "--json")
    check("and on again", r.returncode == 0 and json.loads(r.stdout)["adb"] is True and "adb" not in saved(four), r.stderr)
    off = [t.run("create", apk, "--no-adb").stdout.strip(), new(name="a5", adb=False)]
    check("created without it", all(t.row(i)["adb"] is False for i in off), off)
    refused({"apk": apk, "adb": "off"}, "a switch that is neither on nor off")

    # More instances than places: a seventeenth shares one.
    for n, iid in zip(range(5554, 5586, 2), [*three, four, *(new(name=f"b{n}") for n in range(12))]):
        (home / iid / "adb").write_text(str(n))
    last = new(name="b17")
    opened(last)
    shared = told(last)
    check("with all sixteen remembered, a seventeenth shares one", shared == "emulator:" + (home / last / "adb").read_text(), shared)
    t.run("stop", last)
    more = new(name="b18")
    opened(more)
    check("and an eighteenth another", told(more) != shared and told(more) == "emulator:" + (home / more / "adb").read_text(), (shared, told(more)))
    t.run("stop", more)
    opened(last)
    check("which stays the same too", told(last) == shared, (shared, told(last)))
    t.run("stop", last)
    every = [r["id"] for r in t.rows() if r["name"][:1] in "ab" and r["name"][1:].isdigit() or r["id"] in (*three, *off)]
    t.run("delete", *every, "--yes")


def bound(s, port):
    """Listens on a port at every address; False when it is taken."""
    try:
        s.bind(("0.0.0.0", port))
        s.listen()
        return True
    except OSError:
        return False


def app_files(t, tmp, refused):
    """An APK and a set of splits in each of its forms: what create and inspect take, and what they say of the app."""
    source = ROOT / "testapks/split-fixture/split-fixture.apks"
    with zipfile.ZipFile(source) as z:
        real_set = {n: z.read(n) for n in z.namelist() if n.endswith(".apk")}

    def archive(name, files, how=zipfile.ZIP_STORED):
        with zipfile.ZipFile(tmp / name, "w", how) as z:
            for n, b in files.items():
                z.writestr(n, b)
        return str(tmp / name)

    def apk(files):
        archive("one", files)
        return (tmp / "one").read_bytes()

    base, split = apk({"AndroidManifest.xml": manifest("p.app")}), lambda name, package="p.app": apk({"AndroidManifest.xml": manifest(package, name)})
    whole = tmp / "a folder"
    whole.mkdir()
    for n, b in real_set.items():
        (whole / Path(n).name).write_bytes(b)
    (whole / "notes.txt").write_text("not an APK")
    top = {Path(n).name: b for n, b in real_set.items()}
    forms = [str(source), archive("set.XAPK", {"manifest.json": b"{}", **top}), archive("set.apkm", top, zipfile.ZIP_DEFLATED), str(whole)]
    made = [t.create({"apk": f}) for f in forms]
    check("a set of splits as .apks, .xapk, .apkm and a folder", all(isinstance(m, list) and m[0]["app"]["package"] == "dev.apksim.splitfixture"
          and Path(m[0]["app"]["apk"]).name == Path(f).name and m[0]["kept"] is True and m[0]["name"].startswith("split fixture ") for m, f in zip(made, forms)), made)
    r = t.run("start", made[1][0]["id"])
    asked = until(lambda: (tmp / "a state folder" / "launches").exists() and (tmp / "a state folder" / "launches").read_text())
    check("a launch is given the set as it is", r.returncode == 0 and json.loads(asked.splitlines()[-1])["args"][-1] == made[1][0]["app"]["apk"], r.stderr or asked)
    t.run("stop", made[1][0]["id"], "--force")
    t.run("delete", *[m[0]["id"] for m in made], "--yes")
    (tmp / "a state folder" / "launches").unlink()

    # bundletool's table of contents (as scripts/split-fixture-check.sh writes one): a variant is its lowest SDK and paths.
    field = lambda n, b: bytes([n << 3 | 2, len(b)]) + b
    variants = lambda *all_: b"".join(field(1, field(1, field(1, field(1, field(1, bytes([8, low]))))) + field(2, b"".join(
        field(2, field(2, p.encode()) + field(3, b"")) for p in paths))) for low, *paths in all_)
    named = lambda label: apk({"AndroidManifest.xml": manifest("p.app", app={"label": label})})
    toc = archive("toc.apks", {"toc.pb": variants((21, "splits/base-master.apk"), (31, "splits/base-master_2.apk", "splits/en.apk"), (99, "splits/base-master_3.apk")),
                               "splits/base-master.apk": named("old"), "splits/base-master_2.apk": named("ours"), "splits/base-master_3.apk": named("new"),
                               "splits/en.apk": split("config.en"), "standalones/x.apk": split("", "p.other"),
                               **{f"splits/old-{i}.apk": b"" for i in range(260)}})
    check("bundletool's: the base for this Android version, of several, and whole apps beside them", t.run("inspect", toc).stdout == "p.app  ours\n",
          t.run("inspect", toc))
    import apk_info
    with zipfile.ZipFile(toc) as z:
        listed = z.read("toc.pb")
    with apk_info.App(toc, 30) as app:
        check("and those for an older Android version, when that is asked for", apk_info.variant(listed, 30) == {"splits/base-master.apk"}
              and len(app.apks) == 1, app.apks)
    refused({"apk": archive("toc.apks", {"toc.pb": b"\xff", "a.apk": base, "b.apk": base})}, "two bases, and a table that cannot be read")
    check("its Android version is Splits.java's", f"int SDK = {apk_info.SDK};" in (ROOT / "runtime/src/main/java/dev/apksim/Splits.java").read_text())
    huge = apk({"AndroidManifest.xml": manifest("p.app"), "zeros": b"\0" * (3 << 20)})
    big = archive("big.xapk", {"base.apk": huge, "en.apk": split("config.en")}, zipfile.ZIP_DEFLATED)
    limit, apk_info.MAX_COPY = apk_info.MAX_COPY, 2 << 20
    try:
        apk_info.App(big).close()
        said = "it was read"
    except apk_info.Unreadable as e:
        said = str(e)
    finally:
        apk_info.MAX_COPY = limit
    check("compressed APKs over the limit are not unpacked", said.startswith("its compressed APKs take 3 MB"), said)
    # A set of many small APKs may take no more memory than one APK: their tables count together, and so do their names.
    many = archive("many.xapk", {"base.apk": apk({"AndroidManifest.xml": manifest("p.app"), "resources.arsc": b"\0" * 600}),
                                 **{f"{i}.apk": apk({"AndroidManifest.xml": manifest("p.app", f"config.x{i}"), "resources.arsc": b"\0" * 600}) for i in range(4)}})
    was = apk_info.MAX_TABLE, apk_info.MAX_NAMES, apk_info.Table
    try:
        apk_info.MAX_TABLE, apk_info.Table = 1500, lambda raw, z: raw
        with apk_info.App(many) as app:
            kept = [len(t) for t in apk_info.Resources(app).tables]
        check("a set's resource tables are read up to one limit together", kept == [600, 600], kept)
        apk_info.MAX_NAMES = 400
        try:
            apk_info.App(many).close()
            said = "it was read"
        except apk_info.Unreadable as e:
            said = str(e)
        check("so are the lists of its files", said == "too many files in it", said)
    finally:
        apk_info.MAX_TABLE, apk_info.MAX_NAMES, apk_info.Table = was
    for files, why in (({"a.apk": split("config.en")}, "a set without its base"),
                       ({"a.apk": base, "b.apk": apk({"AndroidManifest.xml": manifest("p.other")})}, "a set of two apps"),
                       ({"a.apk": base, "b.apk": base}, "a set with two bases"),
                       ({"a.apk": base, "b.apk": split("config.en", "p.other")}, "a set with another app's split"),
                       ({"a.apk": base, "b.apk": split("config.en"), "c.apk": split("config.en")}, "a set with two splits of one name"),
                       ({"a.apk": base, "b.apk": b"no"}, "a set with a file that is no APK"),
                       ({"readme.txt": b"no"}, "a set without APKs")):
        refused({"apk": archive("bad.xapk", files)}, why)
    (tmp / "empty.xapk").write_bytes(b"")
    refused({"apk": str(tmp / "empty.xapk")}, "an empty file")

    def damaged(name, files, entry):
        """An archive whose `entry` has compressed data that no decompressor takes."""
        path = archive(name, files, zipfile.ZIP_DEFLATED)
        with zipfile.ZipFile(path) as z:
            at = z.getinfo(entry).header_offset + 30 + len(entry)
        with open(path, "r+b") as f:
            f.seek(at)
            f.write(b"\xff" * 8)
        return path

    bad = damaged("damaged.apk", {"AndroidManifest.xml": manifest("p.app")}, "AndroidManifest.xml")
    refused({"apk": bad}, "an APK with a damaged manifest")
    r = t.run("inspect", "--json", bad, str(source))
    check("inspect: a damaged APK, and still the one after it", [bool(x["error"]) for x in json.loads(r.stdout or "[]")] == [True, False], r)

    # Its label and its icon.
    png = lambda n: b"\x89PNG\r\n\x1a\n" + n
    icon, look = (1, 0x7f010000), lambda path: json.loads(t.run("inspect", "--json", path).stdout)[0]
    of = lambda row: row["icon"] and (row["icon"]["type"], base64.b64decode(row["icon"]["data"]))
    raster = {"AndroidManifest.xml": manifest("p.app", app={"label": "Ứng dụng\n1", "icon": icon}), "a.png": png(b"small"), "c.xml": b"",
              "resources.arsc": table((160, "a.png"), (0xfffe, "c.xml"))}
    row = look(archive("icon.apk", raster))
    check("inspect: the label on one line, and the picture", (row["package"], row["label"], of(row)) == ("p.app", "Ứng dụng 1", ("image/png", png(b"small"))), row)
    dense = {"AndroidManifest.xml": manifest("p.app", "config.xxhdpi"), "b.png": png(b"large"), "resources.arsc": table((480, "b.png"))}
    row = look(archive("icon.xapk", {"base.apk": apk(raster), "dense.apk": apk(dense)}))
    check("inspect: a denser picture in a split", of(row) == ("image/png", png(b"large")), row)
    adaptive = {"AndroidManifest.xml": manifest("p.app", app={"icon": icon}), "resources.arsc": table((0xfffe, "c.xml")), "c.xml": axml(
        "adaptive-icon", {}, ("background", {"drawable": (0x1c, 0xff102030)}), ("foreground", {}, ("vector", {"viewportWidth": (4, 0x41c00000),
        "viewportHeight": (4, 0x41c00000)}, ("path", {"pathData": "M0,0h24v24z", "fillColor": (0x1d, 0xffaabbcc)}))))}
    row = look(archive("adaptive.apk", adaptive))
    kind, drawn = of(row) or ("", b"")
    check("inspect: an adaptive icon as SVG", kind == "image/svg+xml" and b"#102030" in drawn and b'd="M0,0h24v24z" fill="#aabbcc"' in drawn
          and b"scale(4.5 4.5)" in drawn and xml.etree.ElementTree.fromstring(drawn) is not None, row)
    plain = {**adaptive, "c.xml": axml("vector", {"viewportWidth": (4, 0x41c00000), "viewportHeight": (4, 0x41c00000)},
                                       ("path", {"pathData": "M0,0h24v24z", "fillColor": (0x1d, 0xffaabbcc)}))}
    kind, drawn = of(look(archive("vector.apk", plain))) or ("", b"")
    check("inspect: an icon that is a vector by itself", kind == "image/svg+xml" and b'viewBox="0 0 108 108"' in drawn
          and b'd="M0,0h24v24z" fill="#aabbcc"' in drawn, drawn)
    row = look(damaged("dented.apk", {**raster, "a.png": png(b"small")}, "a.png"))
    check("inspect: a damaged picture leaves the name", (row["package"], row["label"], row["icon"], row["error"]) == ("p.app", "Ứng dụng 1", None, None), row)
    itself = {"drawable": icon}
    began = time.monotonic()
    row = look(archive("endless.apk", {**adaptive, "c.xml": axml("layer-list", {}, *[("item", itself)] * 60)}))
    check("inspect: an icon that holds itself sixty times is given up", row["icon"] is None and time.monotonic() - began < 5, row)
    halves = "a\U0001f600".encode("utf-16le")
    halves = b"".join(chr(u).encode("utf-8", "surrogatepass") for u in struct.unpack(f"<{len(halves) // 2}H", halves))
    chunk = struct.pack("<HHIIIIIII", 1, 28, 40 + len(halves), 1, 0, 0x100, 32, 0, 0) + bytes([3, len(halves)]) + halves
    check("an emoji as aapt2 writes one", apk_info.strings(chunk, 0)(0) == "a\U0001f600", apk_info.strings(chunk, 0)(0))
    row = look(archive("torn.apk", {**raster, "resources.arsc": raster["resources.arsc"][:-9]}))
    check("inspect: a damaged table leaves the package", (row["package"], row["icon"], row["error"]) == ("p.app", None, None), row)
    r = t.run("inspect", "--json", str(tmp / "none.apk"), str(source))
    rows = json.loads(r.stdout)
    check("inspect answers for each file", r.returncode == 1 and rows[0]["error"] and rows[1]["label"] == "split fixture", rows)


def pushed_files(t, tmp):
    """`push`: pictures and videos into an instance's storage, stopped or running, over nothing that is there."""
    iid = t.create({"apk": str(tmp / "app.apk")})[0]["id"]

    def push(*files):
        r = t.run("push", "--json", iid, *map(str, files))
        try:
            return r.returncode, json.loads(r.stdout)
        except ValueError:
            return r.returncode, r.stderr

    photo, clip, text = tmp / "ảnh của tôi.JPG", tmp / "video.mp4", tmp / "notes.txt"
    for f, b in ((photo, b"photo"), (clip, b"clip"), (text, b"text")):
        f.write_bytes(b)
    code, said = push(photo)
    check("push: not before its storage is there", code == 1 and "open it once first" in said, said)
    slot = Path(t.row(iid)["data"])
    card = slot.with_name(slot.name + ".device") / "sdcard"
    card.parent.mkdir(parents=True)
    code, rows = push(photo, clip)
    check("push: a picture to Pictures and a video to Movies, accents and spaces kept", code == 0
          and [r["to"] for r in rows] == ["/sdcard/Pictures/ảnh của tôi.JPG", "/sdcard/Movies/video.mp4"]
          and (card / "Pictures" / photo.name).read_bytes() == b"photo" and (card / "Movies/video.mp4").read_bytes() == b"clip", rows)
    clip.write_bytes(b"another")
    code, rows = push(clip)
    check("push: a name that is taken gets a number, and the first file stays", code == 0 and rows[0]["to"] == "/sdcard/Movies/video (1).mp4"
          and (card / "Movies/video.mp4").read_bytes() == b"clip" and (card / "Movies/video (1).mp4").read_bytes() == b"another", rows)
    code, rows = push(text, tmp / "none.png", tmp, clip)
    check("push: what cannot go is said file by file, and the rest still goes", code == 1 and [r["ok"] for r in rows] == [False, False, False, True]
          and rows[0]["error"] == "not a picture or a video" and rows[1]["error"] == "no such file", rows)
    check("push: no half-made file is left", not [p for p in card.rglob(".*")], list(card.rglob("*")))
    mark = [os.getxattr(card / "Movies/video.mp4", "user.apksim.pushed")] if hasattr(os, "getxattr") else [bytes.fromhex(
        subprocess.check_output(["xattr", "-px", "user.apksim.pushed", card / "Movies/video.mp4"], text=True))]
    check("push: marked as from outside the app, as adb push marks it", mark == [b"\x01"], mark)
    # What a scan of MediaStore meets while a copy is under way: the name it leaves out (MediaStoreProvider).
    sys.path.insert(0, str(ROOT / "scripts"))
    import media_push
    arriving, link = [], os.link
    os.link = lambda part, to, **how: (arriving.append(Path(part).name), link(part, to, **how))
    try:
        (tmp / "scanned").mkdir()
        media_push.to_storage(tmp / "scanned", photo)
    finally:
        os.link = link
    scan = (ROOT / "runtime/src/main/java/dev/apksim/MediaStoreProvider.java").read_text()
    check("push: a copy under way has a name MediaStore leaves out", arriving and arriving[0].startswith(".")
          and arriving[0].endswith(".adbpush") and 'name.endsWith(".adbpush")' in scan, arriving)

    def no_links(part, to, **how):  # a file system without them, where another copy takes the first name just then
        theirs = tmp / "unlinked/Pictures" / to
        if not theirs.parent.joinpath("theirs").exists():
            theirs.write_bytes(b"theirs")
            theirs.parent.joinpath("theirs").touch()
        raise OSError(errno.ENOTSUP, "no hard links")

    os.link = no_links
    try:
        (tmp / "unlinked").mkdir()
        to = media_push.to_storage(tmp / "unlinked", photo)
    finally:
        os.link = link
    there = tmp / "unlinked/Pictures"
    check("push: without hard links, a name taken meanwhile is not replaced", to.endswith("(1).JPG")
          and (there / photo.name).read_bytes() == b"theirs" and (there / Path(to).name).read_bytes() == b"photo", (to, list(there.iterdir())))
    check("push: running too", t.run("start", iid).returncode == 0 and until(lambda: t.state(iid) == "running")
          and push(photo)[1][0]["to"] == "/sdcard/Pictures/ảnh của tôi (1).JPG", t.row(iid))
    t.run("stop", iid, "--force")
    swapped_in_storage(media_push, tmp, photo)
    elsewhere = tmp / "elsewhere"
    elsewhere.mkdir()
    shutil.rmtree(card / "Pictures")
    (card / "Pictures").symlink_to(elsewhere)
    code, rows = push(photo)
    check("push: nothing through a link the app made", code == 1 and "it is a link" in rows[0]["error"] and not os.listdir(elsewhere), rows)
    said = []
    for spoil in (lambda p: p.symlink_to(tmp / "nowhere"), lambda p: p.write_bytes(b"x")):
        (card / "Pictures").unlink()
        spoil(card / "Pictures")
        said.append(push(photo)[1][0]["error"])
    check("push: a Pictures that is a broken link or a file is said to be unusable", all("folder cannot be used" in e for e in said)
          and not (tmp / "nowhere").exists(), said)
    t.run("delete", iid, "--yes")


def swapped_in_storage(media_push, tmp, photo):
    """The app swaps a folder or the file on its way in for a link between two steps of `push`: each swap is made from
    inside the step, so it is the same every run."""
    outside = tmp / "push-outside"
    outside.mkdir()
    secret = outside / "secret"

    def attempt(label, module, name, swap):
        root = tmp / label
        root.mkdir()
        secret.write_bytes(b"secret")
        real = getattr(module, name)

        def stepped(*a, **how):
            setattr(module, name, real)
            return swap(root / "Pictures", real, a, how)

        setattr(module, name, stepped)
        try:
            return root / "Pictures", media_push.to_storage(root, photo), None
        except (media_push.Unfit, OSError) as e:
            return root / "Pictures", None, e
        finally:
            setattr(module, name, real)

    def kept_out(pictures):
        marked = b"user.apksim.pushed" in (os.fsencode(" ".join(os.listxattr(secret))) if hasattr(os, "listxattr")
                                           else subprocess.check_output(["xattr", secret]))
        inside = [p for p in pictures.iterdir() if p.is_symlink() or p.samefile(secret)]
        return secret.stat().st_nlink == 1 and secret.read_bytes() == b"secret" and not marked and not inside

    def folder_swapped(pictures, real, a, how):
        pictures.rename(pictures.parent / "moved")
        pictures.symlink_to(outside)
        return real(*a, **how)

    _, to, error = attempt("swapped-folder", media_push.secrets, "token_hex", folder_swapped)
    check("push: a folder swapped for a link while copying takes nothing out", os.listdir(outside) == ["secret"],
          (to, error, os.listdir(outside)))

    def part_swapped(pictures):
        part, = [p for p in pictures.iterdir() if p.name.endswith(".adbpush")]
        part.unlink()
        part.symlink_to(secret)

    def after_copy(pictures, real, a, how):
        real(*a, **how)
        a[1].flush()
        part_swapped(pictures)

    def before_name(pictures, real, a, how):
        part_swapped(pictures)
        return real(*a, **how)

    def before_rename(pictures, real, a, how):
        part_swapped(pictures)
        raise OSError(errno.ENOTSUP, "no hard links")

    for label, module, name, swap in (("before it is marked", media_push.shutil, "copyfileobj", after_copy),
                                      ("before it is named", os, "link", before_name),
                                      ("before it is renamed", os, "link", before_rename)):
        pictures, to, error = attempt(label.replace(" ", "-"), module, name, swap)
        check(f"push: a copy swapped for a link {label} brings nothing in", to is None and kept_out(pictures),
              (to, error, list(pictures.iterdir())))
        for p in pictures.iterdir():
            p.unlink()


def real(apks):
    """The checkout's own apksim, five devices of one APK at once."""
    t = Tool([str(ROOT / "apksim"), "instance"], dict(os.environ))
    sys.path.insert(0, str(ROOT / "scripts"))
    import instance
    devices = ["galaxy-a56", "phone", "pixel-10-pro-fold", "tablet", "galaxy-s25"]
    made = t.create([{"apk": str(Path(apks[0]).resolve()), "device": d, "name": f"check {d}"} for d in devices]
                    + [{"apk": str(Path(a).resolve()), "name": f"check {Path(a).stem}"} for a in apks[1:]])
    if isinstance(made, str):
        sys.exit(made)
    every = [r["id"] for r in made]
    five = every[:5]
    try:
        r = t.run("start", *every, "--headless")
        check("started", r.returncode == 0, r.stderr)
        until(lambda: all(t.state(i) not in ("opening", "stopped") for i in every), 90)
        rows = {r["id"]: r for r in t.rows(*every)}
        check("all run at once, each a process of its own", all(r["state"] == "running" for r in rows.values())
              and len({r["pid"] for r in rows.values()}) == len(every), {i: (r["state"], r["exit"]) for i, r in rows.items()})
        ask = lambda i, cmd: instance.control(rows[i]["port"], cmd, 20)

        def android_id(i):
            """What Settings.Secure in the app's process has."""
            line = base64.b64encode(b"settings get secure android_id").decode()
            return base64.b64decode(ask(i, f"tabshell full {line}").split()[-1]).decode().strip()

        for m in made[:5]:
            i = m["id"]
            got = android_id(i)
            check(f"{m['device']}: its ANDROID_ID is the instance's", got == m["identity"]["androidID"], got)
            got = ask(i, "device")
            check(f"{m['device']}: it is that device", m["device"] in got, got[:300])
        for m in made:
            s = instance.stats(rows[m["id"]]["pid"], rows[m["id"]]["port"], Path(rows[m["id"]]["data"]), 10) or {}
            print(f"     {m['name']}: {s.get('footprintMb')} MB, first frame {rows[m['id']]['firstFrameMs']} ms")
        (Path(rows[five[0]]["data"]) / "only-here").write_text("")
        check("a file in one's data is not in another's", not any((Path(rows[i]["data"]) / "only-here").exists() for i in five[1:]))
        r = t.run("stop", five[1])
        after = {r["id"]: r for r in t.rows(*every)}
        check("one stopped, the others run on in the same processes", after[five[1]]["state"] == "stopped" and all(
              after[i]["pid"] == rows[i]["pid"] and after[i]["state"] == "running" for i in every if i != five[1]), r.stderr)
        t.run("start", five[1], "--headless")
        until(lambda: t.state(five[1]) == "running", 60)
        rows = {r["id"]: r for r in t.rows(*every)}
        check("opened again, it has the same ANDROID_ID", made[1]["identity"]["androidID"] == android_id(five[1]))
    finally:
        t.run("stop", *every, "--force")
        r = t.run("delete", *every, "--yes")
        check("deleted", r.returncode == 0 and not any((instance.root() / i).exists() for i in every), r.stderr)


def main():
    if sys.argv[1:2] == ["--real"] and len(sys.argv) > 2:
        real(sys.argv[2:])
    elif len(sys.argv) == 1:
        with tempfile.TemporaryDirectory() as tmp:
            stand_in(Path(os.path.realpath(tmp)))
    else:
        sys.exit(__doc__)
    print(f"{len(FAILED)} failed" if FAILED else "apksim instance: ok")
    return 1 if FAILED else 0


if __name__ == "__main__":
    sys.exit(main())
