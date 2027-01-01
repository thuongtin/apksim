#!/usr/bin/env python3
"""Saved instances: one app, one device, one identity and one data slot under a name, opened and closed at will.

  apksim instance create APK [--device D] [--name N] [--locale xx-YY] [--timezone ZONE]
                             [--category C] [--tag T]... [--note TEXT] [--no-adb]
                             [--phone KEY=VALUE]... [--no-sim]
                             [--translate-library NAME]... [--proc-maps on|off]
  apksim instance create APK --emulator [--name N] ...   runs in the Android SDK's emulator, not in apksim
  apksim instance create --json        one description, or a list of them (all or none), on stdin
  apksim instance inspect APK...       the app's package and label; with --json its icon too
  apksim instance set ID [--name N] [--category C] [--tag T]... [--no-tags] [--note TEXT]
                             [--adb on|off] [--phone KEY=VALUE]... [--no-sim]
                                              whether adb and the Android CLI see it, and its simulated phone
                             [--translate-library NAME|none|default]... [--proc-maps on|off|default]
                                              how its native libraries run, for an app that needs it (KNOWN_APPS)
  apksim instance set ID --apk APK     another version of its app, or the same file chosen again; its data stays
  apksim instance set ID --device D    another device, while it is closed: screen, memory and what the app reads of the
                                       device change; data, serial, ANDROID_ID and the phone identity stay
  apksim instance start ID... [--window MODE | --headless]   its window opens; --headless: none
                             APKSIM_BROWSER_PROXY=http://HOST:PORT before it: this launch's browser window and WebView
                             pages go through that proxy, not the app's own connections; an Android emulator refuses it
  apksim instance stop ID... [--force] [--wait SEC]
  apksim instance list [--json] [ID...]
  apksim instance delete ID... --yes
  apksim instance import FOLDER --apk APK [--slot SLOT] [--name N] ...
                             a new instance with a copy of the app's data in FOLDER, a state folder (APKSIM_HOME) that
                             apksim ran the app in, as the same phone; FOLDER is only read
  apksim instance push ID FILE...      pictures and videos into its storage, over no file that is there
  apksim instance backup ID...         its app's data (an Android emulator's whole device), while it is closed
  apksim instance restore ID... --yes  puts that backup back, in the same instance
  apksim instance apks                 the library: every APK apksim keeps, what it is, and the instances that use it
  apksim instance add-apk APK...       puts APKs there without an instance
  apksim instance delete-apk APK... --yes   APK: its id in the library, or the start of it
  apksim instance events [--stats SEC]  every change, one JSON object a line, until the reader goes away

Each instance is a folder, instances/ID in the state folder, with instance.json and the log of its last launch. Its
serial number and ANDROID_ID are drawn at random when it is made and never change; its data is in the slot named ID.
D is one of apksim's own devices, a size, or a real device as `apksim devices` lists it.
APK is one file or a set of splits: .apks, .xapk, .apkm or a folder of APKs. apksim keeps a copy (kept_apks.py):
the file can be moved or deleted, and the copy stays in the library until it is deleted there.
Every command takes --json (docs/instances.md).
"""
import argparse
import concurrent.futures
import contextlib
import errno
import fcntl
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import plistlib
import re
import secrets
import select
import shutil
import signal
import socket
import stat
import string
import struct
import subprocess
import sys
import tempfile
import time

import android_emulator
import media_push
import apk_info
import app_data
import ctl
import kept_apks
import phone_profile

HERE = Path(__file__).resolve().parent
SCHEMA = 1
ID = re.compile(r"i[0-9a-f]{10}")
PACKAGE = re.compile(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+")
LOCALE = re.compile(r"[a-z]{2,3}(-[A-Z][a-z]{3})?(-([A-Z]{2}|[0-9]{3}))?")
TIMEZONE = re.compile(r"[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}")
SIZE = re.compile(r"[0-9]{2,5}x[0-9]{2,5}(@[0-9.]{1,6}|px@[0-9.]{1,6}dpi)?")
# The names DeviceProfile.java and Fold.java know (scripts/instance-check.py compares them).
DEVICES = ("phone", "foldable", "tablet", "desktop", "tv", "watch", "wear", "watch-small", "watch-large", "auto", "xr", "glasses",
           "galaxy-s25", "galaxy-s25-plus", "galaxy-s25-ultra", "galaxy-a56", "pixel-10-pro-fold", "galaxy-z-fold7",
           "galaxy-z-flip7", "galaxy-z-trifold")
# As `apksim --window` has them. nofocus: in front of the other windows, the keyboard left where it is.
WINDOWS = ("front", "nofocus", "background", "minimized", "hidden", "canvas")
FIELDS = {"schema", "id", "name", "app", "device", "identity", "slot", "proxy", "category", "tags", "note", "created"}
SPEC = {"name", "apk", "device", "locale", "timezone", "proxy", "category", "tags", "note", "adb", "kind", "phone", "native"}
OPTIONAL = {"adb", "kind", "phone", "native", "identitySeed"}
EMULATOR = "emulator"  # the `kind` of an instance that android_emulator.py runs; one that apksim runs has none
# The console ports of adb's emulator range, one per device it can list as emulator-N. From the top, because a real
# emulator takes the lowest that is free: the first one stays emulator-5554.
EMULATORS = range(5584, 5552, -2)
MAX_BATCH = 200
LIBRARY = re.compile(r"[A-Za-z0-9_.+-]{1,120}\.so")
SLOT = re.compile(r"(?!.*\.device$)[A-Za-z0-9_-][A-Za-z0-9_.-]{0,63}")
# Apps that need more than the defaults for their native libraries, by package. It goes for that package alone, is read at
# each start and saved nowhere, so a correction here reaches the instances there are; an instance's own `native` comes
# before it. docs/instances.md "Apps with settings of their own" says what each is for.
KNOWN_APPS = {
    "com.ss.android.tt.creator": {
        # The first reads its own code and compares it, the second keeps a value in x18, which macOS clears. The others
        # are by the same maker and use x18 too.
        "translate": ["libmetasec_ov.so", "libttffmpeg.so", "libEncryptor.so", "libttmverifylite.so", "libttmplayer.so",
                      "libbytenn.so"],
        "procMaps": True,
    },
}
NO_PROXY = "it has a proxy and apksim has no --proxy yet: opening it would use this Mac's own connection"
BROWSER_PROXY = "APKSIM_BROWSER_PROXY"
# Split the URL only. proxy_host checks the literal itself, as bareHost in native/browser.m does for IPv6.
PROXY_ADDRESS = re.compile(r"(?:http|https|socks5)://(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9.-]+):([0-9]{1,5})")


class Refused(Exception):
    """The command cannot be done; the message says why. Nothing was changed. `code`: the reasons with a name of their
    own, for a program that explains them in its own words."""

    def __init__(self, why, code=None):
        super().__init__(why)
        self.code = code


# Files --------------------------------------------------------------------------------------------------------------

def root():
    return Path(os.path.abspath(ctl.STATE)) / "instances"  # APKSIM_HOME may be relative, and a launch runs in /


def folder(iid):
    """An instance's folder. The id is the only part of a path that comes from outside: its form leaves no way out of
    instances/, and a link in the folder's place is refused."""
    if not ID.fullmatch(iid):
        raise Refused(f"not an instance id: {printable(iid)!r}")
    d = root() / iid
    if d.is_symlink() or not d.is_dir():
        raise Refused(f"no instance {iid}")
    return d


def slot_folder(m):
    """The instance's data slot, checked to be where its name says once links are followed."""
    data = Path(os.path.realpath(ctl.DATA))
    slot = data / m["app"]["package"] / m["slot"]
    for p in (slot, slot.with_name(slot.name + ".device")):
        if os.path.realpath(p) != str(p):
            raise Refused(f"{m['id']}: its data folder is a link to somewhere else")
    return slot


def browser_folder(m):
    """What the instance's own browser keeps for the slot (docs/internals/browser.md "Where the cookies are")."""
    state = Path(os.path.realpath(ctl.STATE))
    kept = state / "browser" / m["app"]["package"] / m["slot"]
    if os.path.realpath(kept) != str(kept):
        raise Refused(f"{m['id']}: its browser's folder is a link to somewhere else")
    return kept


def browser_locks(kept, wait=5.0):
    """Holds the locks on the browser's folder, as its helper does until the engine has written its cookies and gone, a
    moment after the app. The open files; none when there is no browser's folder."""
    held, until = [], time.monotonic() + wait
    for path in sorted(kept.glob(".lock*")):
        held.append(os.open(path, os.O_RDWR | os.O_NOFOLLOW))
        while True:
            try:
                fcntl.flock(held[-1], fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if time.monotonic() > until:
                    for fd in held:
                        os.close(fd)
                    raise Refused("its browser is still closing: try again") from None
                time.sleep(0.1)
    return held


def write_file(path, text):
    """Whole or not at all, readable by this user alone."""
    tmp = path.with_name(f".{path.name}.{os.getpid()}.{secrets.token_hex(4)}")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        with os.fdopen(fd, "w") as f:
            f.write(text)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    except BaseException:
        tmp.unlink(missing_ok=True)
        raise


def printable(s):
    return "".join(c if c.isprintable() else "?" for c in str(s))


def text(value, what, limit, lines=False):
    if not isinstance(value, str):
        raise Refused(f"{what} must be text")
    # Joiners too: emoji and several scripts are spelled with them, and they show nothing by themselves.
    if any(not (c.isprintable() or c in "\u200c\u200d" or lines and c in "\n\t") for c in value):
        raise Refused(f"{what} has control characters")
    if len(value) > limit:
        raise Refused(f"{what} is longer than {limit} characters")
    return value


def labels(m):
    """The fields `set` can change, checked."""
    m["name"] = text(m["name"], "name", 120).strip()
    if not m["name"]:
        raise Refused("name is empty")
    if m["category"] is not None:
        m["category"] = text(m["category"], "category", 60).strip() or None
    if not isinstance(m["tags"], list) or len(m["tags"]) > 32:
        raise Refused("tags must be a list of at most 32")
    tags = (text(t, "tag", 40).strip() for t in m["tags"])
    m["tags"] = list(dict.fromkeys(t for t in tags if t))
    m["note"] = text(m["note"], "note", 4000, lines=True)
    if m.get("kind") == EMULATOR and m.get("adb", True) is not True:
        raise Refused("adb always sees an Android emulator: it cannot be turned off")
    if not m.get("native", True):
        m.pop("native")  # nothing of its own: the app's
    if "native" in m:
        check_native(m)
    if m.get("adb", True) is True:
        m.pop("adb", None)  # saved only when off: a file from before the switch means on, and older versions read this one
    elif m["adb"] is not False:
        raise Refused("adb must be true or false")
    return m


def check_native(m):
    """An instance's own settings for its app's native libraries: `translate`, a list of file names, and `procMaps`."""
    n = m["native"]
    if m.get("kind") == EMULATOR:
        raise Refused("an Android emulator runs native libraries as they are: it has no settings for them")
    if not isinstance(n, dict) or set(n) - {"translate", "procMaps"} or not isinstance(n.get("procMaps", True), bool):
        raise Refused("native takes translate (a list of library names) and procMaps (true or false)")
    names = n.get("translate", [])
    if not isinstance(names, list) or len(names) > 64 or not all(isinstance(x, str) and LIBRARY.fullmatch(x) for x in names):
        raise Refused("translate must be a list of at most 64 library names, as libfoo.so")
    if "translate" in n:
        n["translate"] = list(dict.fromkeys(names))


def native(m):
    """What a launch is told: the app's known settings, and before them the instance's own."""
    if "kind" in m:
        return {}
    said = {**KNOWN_APPS.get(m["app"]["package"], {}), **m.get("native", {})}
    return {k: v for k, v in said.items() if v}


def check_device(name):
    """A device `apksim --device` takes: one of its own, a size, or one of the catalogue's as BRAND/DEVICE[/MODEL]. A model
    code may have spaces and slashes. Whether the catalogue has it is asked once, when an instance is made (Devices)."""
    if isinstance(name, str) and (name in DEVICES or SIZE.fullmatch(name)):
        return
    parts = name.split("/", 2) if isinstance(name, str) and name.isprintable() and len(name) <= 200 else []
    if len(parts) < 2 or not all(p.strip() for p in parts) or name.startswith("-"):
        raise unknown_device(name)


def unknown_device(name):
    return Refused(f"unknown device {printable(name)!r} ({', '.join(DEVICES)}, or a size: WxH[@density], WxHpx@Ndpi)")


class Devices:
    """The names of real devices, as `apksim devices show` answers for them: each is asked once, several at a time."""

    def __init__(self, launcher):
        self.launcher, self.answers = launcher, {}

    def ask(self, names):
        """Looks up those that are not apksim's own; `named` says what became of each."""
        ours = lambda n: n in DEVICES or SIZE.fullmatch(n)
        new = {n for n in names if isinstance(n, str) and n and not ours(n)} - set(self.answers)
        with concurrent.futures.ThreadPoolExecutor(8) as pool:
            self.answers.update(zip(new, pool.map(self.show, new)))

    def named(self, name):
        """The name to save: in the catalogue's spelling and with the model code, so that every start is the same device."""
        got = self.answers.get(name) if isinstance(name, str) else None
        if isinstance(got, Refused):
            raise got
        check_device(got or name)
        return got or name

    def show(self, name):
        # It is one argument, and never an option.
        if name.startswith("-") or not name.isprintable() or len(name) > 200:
            return unknown_device(name)
        try:
            r = subprocess.run([self.launcher, "devices", "show", name, "--json"], stdin=subprocess.DEVNULL,
                               capture_output=True, timeout=60)
        except (OSError, subprocess.TimeoutExpired) as e:
            return Refused(f"device {name!r} cannot be looked up: {printable(e)}")
        if r.returncode:
            why = printable(r.stderr.decode("utf-8", "replace").strip().split("\n")[0])
            # An apksim from before the catalogue: what these say is that it has no `devices` command.
            if not why or "unknown option devices" in why or "'devices' is not a command" in why:
                return unknown_device(name)
            return Refused(why)
        try:
            d = json.loads(r.stdout)
            if d["format"] != 1:
                raise ValueError
            if d["runnable"] is not True:
                return Refused(f"device {name!r}: {printable(d.get('reason') or 'apksim cannot run it')}")
            name = d["device"]
            check_device(name)
            if name.count("/") == 1:
                # The key alone is the model the catalogue calls the usual one, which a later catalogue may change. When
                # the code is not known here (several, or no list of them), the key is all there is to save.
                model = next((f["value"] for f in d["fields"] if f["key"] == "ro.product.model"), None)
                if model in d["models"]:
                    name += "/" + model
                    check_device(name)
            return name
        except (ValueError, KeyError, TypeError, RecursionError):
            return Refused(f"device {name!r}: `apksim devices show` answered in a form this version does not know")


def check_region(locale, timezone):
    if locale is not None and not (isinstance(locale, str) and LOCALE.fullmatch(locale)):
        raise Refused(f"bad locale {printable(locale)!r} (as en-US)")
    if timezone is not None and not (isinstance(timezone, str) and TIMEZONE.fullmatch(timezone)):
        raise Refused(f"bad time zone {printable(timezone)!r} (as Europe/Berlin)")


def proxy_host(host):
    """No DNS lookup. A URL must bracket IPv6; the separate host field may also give it bare."""
    if not isinstance(host, str) or not 0 < len(host) <= 253:
        return False
    try:
        if ":" in host or host.startswith("["):
            literal = host[1:-1] if host.startswith("[") and host.endswith("]") else host
            if "%" in literal:  # zone IDs are not accepted by the browser
                return False
            ipaddress.IPv6Address(literal)
            return True
        labels = (host[:-1] if host.endswith(".") else host).split(".")
        # Chromium treats a numeric last label as IPv4, even single numbers and hex. Require dotted
        # decimal without leading zeros so the resolver exclusion names the same host.
        if re.fullmatch(r"[0-9]+|0[xX][0-9a-fA-F]*", labels[-1]):
            return str(ipaddress.IPv4Address(host)) == host
        return all(re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?", label) for label in labels)
    except ValueError:
        return False


def check_proxy(p, *, saved=False):
    """A proxy is kept but not used yet. Its password is never here: `secret` names a Keychain item."""
    if p is None:
        return
    if not isinstance(p, dict) or set(p) - {"scheme", "host", "port", "secret"}:
        raise Refused("proxy takes scheme, host, port and secret (the name of a Keychain item, never a password)")
    if p.get("scheme") not in ("socks5", "http"):
        raise Refused("proxy scheme must be socks5 or http")
    host = p.get("host")
    if saved:
        # Retain the old manifest alphabet, plus bracketed literals. A saved proxy always blocks start,
        # even when its address would be refused for a new instance.
        if not isinstance(host, str) or not re.fullmatch(r"[A-Za-z0-9.:_-]{1,253}|\[[0-9A-Fa-f:.]{1,251}\]", host):
            raise Refused("bad proxy host")
    elif not proxy_host(host):
        raise Refused("bad proxy host: use a host name, full IPv4 or IPv6")
    if type(p.get("port")) is not int or not 0 < p["port"] < 65536:
        raise Refused("bad proxy port")
    secret = p.get("secret")
    if secret is not None and not (isinstance(secret, str) and re.fullmatch(r"keychain:[A-Za-z0-9._/-]{1,200}", secret)):
        raise Refused("proxy secret must be keychain:NAME, never the password")


def load(iid):
    """instance.json, checked in full: what it says becomes launch options and paths that are deleted."""
    d = folder(iid)
    try:
        fd = os.open(d / "instance.json", os.O_RDONLY | os.O_NOFOLLOW)
        with os.fdopen(fd) as f:
            m = json.load(f)
        if not isinstance(m, dict) or set(m) - OPTIONAL != FIELDS or m.get("kind", EMULATOR) != EMULATOR:
            raise Refused("its fields are not those of this version")
        if m["schema"] != SCHEMA:
            raise Refused(f"schema {printable(m['schema'])} is not {SCHEMA}")
        if m["id"] != iid or m["slot"] != iid:
            raise Refused("it is another instance's")
        app, who = m["app"], m["identity"]
        if (not isinstance(app, dict) or set(app) - {"file"} != {"package", "apk"} or not all(isinstance(v, str) for v in app.values())
                or "/" in app.get("file", "")):
            raise Refused("bad app")
        if not PACKAGE.fullmatch(app["package"]):
            raise Refused("bad package name")
        if not os.path.isabs(app["apk"]):
            raise Refused("the APK's path is not absolute")
        app["apk"] = kept_apks.here(root(), app["apk"])
        if not isinstance(who, dict) or set(who) != {"serial", "androidID", "locale", "timezone"}:
            raise Refused("bad identity")
        for key, form in (("serial", r"[A-Z0-9]{8,20}"), ("androidID", r"[0-9a-f]{16}")):
            if "kind" in m and who[key] is None:
                continue
            if not isinstance(who[key], str) or not re.fullmatch(form, who[key]):
                raise Refused("bad identity")
        check_region(who["locale"], who["timezone"])
        check_device(m["device"])
        check_proxy(m["proxy"], saved=True)
        if "phone" in m:
            if "kind" in m:
                raise Refused("an Android emulator instance has no simulated phone profile")
            try:
                m["phone"] = phone_profile.validate_saved(m["phone"])
            except phone_profile.Invalid as e:
                raise Refused(f"bad phone: {e}") from None
        if "identitySeed" in m and ("kind" in m or not isinstance(m["identitySeed"], str) or not SLOT.fullmatch(m["identitySeed"])):
            raise Refused("bad identitySeed")
        if type(m["created"]) is not int or not 0 <= m["created"] < 1 << 53:
            raise Refused("bad creation time")
        return labels(m)
    except Refused as e:
        raise Refused(f"{iid}: instance.json: {e}") from None
    except (OSError, ValueError, RecursionError) as e:
        if not d.is_dir():
            raise Refused(f"no instance {iid}") from None  # deleted meanwhile
        raise Refused(f"{iid}: instance.json cannot be read: {printable(e)}") from None


def save(d, m):
    write_file(d / "instance.json", json.dumps(m, indent=2, sort_keys=True, ensure_ascii=False) + "\n")


def ids():
    try:
        names = os.listdir(root())
    except FileNotFoundError:
        return []
    return sorted(n for n in names if ID.fullmatch(n) and (root() / n).is_dir() and not (root() / n).is_symlink())


# Processes ------------------------------------------------------------------------------------------------------------

def run_lock(d):
    """The lock a launch holds from before its process starts until after it ended, or None while one does. It is an
    flock on an open file, which the launch's wrapper inherits, so it cannot outlive the wrapper or be left behind."""
    tries = 0
    while True:
        try:
            fd = os.open(d / "run.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600)
        except FileNotFoundError:
            raise Refused(f"no instance {d.name}") from None  # deleted meanwhile
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            os.close(fd)
            tries += 1
            if tries > 10:
                return None
            time.sleep(0.02)  # run_locked holds it for a moment as it looks
            continue
        try:
            if os.path.samestat(os.fstat(fd), os.stat(d / "run.lock")):
                return fd
        except FileNotFoundError:
            pass
        os.close(fd)


def closed_lock(d, otherwise):
    """run.lock, for what needs the instance closed. Refused with `otherwise` while it is open."""
    iid, lock = d.name, run_lock(d)
    if lock is None:
        if not copying(d):
            raise otherwise
        what = copying_what(d)
        if what == "delete":
            raise Refused(f"no instance {iid}: it is being deleted")
        raise Refused(f"{iid} is being backed up or restored: wait for that" if what in ("backup", "restore") else
                      f"{iid}: its APK is being copied: wait for that", "copying")
    return lock


def copy_lock(d, what=""):
    """The sign that whoever holds run.lock does so to copy, not to open the instance: a second lock, taken after
    run.lock and let go after it, which goes with its process however that ends. Its file says `what` is being copied
    when that is the data ("backup" or "restore"), and nothing for an APK. A `delete` says "delete" there: from then on
    there is no instance to wait for."""
    fd = os.open(d / "copy.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600)
    fcntl.flock(fd, fcntl.LOCK_EX)
    os.ftruncate(fd, 0)
    os.write(fd, what.encode())
    return fd


def moving(d):
    """"backup" or "restore" while the data of an instance of apksim's is being copied for one, else None."""
    what = copying_what(d)
    return what if what in ("backup", "restore") else None


def copying_what(d):
    """What copy.lock's holder says it does, else None. It counts only while the lock is held, so a command that was
    killed leaves nothing behind."""
    if not copying(d):
        return None
    try:
        return (d / "copy.lock").read_text()
    except (OSError, ValueError):
        return None


def data_lock(d, how):
    """push.lock: `push` holds it shared while it writes into the storage, and a backup or a restore takes it whole
    before it touches the data. Unlike asking `moving` first, nothing can come between the look and the write."""
    try:
        fd = os.open(d / "push.lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600)
    except FileNotFoundError:
        raise Refused(f"no instance {d.name}") from None  # deleted meanwhile
    try:
        fcntl.flock(fd, how)
    except BaseException:
        os.close(fd)
        raise
    return fd


def run_locked(d):
    return locked(d / "run.lock")


def closed_without_pushes(d, otherwise, wait=5.0):
    """run.lock and push.lock whole, as `delete` needs them: a push under way would make the folders of its files again
    behind the delete. It waits this long for one to end and then refuses. It does not hold run.lock as it waits, which
    would say that the instance runs: it takes it once push.lock is free, and then push.lock without waiting, in the
    order of a backup."""
    until = time.monotonic() + wait
    while True:
        if run_locked(d):  # open, or being copied: that is refused at once
            os.close(closed_lock(d, otherwise))
        try:
            os.close(data_lock(d, fcntl.LOCK_EX | fcntl.LOCK_NB))  # no push now
            lock = closed_lock(d, otherwise)
            try:
                return lock, data_lock(d, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BaseException:
                os.close(lock)
                raise
        except BlockingIOError:  # one is under way, or came in between
            if time.monotonic() > until:
                iid = d.name  # the manager finds its sentences by how they begin (CoreWordsTests)
                raise Refused(f"{iid} has files being copied into it: delete it when that is done") from None
            time.sleep(0.1)


def copying(d):
    return locked(d / "copy.lock")


def launched(d):
    """Whether a launch holds run.lock, and not `set --apk`. Looked at again at the end, as that may let go in between."""
    return run_locked(d) and not copying(d) and run_locked(d)


def locked(file):
    try:
        fd = os.open(file, os.O_RDONLY | os.O_NOFOLLOW)
    except OSError:
        return False
    try:
        fcntl.flock(fd, fcntl.LOCK_SH | fcntl.LOCK_NB)
        return False
    except BlockingIOError:
        return True
    finally:
        os.close(fd)


def slot_holder(slot):
    """The PID that holds one of the data slot's locks now, as the kernel says it: the instance's app, or None. A number
    read from a file could be another process's by now; this one cannot."""
    try:
        files = ctl.open_locks(str(slot))
    except OSError:
        return None
    try:
        for fd in files:
            if sys.platform == "darwin":  # struct flock: start, len, pid, type, whence
                form, at = "qqihh", 2
                ask = struct.pack(form, 0, 0, 0, fcntl.F_WRLCK, 0)
            else:  # type, whence, start, len, pid
                form, at = "hhqqi4x", 4
                ask = struct.pack(form, fcntl.F_WRLCK, 0, 0, 0, 0)
            got = struct.unpack(form, fcntl.fcntl(fd, fcntl.F_GETLK, ask))
            kind = got[3] if sys.platform == "darwin" else got[0]
            if kind != fcntl.F_UNLCK and got[at] > 0:
                return got[at]
        return None
    finally:
        ctl.close_locks(files)


class NotSent(OSError):
    """No connection, so the instance never saw the command."""


def control(port, cmd, timeout=2.0):
    try:
        s = socket.create_connection(("127.0.0.1", port), timeout=timeout)
    except OSError as e:
        raise NotSent(str(e)) from e
    with s:
        s.settimeout(timeout)
        s.sendall(cmd.encode() + b"\n")
        with s.makefile("rb") as f:
            return f.readline(65536).decode("utf-8", "replace").strip()


def control_port(pid, name="control.port"):
    try:
        port = int((Path(ctl.STATE) / "tmp" / str(pid) / name).read_text())
    except (OSError, ValueError):
        return None
    return port if 0 < port < 65536 else None


def adb_serial(pid):
    """The serial adb lists the instance's app under, or None without an adb port (--adb emulator:N, AdbServer)."""
    port = control_port(pid, "adb.port")
    return None if port is None else f"emulator-{port - 1}" if port - 1 in EMULATORS else f"localhost:{port}"


def stats(pid, port, slot, timeout=2.0):
    """The instance's `stats`, or None when what answers on the port is not this process on this slot."""
    try:
        reply = control(port, "stats", timeout)
    except OSError:
        return None
    # data= can hold spaces (the state folder's), so it is taken between its neighbours.
    who = re.search(r" pid=(\d+) data=(.*) clockAheadMs=", reply)
    if not who or int(who[1]) != pid or os.path.realpath(who[2]) != str(slot):
        return None
    return {k: int(v) for k, v in re.findall(r"(\w+)=(-?\d+)(?= |$)", reply[:who.start() + 1])}


FRAME = re.compile(rb"^.*\bfirst-frame\s+(\d+) ms", re.M)
EXIT = re.compile(rb"^\[apksim\] exit (\d+): (.*)$", re.M)
frames = {}  # an instance's folder and when it was opened -> ms to the first frame, once seen


def first_frame(d):
    """How long the launch that runs now took to its first frame, or None before it."""
    try:
        key = (d, (d / "opened").stat().st_mtime_ns)
        if key not in frames:
            with open(d / "log", "rb") as f:
                found = FRAME.search(f.read(4 << 20))
            if not found:
                return None
            frames[key] = int(found[1])
        return frames[key]
    except OSError:
        return None


def tail(log, size=16384):
    try:
        with open(log, "rb") as f:
            f.seek(max(0, os.fstat(f.fileno()).st_size - size))
            return f.read()
    except OSError:
        return b""


def last_exit(d):
    """How the last launch ended: its status, and why. That is apksim's own line about it, or the last line of a launch
    that never drew (the launcher's refusal). An app that drew and left no such line was ended from outside (`kill -9`;
    a warm launch's client then says 134): the last line of its log is about something else, so the reason is empty."""
    try:
        code = int((d / "exit").read_text())
    except (OSError, ValueError):
        return None
    end = tail(d / "log")
    said = EXIT.findall(end)
    lines = [l for l in end.splitlines() if l.strip()]
    why = said[-1][1] if said else lines[-1] if lines and code and first_frame(d) is None else b""
    return {"code": code, "reason": printable(why.decode("utf-8", "replace"))[:400]}


def ask_to_stop(d, until):
    """Notes that the instance is asked to stop: however it ends before `until` (seconds since 1970) is no failure. A
    `stop` that was itself killed leaves the note behind, and what happens later has nothing to do with it."""
    (d / "stopping").write_text(str(until))


def asked_to_stop(d):
    try:
        until = float((d / "stopping").read_text() or "inf")
    except (OSError, ValueError):
        return False
    try:
        return (d / "exit").stat().st_mtime <= until
    except OSError:
        return time.time() <= until


def view(iid):
    """One row of `list`: what is saved and what is so now. Nothing here is remembered between calls but what the
    kernel and the files say, so any copy of this script (or of a program over it) finds running instances again."""
    d = folder(iid)
    try:
        m = load(iid)
        if "kind" in m:
            return view_emulator(d, m)
        slot = slot_folder(m)
    except Refused as e:
        if not d.is_dir():
            raise  # deleted meanwhile: no row
        return {"id": iid, "state": "broken", "error": str(e)}
    row = {k: m[k] for k in FIELDS - {"schema"}}
    if "phone" in m:
        row["phone"] = m["phone"]
    if native(m):
        row["native"] = native(m)
    row.update(app={"file": None, **m["app"]}, adb=m.get("adb", True), kept=kept_apks.is_kept(root(), m["app"]["apk"]),
               backup=android_emulator.backed_up(d))
    pid, has_launch = slot_holder(slot), launched(d)
    doing = moving(d)  # after the slot: whoever holds it for a copy said so before
    if doing:
        pid, has_launch = None, False  # who holds the slot and run.lock is the copy, not the app
        row["stage"] = doing
    elif pid and not has_launch:
        pid = slot_holder(slot)  # a copy may have ended between the two looks: it lets go of the slot first
    port = control_port(pid) if pid else None
    frame = first_frame(d) if has_launch else None
    ended = None if has_launch or pid or doing else last_exit(d)
    asked = asked_to_stop(d)
    if has_launch or pid:
        # A slot held without a launch of ours: somebody runs apksim --data-slot ID.
        state = "stopping" if asked else "running" if frame is not None or not has_launch else "opening"
    else:
        state = "failed" if ended and ended["code"] and not asked else "stopped"
    row.update(state=state, pid=pid, port=port, adbSerial=adb_serial(pid) if pid else None, firstFrameMs=frame,
               exit=ended, log=str(d / "log"), data=str(slot), blocked="proxy" if m["proxy"] is not None else None)
    try:
        row["opened"] = int((d / "opened").stat().st_mtime)
    except OSError:
        row["opened"] = None
    return row


def push(iid, files):
    """Copies pictures and videos into an instance's storage: the rows of `push --json`, one for each file."""
    d = folder(iid)
    m = load(iid)
    held = None
    if "kind" in m:
        pid, port = android_emulator.emulator(d)
        sdk = pid and android_emulator.sdk_of(d)
        if not pid or android_emulator.adb(sdk, port, "shell", "getprop", "sys.boot_completed") != "1":
            raise Refused(f"{iid}: open the Android emulator first, and wait until it is up")
        if not android_emulator.answers(d, sdk, port):
            raise Refused(f"{iid}: what answers as {android_emulator.serial(port)} is another emulator")
        copy = lambda file: media_push.to_device(
            lambda *words, **how: android_emulator.adb(sdk, port, *words, **how), file)
    else:
        busy = Refused(f"{iid} is being backed up or restored, or deleted: wait for that")
        try:
            held = data_lock(d, fcntl.LOCK_SH | fcntl.LOCK_NB)  # until the last file is in
        except BlockingIOError:
            raise busy from None
        slot = slot_folder(m)
        device = slot.with_name(slot.name + ".device")
        refusal = (busy if moving(d) else  # one that waits for the pushes before this one
                   # What the next launch takes back of it would take these files along.
                   Refused(f"{iid}: a restore of it was cut short: open it once first") if (d / "restore.old").exists() else
                   None if device.is_dir() else Refused(f"{iid}: open it once first: its storage is not there yet"))
        if refusal:
            os.close(held)
            raise refusal
        # From the state folder, which the app cannot replace, down: it may write what is below.
        state, below = os.path.realpath(ctl.STATE), ("cache", "data", m["app"]["package"], device.name, "sdcard")
        copy = lambda file: media_push.to_storage(state, file, below)
    rows = []
    try:
        for file in files:
            try:
                rows.append({"file": file, "ok": True, "to": copy(file), "error": None})
            except (media_push.Unfit, OSError) as e:
                why = e.strerror if isinstance(e, OSError) else str(e)
                rows.append({"file": file, "ok": False, "to": None, "error": why})
    finally:
        if held is not None:
            os.close(held)
    return rows


def view_emulator(d, m):
    """The same row for an Android emulator, whose `pid` and `adbSerial` are the emulator's. More than in the others':
    `kind`, `stage` (what it is doing before the app is open, that the app was not installed or did not
    open, or with its backup), `refusal` (why it was not installed), `windowed`, and when it was backed up."""
    (pid, port), has_launch, asked = android_emulator.emulator(d), launched(d), asked_to_stop(d)
    doing = android_emulator.stage(d) if has_launch else None
    frame = first_frame(d) if has_launch and doing != "copying" else None  # the log is the last launch's until then
    ended = None if has_launch or pid else last_exit(d)
    if doing in ("backup", "restore"):
        state = "stopped"
    elif has_launch or pid:
        state = ("stopping" if asked else
                 "running" if frame is not None or not has_launch or doing in ("unopened", "refused") else "opening")
    else:
        state = "failed" if ended and ended["code"] and not asked else "stopped"
    row = {k: m[k] for k in FIELDS - {"schema"}}
    row.update(app={"file": None, **m["app"]}, kind=m["kind"], adb=True, kept=kept_apks.is_kept(root(), m["app"]["apk"]),
               state=state, stage=doing, pid=pid, port=None,
               refusal=android_emulator.refusal(d) if has_launch else None,
               adbSerial=android_emulator.serial(port) if pid else None, firstFrameMs=frame, exit=ended,
               log=str(d / "log"), data=str(d / "avd"), blocked="proxy" if m["proxy"] is not None else None,
               windowed=android_emulator.windowed(pid) if pid else None, backup=android_emulator.backed_up(d))
    try:
        row["opened"] = int((d / "opened").stat().st_mtime)
    except OSError:
        row["opened"] = None
    return row


# Commands ---------------------------------------------------------------------------------------------------------------

def package_only(apk):
    with apk_info.App(apk) as app:
        return {"package": app.package}


def inspect(apk, read=apk_info.describe):
    """What an APK or a set of splits says of its app: package, version, label, icon."""
    try:
        app = read(apk)
    except apk_info.Unreadable as e:
        raise Refused(f"cannot read the APK {printable(apk)}: {printable(e)}") from None
    if not PACKAGE.fullmatch(app["package"]):
        raise Refused(f"{printable(apk)} names no package")
    return app


def report(apks, as_json):
    """`inspect`: every file is answered for, and the status says whether all could be read."""
    rows = []
    for apk in apks:
        try:
            rows.append({"apk": apk, **inspect(os.path.abspath(apk)), "error": None})
        except Refused as e:
            rows.append({"apk": apk, "error": str(e)})
            print(f"apksim instance inspect: {e}", file=sys.stderr)
    if as_json:
        print(json.dumps(rows, ensure_ascii=False))
    else:
        for r in rows:
            if not r["error"]:
                print(f"{r['package']}  {r['label']}")
    return 1 if any(r["error"] for r in rows) else 0


def describe(spec, apps, devices):
    """A new instance's instance.json from what was asked for."""
    if not isinstance(spec, dict):
        raise Refused("an instance is described by a JSON object")
    if set(spec) - SPEC:
        raise Refused(f"cannot be given: {', '.join(sorted(printable(k) for k in set(spec) - SPEC))} (known: {', '.join(sorted(SPEC))})")
    if not isinstance(spec.get("apk"), str) or not spec["apk"]:
        raise Refused("which APK? (apk)")
    apk = os.path.abspath(spec["apk"])
    if apk not in apps:
        apps[apk] = inspect(apk)
    package = apps[apk]["package"]
    if spec.get("kind") not in (None, EMULATOR):
        raise Refused(f"unknown kind {printable(spec['kind'])!r} ({EMULATOR}, or none for apksim itself)")
    emulated = spec.get("kind") == EMULATOR
    if emulated:
        if spec.get("device") not in (None, android_emulator.DEVICE):
            raise Refused(f"an Android emulator instance has the display of {android_emulator.DEVICE} and no other device's")
        if spec.get("locale") or spec.get("timezone"):
            raise Refused("an Android emulator keeps its language and time zone in its own Settings: they cannot be given here")
        if spec.get("phone") is not None:
            raise Refused("an Android emulator instance has no simulated phone profile")
        device = android_emulator.DEVICE
        unusable(None, android_emulator.find_sdk)  # said now, not at the first start
    else:
        device = devices.named(spec.get("device") or "phone")
    check_region(spec.get("locale"), spec.get("timezone"))
    check_proxy(spec.get("proxy"))
    letters = string.ascii_uppercase + string.digits
    iid = "i" + secrets.token_hex(5)
    phone = None
    if not emulated:
        try:
            phone = phone_profile.make(iid, spec.get("phone"))
        except phone_profile.Invalid as e:
            raise Refused(f"bad phone: {e}") from None
    made = labels({
        "schema": SCHEMA, "id": iid, "slot": iid,
        "name": spec.get("name") or f"{apps[apk]['label'][:80] or package.rsplit('.', 1)[-1]} {iid[-4:]}",
        "app": {"package": package, "apk": apk}, "device": device,
        # As DeviceIdentity.defaultSerial makes them: a letter first and a digit second.
        "identity": {"serial": secrets.choice(string.ascii_uppercase) + secrets.choice(string.digits)
                     + "".join(secrets.choice(letters) for _ in range(9)),
                     "androidID": secrets.token_hex(8),
                     "locale": spec.get("locale"), "timezone": spec.get("timezone")},
        "proxy": spec.get("proxy"), "category": spec.get("category"), "tags": spec.get("tags") or [],
        "note": spec.get("note") or "", "adb": spec.get("adb", True), "created": int(time.time()),
        **({"native": spec["native"]} if spec.get("native") is not None else {}),
        **({"kind": EMULATOR} if emulated else {"phone": phone})})
    if emulated:
        made["identity"].update(serial=None, androidID=None)  # Android's own, inside the emulator: not known here
    return made


def create(specs, launcher, fill=None):
    if not specs or len(specs) > MAX_BATCH:
        raise Refused(f"1 to {MAX_BATCH} instances at a time")
    apps, devices, made = {}, Devices(launcher), []
    devices.ask([s.get("device") for s in specs if isinstance(s, dict)])
    new = []
    for i, spec in enumerate(specs):
        try:
            new.append(describe(spec, apps, devices))
        except Refused as e:
            raise Refused(f"instance {i + 1} of {len(specs)}: {e}" if len(specs) > 1 else str(e), e.code) from None
    root().mkdir(mode=0o700, parents=True, exist_ok=True)
    if root().is_symlink():
        raise Refused(f"{root()} is a link")
    with kept_apks.lock(root()):
        had = kept_apks.entries(root())
        try:
            copies, called = {}, {}
            for m in new:
                app, apk = m["app"], m["app"]["apk"]
                if apk not in copies:
                    copies[apk], called[apk] = own_copy(apk, app["package"]), file_name(apk)
                app.update(apk=copies[apk], file=called[apk])
            # ids() must never see the folder before its description. Keep the same basename for the
            # emulator. The library lock excludes a sweep until publication; the sweep below takes the
            # staging folder, and after a kill the next one, just as it does an interrupted APK copy. Not
            # sooner: an import writes down there what it moves into place (kept_apks.will_move).
            staging = tempfile.mkdtemp(dir=root() / kept_apks.FOLDER, prefix=".new-")
            for m in new:
                d = Path(staging) / m["id"]
                dest = root() / m["id"]
                if os.path.lexists(dest):
                    raise FileExistsError(errno.EEXIST, os.strerror(errno.EEXIST), str(dest))
                d.mkdir(mode=0o700)
                if "kind" in m:
                    android_emulator.make(d, m["name"], dest)
                if fill:
                    fill(m, d, Path(staging), made)
                save(d, m)
            for m in new:
                dest = root() / m["id"]
                # Listed first, as a signal can come between the rename and the next line. Nobody else's folder can be
                # there to delete: none was when looked at above, and the lock has been held since.
                made.append(dest)
                os.rename(Path(staging) / m["id"], dest)
        except BaseException as e:
            for d in made:
                with contextlib.suppress(OSError):
                    ctl.remove_tree(d)
            kept_apks.undo(root(), had)
            if not isinstance(e, OSError):
                raise
            raise Refused(f"cannot save: {masked(e) if fill else printable(e)}") from None
        finally:
            kept_apks.sweep(root())
    return [m["id"] for m in new]


# Data that comes from somewhere else --------------------------------------------------------------------------------

def masked(e):
    """An OSError of `import` for a message: a file's name in it may hold an account's number, whatever went wrong."""
    said = e.strerror or app_data.shown(str(e))
    return said if e.filename is None else f"{said}: {app_data.shown(os.fsdecode(e.filename))}"


def brought_before(state, package, slot):
    """The instances that already have a copy of this app's data in this slot of this folder, as their files say."""
    out = []
    for iid in ids():
        try:
            said = json.loads((root() / iid / "imported.json").read_text())
            if (said["from"], said["slot"]) == (str(state), slot) and load(iid)["app"]["package"] == package:
                out.append(iid)
        except (OSError, ValueError, KeyError, TypeError, RecursionError):
            pass  # not brought in, or deleted just now
    return out


def stoppable():
    """From now on SIGTERM and SIGHUP end this process as Ctrl-C does, by an exception, so that what was copied is
    deleted on the way out. A signal that is ignored, as under nohup, stays so."""
    def stop(signum, frame):
        for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
            signal.signal(s, signal.SIG_IGN)  # a second one would cut the deleting short
        raise KeyboardInterrupt

    for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        if signal.getsignal(s) != signal.SIG_IGN:
            signal.signal(s, stop)

def slot_serial(slot):
    """DeviceIdentity.defaultSerial: the serial number a launch without --serial has in this slot."""
    h, letters = hashlib.sha256(f"apksim-serial:{slot}".encode()).digest(), string.digits + string.ascii_uppercase
    return chr(ord("A") + h[16] % 26) + chr(ord("0") + h[17] % 10) + "".join(letters[b % 36] for b in h[2:16])

def too_late(came):
    """From now on a signal that stoppable() would end this process by is only noted in `came`: it arrived too late to
    stop what is being done, which is finished and said to be done. One that is ignored stays so."""
    def note(signum, frame):
        came.append(signum)

    for s in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        if signal.getsignal(s) != signal.SIG_IGN:
            signal.signal(s, note)


def properties(file):
    """A java.util.Properties file as far as these keys and values go, which need no escapes but of ":" and "="."""
    try:
        lines = file.read_text("latin-1").splitlines()
    except FileNotFoundError:
        return {}
    pairs = (re.split(r"(?<!\\)[=:]", l, maxsplit=1) for l in lines if l.strip() and l.lstrip()[0] not in "#!")
    return {p[0].strip().replace("\\", ""): p[1].strip() for p in pairs if len(p) == 2}


def slot_android_id(device, slot):
    """The ANDROID_ID the app has in this slot, in the order SlotDevice.installIdentity looks for it."""
    found = (properties(device / "settings.properties").get("secure/android_id") or properties(device / "android-id.properties").get("id")
             or hashlib.sha256(f"apksim-android-id:{slot}".encode()).hexdigest()[:16])
    if not re.fullmatch(r"[0-9a-f]{16}", found):
        raise Refused("the ANDROID_ID saved there is not 16 hexadecimal digits: an instance cannot have it")
    return found


def bring_in(folder, slot, spec, launcher, keep_damaged=False):
    """`import`: a new instance with a copy of the data that an app has in another state folder, which is only read. Its
    locks are held from before the copying until the instance is there, so the app cannot be opened meanwhile, and none
    of it is there after a failure. The answer: the new id, and what was copied."""
    if not SLOT.fullmatch(slot):
        raise Refused(f"not a data slot's name: {printable(slot)!r}")
    given = os.path.abspath(folder)
    state = Path(os.path.realpath(given))
    package = inspect(os.path.abspath(spec["apk"]), package_only)["package"]
    if os.path.lexists(state / "instances" / slot):
        raise Refused("that slot is a saved instance's, whose serial and phone are in its instance.json: only a slot that was "
                      "opened without one can be brought in")
    data = state / "cache" / "data" / package
    parts = {"slot": data / slot, "slot.device": data / f"{slot}.device", "browser": state / "browser" / package / slot}
    if not parts["slot"].is_dir() or not parts["slot.device"].is_dir():
        there = ", ".join(ctl.slot_names(data)) if data.is_dir() else ""
        raise Refused(f"no data of {package} in {printable(state)}, slot {slot}" + (f" (there are: {printable(there)})" if there else ""))
    for p in parts.values():
        if os.path.realpath(p) != str(p):
            raise Refused(f"{printable(p)} is a link to somewhere else")
    held, browser, report = [], [], {}
    try:
        try:
            held = ctl.hold(str(parts["slot"]))
        except BlockingIOError:
            raise Refused("the app is open there: quit it first", "open") from None
        except PermissionError as e:
            raise Refused(f"cannot open its lock file, so whether the app is open there cannot be told: {masked(e)}") from None
        if not held:
            raise Refused("that slot has no lock file, so whether the app is open there cannot be told")
        browser = browser_locks(parts["browser"])
        parts = {n: p for n, p in parts.items() if p.is_dir()}
        android_id = slot_android_id(parts["slot.device"], slot)

        def fill(m, d, staging, made):
            m["identity"].update(serial=slot_serial(slot), androidID=android_id)
            m["phone"], m["identitySeed"] = phone_profile.generate(slot), slot
            own = dict(zip(app_data.PARTS, places(m)))
            for p in own.values():
                if os.path.lexists(p):
                    raise Refused(f"{printable(p)} is there already")
            starts = list(dict.fromkeys((given, str(state))))
            links = [(str(Path(at) / p.relative_to(state)), str(own[n])) for n, p in parts.items() for at in starts]
            into = staging / "data"
            into.mkdir(mode=0o700)
            said, naming = app_data.copy(parts, into, links, [s.encode(c) for s in starts for c in ("utf-8", "utf-16-le")])
            naming += [f"{n}/{rel}" for n, files in said.items() for rel, v in files.items()
                       if v[0] == "link" and any(v[1] == s or v[1].startswith(s + "/") for s in starts)]
            whole, damaged, unknown = 0, [], []
            for n in parts:
                w, bad, no = app_data.databases(into / n, staging)
                whole, damaged, unknown = whole + w, damaged + [f"{n}/{x}" for x in bad], unknown + [f"{n}/{x}" for x in no]
            if damaged and not keep_damaged:
                raise Refused(f"{len(damaged)} of the app's databases are damaged there already, the first {app_data.shown(damaged[0])}: "
                              "nothing was brought in (--keep-damaged brings them in as they are)")
            files = [v for part in said.values() for v in part.values() if v[0] == "file"]
            report.update(files=len(files), bytes=sum(v[3] for v in files), databases=whole, damagedDatabases=len(damaged),
                          uncheckedDatabases=len(unknown), sourcePaths=len(naming))
            write_file(d / "imported.json", json.dumps({**report, "from": str(state), "slot": slot, "names": {
                "damaged": damaged, "unchecked": unknown, "sourcePaths": naming}}, indent=2) + "\n")
            os.sync()
            kept_apks.will_move(staging, m["id"], [own[n] for n in parts])
            for n in parts:
                own[n].parent.mkdir(parents=True, exist_ok=True)
                made.append(own[n])  # first: a signal can come between the move and the next line
                app_data.move(into / n, own[n])

        before = brought_before(state, package, slot)
        try:
            iid = create([{"adb": False, **spec}], launcher, fill)[0]
        except app_data.Bad as e:
            raise Refused(str(e)) from None
        if before:
            report["sameDataAs"] = before
        return iid, report
    except OSError as e:
        raise Refused(f"cannot copy: {masked(e)}") from None
    finally:
        for fd in (*held, *browser):
            os.close(fd)


def places(m):
    """The folders of an instance's data, in the order of app_data.PARTS."""
    slot = slot_folder(m)
    return slot, slot.with_name(slot.name + ".device"), browser_folder(m)


def own_copy(apk, package):
    """The copy of an APK that instances run from. Called with the lock on the copies held until its path is saved. The copy
    is read again, as the file may have been written to since it was looked at."""
    try:
        copy = kept_apks.add(root(), apk)
    except OSError as e:
        full = e.errno in (errno.ENOSPC, errno.EDQUOT)
        raise Refused(f"cannot keep a copy of the APK: {os.strerror(e.errno) if e.errno else printable(e)}", "no-space" if full else None) from None
    found = inspect(copy, package_only)["package"]
    if found != package:
        raise Refused(f"the APK is another app now: {printable(found)}, not {package}")
    kept_apks.touch(root(), copy)
    return copy


def file_name(apk):
    """What an instance's row calls the APK it is given: a copy has the name of the first file with that content, which may
    have been another instance's. One made from a copy gets the name that those with it have, when they have one."""
    if kept_apks.is_kept(root(), apk):
        names = set()
        for iid in ids():
            with contextlib.suppress(Refused):
                app = load(iid)["app"]
                if app["apk"] == apk and "file" in app:
                    names.add(app["file"])
        if len(names) == 1:
            return names.pop()
    return printable(os.path.basename(apk))


def usable_apk(iid, app):
    """Refuses an APK that is not there, or names another package: apksim keeps data under the package the APK names, and
    status, stop and delete look under the one that is saved."""
    if not os.path.exists(app["apk"]):
        raise Refused(f"{iid}: its APK is gone: {printable(app['apk'])}", "no-apk")
    package = inspect(app["apk"], package_only)["package"]
    if package != app["package"]:
        raise Refused(f"{iid}: its APK is another app now: {package}, not {app['package']}", "other-app")


def bring_apk(d, m):
    """An instance from before there were copies gets its own, at its first start since. Without room for one it still
    opens from the original, and the next start tries again."""
    if kept_apks.is_kept(root(), m["app"]["apk"]):
        kept_apks.touch(root(), m["app"]["apk"])
        return m
    try:
        return take_apk(d, m, m["app"]["apk"])
    except (Refused, OSError) as e:
        print(f"apksim instance start: {m['id']}: {printable(e)}", file=sys.stderr)
        return m


def take_apk(d, m, apk, changes=None, phone=None, own=None):
    """Has an instance run from its own copy of `apk`; its data stays. Called with its run.lock held: an open instance
    goes on reading the copy it was opened with, which nothing would keep from being deleted then."""
    old = m["app"]["apk"]
    with kept_apks.lock(root()):
        had = kept_apks.entries(root())
        try:
            app = {**m["app"], "apk": own_copy(apk, m["app"]["package"])}
            if apk != old or app["apk"] != old and "file" not in app:  # its own copy again: what it is called stays
                app["file"] = file_name(apk)
            if "kind" in m and apk == old:
                android_emulator.same_apk(d, old, app["apk"])
            edit(m["id"], {**(changes or {}), "app": app}, phone, own)
        except BaseException:
            kept_apks.undo(root(), had)
            raise
        finally:
            kept_apks.sweep(root())
    return load(m["id"])


@contextlib.contextmanager
def held_closed(iid):
    """The instance's folder, with nothing of it running and none able to start meanwhile."""
    d = folder(iid)
    lock = closed_lock(d, Refused(f"{iid} is open: stop it first", "open"))
    sign = None
    try:
        sign = copy_lock(d)
        m = load(iid)
        if "kind" not in m and slot_holder(slot_folder(m)):  # the app outlived its launcher, and still runs
            raise Refused(f"{iid} is open: stop it first", "open")
        yield d
    finally:
        os.close(lock)
        if sign is not None:
            os.close(sign)


def change_device(iid, changes, name, launcher, apk=None, phone=None, own=None):
    """`set --device`: another device for a closed instance, named as `create` takes it. Only instance.json changes: the
    data slot, the serial, ANDROID_ID, the phone profile and the rest stay, so the old name gives the old device back."""
    m = load(iid)
    if "kind" in m:
        if name != android_emulator.DEVICE:
            raise Refused(f"an Android emulator instance has the display of {android_emulator.DEVICE} and no other device's")
        device = name
    else:
        if not name:
            raise unknown_device(name)
        devices = Devices(launcher)
        devices.ask([name])  # before the instance is held: the catalogue takes a moment
        device = devices.named(name)
    changes = {**changes, "device": device}
    if apk is not None:
        return replace_apk(iid, apk, changes, phone, own)
    with held_closed(iid):
        edit(iid, changes, phone, own)


def replace_apk(iid, apk, changes, phone=None, own=None):
    """`set --apk`: another version of the app, or its file when that was lost."""
    apk = os.path.abspath(apk)
    folder(iid)
    if not os.path.exists(apk):
        raise Refused(f"{iid}: there is no APK at {printable(apk)}", "no-apk")
    with held_closed(iid) as d:
        m = load(iid)
        if phone is not None:
            changed_phone(iid, m, phone)
        if own is not None:
            changed_native(m, *own)  # refused before the copy; made again from what is saved then
        labels({**m, **changes})
        package = inspect(apk, package_only)["package"]
        if package != m["app"]["package"]:
            raise Refused(f"{iid}: that APK is another app: {package}, not {m['app']['package']}", "other-app")
        take_apk(d, m, apk, changes, phone, own)


# The library of APKs: the copies, whether an instance uses them or not.

def add_apk(apk):
    """Its row in the library, with whether it is `new` there."""
    package = inspect(apk, package_only)["package"]
    root().mkdir(mode=0o700, parents=True, exist_ok=True)
    if root().is_symlink():
        raise Refused(f"{root()} is a link")
    with kept_apks.lock(root()):
        had = kept_apks.entries(root())
        try:
            copy = own_copy(apk, package)
        except BaseException:
            kept_apks.undo(root(), had)
            raise
        finally:
            kept_apks.sweep(root())
    of = kept_apks.content(copy)
    return {"id": of, "path": copy, "new": of not in had}


def delete_apk(name):
    """Deletes a copy no instance uses; the answer is its id."""
    if not re.fullmatch(r"[0-9a-f]{6,64}", name):
        raise Refused(f"not the id of an APK in the library: {printable(name)!r}")
    if root().is_symlink():
        raise Refused(f"{root()} is a link")
    if not root().is_dir():
        raise Refused(f"no APK {name} in the library", "no-apk")
    with kept_apks.lock(root()):
        found = [of for of in kept_apks.entries(root()) if of.startswith(name)]
        if len(found) != 1:
            raise Refused(f"several APKs in the library start with {name}" if found else f"no APK {name} in the library",
                          None if found else "no-apk")
        named, unknown = kept_apks.uses(root())
        if found[0] in named:
            raise Refused(f"instances use it: {', '.join(named[found[0]])}", "in-use")
        if unknown:
            raise Refused(f"an instance may use it, as its instance.json cannot be read: {', '.join(unknown)}", "unknown-use")
        kept_apks.sweep(root())
        kept_apks.remove(root(), found[0])
    return found[0]


def apks(as_json):
    rows, unknown = kept_apks.library(root(), inspect_kept)
    total = sum(r["bytes"] for r in rows)
    if as_json:
        print(json.dumps({"apks": rows, "bytes": total, "unknown": unknown}, ensure_ascii=False))
        return 0
    for r in rows:
        by = f"{len(r['instances'])} instance{'' if len(r['instances']) == 1 else 's'}" if r["instances"] else "not used"
        what = printable(r["error"] or f"{r['package']}  {r['version'] or '-'}  {r['label'] or r['file']}")
        print(f"{r['id'][:12]}  {megabytes(r['bytes']):>9}  {time.strftime('%Y-%m-%d', time.localtime(r['used']))}  {by:<12}  {what}")
    print(f"{len(rows)} APK{'' if len(rows) == 1 else 's'}, {megabytes(total)}")
    return 0


def inspect_kept(apk):
    app = apk_info.describe(apk)
    if not PACKAGE.fullmatch(app["package"]):
        raise apk_info.Unreadable("it names no package")
    return app


def megabytes(size):
    return f"{size / 1e6:.1f} MB"


def changed_native(m, translate, maps):
    """An instance's own `native` after `--translate-library` and `--proc-maps`: `default` gives a setting back to the app."""
    n = dict(m.get("native", {}))
    if translate == ["default"]:
        n.pop("translate", None)
    elif translate is not None:
        if set(translate) & {"none", "default"} and len(translate) > 1:
            raise Refused("--translate-library takes library names, or none or default alone")
        n["translate"] = [] if translate == ["none"] else translate
    if maps == "default":
        n.pop("procMaps", None)
    elif maps is not None:
        n["procMaps"] = maps == "on"
    return n


def edit(iid, changes, phone=None, own=None):
    d = folder(iid)
    fd = os.open(d, os.O_RDONLY)  # one writer at a time: a lock on the folder itself
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        m = load(iid)
        if phone is not None:
            changes = {**changes, "phone": changed_phone(iid, m, phone)}
        if own is not None:
            changes = {**changes, "native": changed_native(m, *own)}
        m.update(changes)
        # The folder lock covers every edit, including a change of APK. Only a killed writer
        # can have left one of write_file's unpublished files behind.
        for left in d.glob(".instance.json.*"):
            if re.fullmatch(r"\.instance\.json\.[0-9]+\.[0-9a-f]{8}", left.name) and not left.is_dir():
                left.unlink(missing_ok=True)
        save(d, labels(m))
    finally:
        os.close(fd)


# Holds run.lock (its stdin) for as long as the launch lasts, and leaves the status behind. Only it holds the lock: what
# it runs gets /dev/null, so an app's leftover child cannot keep an instance "running".
WRAPPER = 'echo $$ >"$1/wrapper"; D=$1; shift; "$@" </dev/null >"$D/log" 2>&1; echo $? >"$D/exit"'


def take_place(iid):
    """The window's place among those of the open instances: the lowest that none of them has (--window-cascade), so
    windows opened together do not cover each other, and one closed leaves its place to the next. Called with the
    instance's run.lock held, which is what makes a place taken; the lock on the folder of all of them keeps two
    `start` commands from choosing at the same time."""
    fd = os.open(root(), os.O_RDONLY)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        taken = set()
        for other in ids():
            if other != iid and launched(root() / other):
                try:
                    taken.add(int((root() / other / "place").read_text()))
                except (OSError, ValueError):
                    pass  # open without a window of ours
        place = next(n for n in range(len(taken) + 1) if n not in taken)
        (root() / iid / "place").write_text(str(place))
        return place
    finally:
        os.close(fd)


def number(path):
    try:
        return int(path.read_text())
    except (OSError, ValueError):
        return None


def adb_place(iid):
    """The console port the instance asks for, N of emulator-N: the same each time, so its serial can be written down.
    It is chosen at the first start, among those nothing listens on now: one no other instance has, or with more than
    sixteen instances one the fewest have. The runtime looks elsewhere if it is taken after all."""
    def free(n):
        try:
            for port in (n, n + 1):
                with socket.socket() as s:  # no SO_REUSEADDR: with it macOS allows a port another process listens on
                    s.bind(("127.0.0.1", port))
            return True
        except OSError:
            return False

    fd = os.open(root(), os.O_RDONLY)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        mine = root() / iid / "adb"
        if number(mine) in EMULATORS:
            return number(mine)
        others = [number(root() / other / "adb") for other in ids()]
        now = [n for n in EMULATORS if free(n)]
        n = min(now or EMULATORS, key=others.count)  # the first of those with the fewest
        if now:
            mine.write_text(str(n))
        return n
    finally:
        os.close(fd)


def browser_proxy(iid, m):
    """The proxy that the shell gives this launch's browser and WebViews (docs/internals/browser.md "Proxy"), or None. It is
    used or the instance does not open: without it their connections would be this Mac's own. The value can name a
    private host, so no message, log or file repeats it."""
    proxy = os.environ.get(BROWSER_PROXY)
    if not proxy:
        return None
    if "kind" in m:
        raise Refused(f"{iid}: not opened: APKSIM_BROWSER_PROXY does not reach an Android emulator instance: its browser and "
                      "WebViews are Android's own and would use this Mac's own connection")
    address = PROXY_ADDRESS.fullmatch(proxy)
    if not address or not proxy_host(address[1]) or not 0 < int(address[2]) < 65536:
        raise Refused(f"{iid}: not opened: APKSIM_BROWSER_PROXY is not a valid proxy address: use http, https or socks5://HOST:PORT "
                      "with a host name, full IPv4 or bracketed IPv6, without credentials")
    return proxy


def start(iid, launcher, window="nofocus"):
    """Opens an instance; `window` is a --window mode, or None for no window at all (--headless)."""
    d = folder(iid)
    m = load(iid)
    if m["proxy"] is not None:
        raise Refused(f"{iid}: not opened: {NO_PROXY}")
    proxy = browser_proxy(iid, m)
    if "kind" in m:
        return start_emulator(d, m, window)
    slot = slot_folder(m)
    lock = closed_lock(d, Refused(f"{iid} is already open"))
    try:
        # Read again now that no other launch, and no delete, can come between.
        m = load(iid)
        if m["proxy"] is not None:
            raise Refused(f"{iid}: not opened: {NO_PROXY}")
        if slot_holder(slot):
            raise Refused(f"{iid}: its data is in use by process {slot_holder(slot)}")
        usable_apk(iid, m["app"])
        if (d / "restore.old").exists():
            try:
                taken = ctl.hold(str(slot))  # a launch of the slot by hand stays out meanwhile
            except (BlockingIOError, PermissionError):
                raise Refused(f"{iid}: its data is in use: stop it first", "open") from None
            try:
                app_data.recover(d, dict(zip(app_data.PARTS, places(m))), ctl.remove_tree)
            finally:
                ctl.close_locks(taken)
        # What is left of the last launch goes before the APK is copied: that can take long, and this is opening by now.
        for old in ("exit", "stopping", "wrapper", "opened", "place"):
            (d / old).unlink(missing_ok=True)
        if os.path.lexists(d / "log"):
            os.replace(d / "log", d / "log.1")
        (d / "opened").write_text("")
        m = bring_apk(d, m)
        if asked_to_stop(d):
            return
        who = m["identity"]
        cmd = [launcher, "--control", "auto", "--no-autofill", "--data-slot", m["slot"], "--device", m["device"],
               "--serial", who["serial"], "--setting", f"secure:android_id={who['androidID']}"]
        if who["locale"]:
            cmd += ["--locale", who["locale"]]
        if who["timezone"]:
            cmd += ["--timezone", who["timezone"]]
        if "phone" in m:
            cmd += phone_profile.args(m["phone"])
        if "identitySeed" in m:
            cmd += ["--identity-seed", m["identitySeed"]]
        own = native(m)
        for name in own.get("translate", ()):
            cmd += ["--translate-library", name]
        if own.get("procMaps"):
            cmd += ["--proc-maps"]
        if m.get("adb", True):
            cmd += ["--adb", f"emulator:{adb_place(iid)}"]
        if window is None or sys.platform != "darwin":
            cmd += ["--headless"]
        else:
            # The display is the device's, whatever the window's size: what the app reads stays what the profile says.
            cmd += ["--window", window, "--lock-display", "--window-cascade", str(take_place(iid))]
        # The launch is what instance.json says: no saved defaults, nor APKSIM_ options of the shell this came from. Its
        # proxy is the exception, for this launch only.
        keep = ("APKSIM_JAVA", "APKSIM_NO_PIN", "APKSIM_STANDBY", "APKSIM_CANVAS_PREVIEW")
        env = {k: v for k, v in os.environ.items() if not k.startswith("APKSIM_") or k in keep}
        # An empty profile is none: ~/.config/apksim/device.json (a model, features, settings) would be read without it.
        env.update(APKSIM_NO_DEFAULTS="1", APKSIM_DEVICE_PROFILE="", APKSIM_OWNER=m["name"][:64], APKSIM_INSTANCE_ID=iid)
        if proxy:
            env[BROWSER_PROXY] = proxy
        if "APKSIM_HOME" in os.environ:
            env["APKSIM_HOME"] = os.path.abspath(ctl.STATE)
        subprocess.Popen(["/bin/sh", "-c", WRAPPER, "apksim-instance", str(d), *cmd, m["app"]["apk"]],
                         stdin=lock, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, cwd="/", env=env,
                         start_new_session=True)
    finally:
        os.close(lock)


def unusable(iid, do, *given):
    """Runs one of android_emulator's commands; what it refuses is refused here."""
    try:
        return do(*given)
    except android_emulator.Unusable as e:
        raise Refused(f"{iid}: {e}" if iid else str(e), e.code) from None


def start_emulator(d, m, window):
    """It has a window or none: the modes that keep one out of sight open it without."""
    iid = m["id"]
    lock = every = None
    try:
        if not kept_apks.is_kept(root(), m["app"]["apk"]):  # before the lock on all of them: copying can take long
            lock = closed_lock(d, Refused(f"{iid} is already open"))
            m = load(iid)
            usable_apk(iid, m["app"])
            for old in ("exit", "stopping"):
                (d / old).unlink(missing_ok=True)
            (d / "stage").write_text("copying")
            bring_apk(d, m)
        every = os.open(root(), os.O_RDONLY)
        fcntl.flock(every, fcntl.LOCK_EX)
        if lock is None:  # only now: without a stage, one that waits for its turn would count as an open one
            lock = closed_lock(d, Refused(f"{iid} is already open"))
        elif asked_to_stop(d):  # its lock was never let go, so a `stop` found it opening, here too
            return
        m = load(iid)
        if m["proxy"] is not None:
            raise Refused(f"{iid}: not opened: {NO_PROXY}")
        usable_apk(iid, m["app"])
        kept_apks.touch(root(), m["app"]["apk"])
        others = [root() / o for o in ids() if o != iid and (root() / o / "avd").is_dir()]
        unusable(iid, android_emulator.start, d, m, lock, others, launched,
                 window in ("front", "nofocus", "background"))
    finally:
        if lock is not None:
            if android_emulator.stage(d) == "copying":
                (d / "stage").unlink(missing_ok=True)
            os.close(lock)
        if every is not None:
            os.close(every)


def make_locks(*folders):
    """A data slot's lock files (SlotLock), made if they are not there. A link or a folder of that name is the app's."""
    for folder_ in folders:
        folder_.mkdir(parents=True, exist_ok=True)
        with contextlib.suppress(OSError):
            os.close(os.open(folder_ / ".lock", os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW, 0o600))


def keep(iid, what, committing):
    """`backup` and `restore`, with the lock of a launch held: nothing can open it meanwhile. `committing` is called right
    before the step from which the new data is in place (too_late)."""
    d = folder(iid)
    m = load(iid)
    lock = closed_lock(d, Refused(f"{iid} is open: stop it first", "open"))
    held = [lock]
    try:
        if "kind" in m:
            return unusable(iid, getattr(android_emulator, what), d, committing)
        held.append(copy_lock(d, what))  # or `list` would call the instance opening
        held.append(data_lock(d, fcntl.LOCK_EX))  # after that, which turns new pushes away: waits for those under way
        live = dict(zip(app_data.PARTS, places(m)))
        if what == "restore":
            if android_emulator.backed_up(d) is None and not (d / "backup.old").exists():
                raise Refused(f"{iid}: it has no backup of its own", "no-backup")
            make_locks(live["slot"], live["slot.device"])  # there to be held from the start: the restore fills these folders
        try:
            held += ctl.hold(str(live["slot"]))
        except (BlockingIOError, PermissionError):
            raise Refused(f"{iid}: its data is in use: stop it first", "open") from None
        held += browser_locks(live["browser"])
        if what == "backup":
            if not live["slot"].is_dir() and not (d / "restore.old").exists():
                raise Refused(f"{iid}: it was never opened, so there is no data to back up")
            app_data.backup(d, live, int(time.time()), ctl.remove_tree, committing)
        else:
            app_data.restore(d, live, ctl.remove_tree, committing)
    except app_data.Bad as e:
        raise Refused(f"{iid}: {e}") from None
    except ValueError:
        raise Refused(f"{iid}: its backup is damaged: the instance's data stays as it is") from None
    finally:
        # The data's locks first: while one is held, copy.lock has to say who holds it.
        for fd in held[2:] + held[:2]:
            os.close(fd)


def command_line(pid):
    """What a process runs: the last look before a signal."""
    if sys.platform != "darwin":  # the Linux image has no ps
        try:
            return Path(f"/proc/{pid}/cmdline").read_bytes().decode("utf-8", "replace")
        except OSError:
            return ""
    return subprocess.run(["ps", "-ww", "-o", "command=", "-p", str(pid)], capture_output=True).stdout.decode("utf-8", "replace")


def signal_app(slot, sig):
    """Signals the process that holds the slot at this moment, if it is apksim's."""
    pid = slot_holder(slot)
    if pid and "dev.apksim." in command_line(pid) and slot_holder(slot) == pid:
        try:
            os.kill(pid, sig)
        except ProcessLookupError:
            pass


def signal_launch(d, sig):
    """Signals a launch that has no app yet: the wrapper's process group. The wrapper wrote its PID, and holds run.lock
    for all of its life. A `start` or a `delete` holds the lock too, beside the number of a launch long gone, so the
    process must also be the wrapper of this instance."""
    try:
        pid = int((d / "wrapper").read_text())
    except (OSError, ValueError):
        return
    said = command_line(pid) if pid > 1 else ""
    if "apksim-instance" in said and d.name in said and launched(d):
        try:
            os.killpg(pid, sig)
        except (ProcessLookupError, PermissionError):
            pass


def stop_emulator(d, m, wait, force):
    wait = 60.0 if wait is None else wait
    if android_emulator.stage(d) in ("backup", "restore") and launched(d):
        raise Refused(f"{m['id']} is being backed up or restored: wait for that")
    ask_to_stop(d, time.time() + wait + 25)
    done = False
    try:
        done = unusable(m["id"], android_emulator.stop, d, launched, wait, force)
        return done
    finally:
        if not done:
            (d / "stopping").unlink(missing_ok=True)


def stop(iid, wait=None, force=False):
    """Asks this instance's own app to quit, and waits for it: 15 s, or 60 for an Android emulator, which turns Android
    off first. True when it ended (or was not open)."""
    d = folder(iid)
    m = load(iid)
    if "kind" in m:
        return stop_emulator(d, m, wait, force)
    if moving(d):
        raise Refused(f"{iid} is being backed up or restored: wait for that")
    slot = slot_folder(m)

    wait = 15.0 if wait is None else wait

    def ended():
        return not launched(d) and not slot_holder(slot)

    def stayed_ended():
        # A launch ended before its app was up: a standby handed the launch may take the slot for a moment yet.
        for _ in range(5):
            if not ended():
                return False
            time.sleep(0.1)
        return True

    if ended():
        return True
    ask_to_stop(d, time.time() + wait + 15)  # and what --force takes
    try:
        asked, until = None, time.monotonic() + wait
        while time.monotonic() < until:
            if ended() if asked else stayed_ended():
                return True
            pid = slot_holder(slot)
            if pid and pid != asked:
                port = control_port(pid)
                if port and stats(pid, port, slot) is not None:
                    try:
                        control(port, "quit")
                        asked = pid
                    except NotSent:
                        pass  # it still has to be asked
                    except OSError:
                        asked = pid  # it hung up as it went
            elif not pid and asked is None:
                signal_launch(d, signal.SIGTERM)  # nothing of the app has started
            time.sleep(0.1)
        for sig in (signal.SIGTERM, signal.SIGKILL) if force else ():
            signal_app(slot, sig)
            until = time.monotonic() + 3
            while time.monotonic() < until:
                if ended():
                    return True
                time.sleep(0.1)
            signal_launch(d, sig)
        until = time.monotonic() + (3 if force else 0)
        while not ended() and time.monotonic() < until:
            time.sleep(0.1)
        return ended()
    finally:
        if not ended():
            (d / "stopping").unlink(missing_ok=True)


# A delete's last step moves the folder to this name, which no command takes for an instance's: nothing can make a file
# in it again, and what a delete that was cut short left of it is found by the next.
DELETED = ".deleted-"


def folder_lock(d, wait=5.0):
    """The lock on the folder itself, as `edit` takes it: an edit under way ends first. None when it is not let go."""
    fd = os.open(d, os.O_RDONLY | os.O_NOFOLLOW)
    until = time.monotonic() + wait
    while True:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            return fd
        except BlockingIOError:
            if time.monotonic() > until:
                os.close(fd)
                return None
            time.sleep(0.05)


@contextlib.contextmanager
def deleting(d):
    """With run.lock held and every check passed: from here the instance counts as gone. The folder stays locked while it
    is deleted, also under its last name, so no other delete works on it."""
    iid, whole = d.name, folder_lock(d)
    if whole is None:
        raise Refused(f"{iid} is being changed: delete it when that is done")
    sign = None
    try:
        sign = copy_lock(d, "delete")
        ask_to_stop(d, "inf")  # this holds the locks of a launch: `list` would call the instance running
        yield
    finally:
        if sign is not None:
            os.close(sign)
        os.close(whole)


# What in an instance's folder is its app's data, or a copy of it (app_data.py, android_emulator.py).
KEPT = ("avd", "avd.old", "avd.new", "backup", "backup.old", "backup.new", "restore.old", "restore.new", "restore.done")


def data_left(iid):
    """The data slot, what lies beside it and the browser's folder of this instance, in whichever package's folder they
    are, so without instance.json. Not one that a link leads to."""
    data, state = os.path.realpath(ctl.DATA), os.path.realpath(ctl.STATE)
    found = [p for where, name in ((data, iid), (data, f"{iid}.device"), (os.path.join(state, "browser"), iid))
             for p in Path(where).glob(f"*/{name}")]
    return [p for p in found if p.is_dir() and os.path.realpath(p) == str(p)]


def remove_what_it_can(path):
    """ctl.remove_tree, but what refuses does not keep the rest: (name, error) of each thing that could not be removed."""
    try:
        ctl.remove_tree(path)
        return []
    except OSError:
        pass
    stuck = []

    def note(_, name, error):
        error = error if isinstance(error, BaseException) else error[1]  # onexc passes it, onerror exc_info
        if not isinstance(error, FileNotFoundError) and error.errno != errno.ENOTEMPTY:  # not empty: what is in it says why
            stuck.append((name, error))

    shutil.rmtree(path, **{"onexc" if sys.version_info >= (3, 12) else "onerror": note})
    if not stuck and os.path.lexists(path):
        stuck.append((path, OSError(errno.ENOTEMPTY, os.strerror(errno.ENOTEMPTY), str(path))))
    return stuck


def left_behind(iid, stuck):
    """What a `delete` says of the things it could not remove, and how to go on. It takes off no flag and no list."""
    held = stat.UF_IMMUTABLE | stat.UF_APPEND | stat.SF_IMMUTABLE | stat.SF_APPEND
    said = []
    for name, error in stuck:
        line = f"{printable(name)}: {error.strerror}"
        for p in (name, os.path.dirname(name)):  # itself, or the folder it is in
            try:
                if getattr(os.lstat(p), "st_flags", 0) & held:
                    line = f"{printable(p)}: it is locked"
                    break
            except OSError:
                pass
        if line not in said:
            said.append(line)
    more = [f"and {len(said) - 8} more"] if len(said) > 8 else []
    return Refused("\n  ".join([f"{iid}: not all deleted. These could not be removed:", *said[:8], *more]) +
                   "\nUnlock them (Finder's Get Info > Locked, or `chflags nouchg PATH`; where an access control list forbids "
                   f"deleting, `chmod -N PATH`, also on the folder it is in), then run `apksim instance delete {iid} --yes` again.")


def unfinished(iid, e):
    """What a `delete` says for an OSError: of a file it may not touch, in words."""
    if isinstance(e, PermissionError) and e.filename:
        return left_behind(iid, [(os.fsdecode(e.filename), e)])
    return Refused(f"{iid}: not all deleted: {printable(e)}")


def remove_data(folders):
    """What could not be removed of these, as remove_what_it_can says it."""
    stuck = [s for p in folders if p.is_dir() for s in remove_what_it_can(p)]
    for p in folders:
        try:
            p.parent.rmdir()  # the package's folder, when this was its last slot
        except OSError:
            pass
    return stuck


def writable(iid, folder):
    """Refuses before anything is made or removed. `access` says no for a read-only folder and for a locked one."""
    if not os.access(folder, os.W_OK | os.X_OK):
        raise Refused(f"{iid}: {printable(folder)} cannot be written to (it is read-only or locked), so nothing is deleted")


def can_leave(iid, folders):
    """Before a delete removes anything: each of these has to be able to leave the folder it is in. Where that one cannot
    be written, the delete would empty what it could and then fail, with the instance half gone."""
    for p in folders:
        if os.path.lexists(p):
            writable(iid, p.parent)


def throw_away(d, data=()):
    """The end of a delete. The folder leaves the instances first: cut short before that, the instance is whole, and after
    it no command opens it and the next delete takes what is left."""
    gone = d.with_name(DELETED + d.name)
    if gone.is_dir() and not gone.is_symlink():
        ctl.remove_tree(gone)  # of an earlier delete of this id, which finish_delete left while the id had an instance
    os.rename(d, gone)
    remove_gone(d.name, gone, data)


def remove_gone(iid, gone, data):
    """The data, then the folder, which stays while any data does: the next delete finds what is left through it."""
    stuck = remove_data(data) or remove_what_it_can(gone)  # with its backup, where a folder can be read-only as the app made it
    if stuck:
        raise left_behind(iid, stuck)


def finish_delete(gone):
    """What a delete that was cut short left. False when another delete is at it. Where the id has an instance again, what
    is found by the id is that instance's, and all of it is left to the delete of that one."""
    if os.path.lexists(gone.with_name(gone.name.removeprefix(DELETED))):
        return True
    try:
        fd = folder_lock(gone, 0)
    except FileNotFoundError:
        return True
    if fd is None:
        return False
    held = [fd]
    try:
        iid = gone.name.removeprefix(DELETED)
        left = data_left(iid)
        can_leave(iid, (gone, *left))
        for p in left:
            if p.parent.parent.name == "browser":
                held += browser_locks(p)
        # By the slot's name, also where only the folder beside it is left: one of its locks is in there.
        for slot in {p.with_name(iid) for p in left if p.parent.parent.name != "browser"}:
            try:
                held += ctl.hold(str(slot))
            except OSError as e:
                if e.filename:  # its lock file cannot be opened: locked, not in use
                    raise
                raise Refused(f"{iid}: what is left of its data is in use, so nothing is deleted: try again later") from None
        remove_gone(iid, gone, left)
        remove_shells(iid)
        return True
    finally:
        for fd in held:
            os.close(fd)


def delete_emulator(d, m):
    """All of it is in the instance's own folder: the virtual device, the backup, the logs. Nothing of the SDK's."""
    lock = closed_lock(d, Refused(f"{m['id']} is open: stop it first"))
    try:
        unusable(m["id"], android_emulator.closed, d)
        can_leave(m["id"], (d,))
        with deleting(d):
            throw_away(d)
    except OSError as e:
        raise unfinished(m["id"], e) from None
    finally:
        os.close(lock)


def remove_shells(iid):
    """The Mac app shells (MacIdentity.java) this instance's runs left, but not one that a process still has."""
    shells = Path(os.path.abspath(ctl.STATE)) / "shells"
    for app in shells.glob("*/*.app"):
        try:
            fd = os.open(shells / (app.parent.name + ".lock"), os.O_RDWR | os.O_NOFOLLOW)
        except OSError:
            continue
        try:
            fcntl.lockf(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with open(app / "Contents" / "Info.plist", "rb") as f:
                if plistlib.load(f).get("ApksimInstance") == iid:
                    shutil.rmtree(app)
        except Exception:  # in use, or half written: a later launch names it again
            pass
        finally:
            os.close(fd)


def delete(iid):
    for gone in root().glob(DELETED + "*"):  # others' leftovers, which no list shows: none of them fails this delete
        if gone.name != DELETED + iid and ID.fullmatch(gone.name.removeprefix(DELETED)):
            with contextlib.suppress(OSError, Refused):
                finish_delete(gone)
    gone = root() / (DELETED + iid)
    if ID.fullmatch(iid) and not os.path.lexists(root() / iid) and gone.is_dir() and not gone.is_symlink():
        try:
            if not finish_delete(gone):
                raise Refused(f"no instance {iid}: it is being deleted")
        except OSError as e:
            raise unfinished(iid, e) from None
        return
    d = folder(iid)
    writable(iid, d)  # its lock files are made in it
    if not os.path.lexists(d / "instance.json"):
        # A delete of an earlier version took the data and the backups first: cut short there, it left none.
        data = [p for p in (*(d / name for name in KEPT), *data_left(iid)) if os.path.lexists(p)]
        if data:
            raise Refused(f"{iid}: instance.json is missing and data is left, so nothing is deleted: decide about "
                          f"{printable(', '.join(map(str, (d, *data))))}")
        delete_emulator(d, {"id": iid})
        return remove_shells(iid)
    m = load(iid)
    if "kind" in m:
        return delete_emulator(d, m)
    slot, kept = slot_folder(m), browser_folder(m)
    lock, pushed = closed_without_pushes(d, Refused(f"{iid} is open: stop it first"))
    data, browser = [], []
    try:
        try:
            data = ctl.hold(str(slot))
        except (BlockingIOError, PermissionError) as e:
            if e.filename:  # its lock file cannot be opened: locked, not in use
                raise
            raise Refused(f"{iid}: its data is in use: stop it first") from None
        browser = browser_locks(kept)
        parts = (slot, slot.with_name(slot.name + ".device"), kept)
        can_leave(iid, (d, *parts))
        with deleting(d):
            throw_away(d, parts)
        remove_shells(iid)
    except OSError as e:
        raise unfinished(iid, e) from None
    finally:
        for fd in (*data, *browser, pushed, lock):
            os.close(fd)


def events(every):
    """The whole list, then what changes. A line at least every 10 s, so a reader that went away is noticed."""
    def say(event, **more):
        sys.stdout.write(json.dumps({"event": event, "at": int(time.time() * 1000), **more}, ensure_ascii=False) + "\n")
        sys.stdout.flush()

    last, said, measured, parent = None, 0.0, 0.0, os.getppid()
    measuring = None
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        while os.getppid() == parent:
            rows = {}
            for iid in ids():
                try:
                    rows[iid] = view(iid)
                except Refused:
                    pass  # deleted between the two
            now = time.monotonic()
            if last is None:
                say("snapshot", instances=list(rows.values()))
                said = now
            else:
                for iid in last.keys() - rows.keys():
                    say("deleted", id=iid)
                    said = now
                for iid, row in rows.items():
                    if last.get(iid) != row:
                        say("changed", instance=row)
                        said = now
            last = rows
            if measuring and all(f.done() for f in measuring.values()):
                got = {i: f.result() for i, f in measuring.items()}
                say("stats", instances={i: {"memoryMB": s.get("footprintMb"), "cpuMs": s.get("cpuMs")}
                                        for i, s in got.items() if s})
                said, measuring = now, None
            if every and measuring is None and now - measured >= every:
                measured = now
                measuring = {i: pool.submit(android_emulator.stats, root() / i) if "kind" in r
                             else pool.submit(stats, r["pid"], r["port"], Path(r["data"]))
                             for i, r in rows.items() if r["state"] == "running" and r["pid"] and (r["port"] or "kind" in r)} or None
            if now - said > 10:
                say("tick")
                said = now
            # Wakes early when the reader closes the pipe.
            p = select.poll()
            p.register(sys.stdout.fileno(), 0)
            if any(e & (select.POLLHUP | select.POLLERR) for _, e in p.poll(500)):
                return
            time.sleep(max(0.0, now + 0.5 - time.monotonic()))


def phone_spec(a):
    """`--phone KEY=VALUE` and `--no-sim` from the command line into a spec, or None when neither was given."""
    if not a.phone and not a.no_sim:
        return None
    out = {"sim": False} if a.no_sim else {}
    for item in a.phone or []:
        if "=" not in item or item.startswith("="):
            raise Refused("--phone takes FIELD=VALUE")
        key, value = item.split("=", 1)
        out[key] = value
    return out


def native_spec(a):
    """`create`'s --translate-library and --proc-maps as a description has them, or None."""
    return changed_native({}, a.translate_library, a.proc_maps) or None


def changed_phone(iid, m, spec):
    """The profile `set --phone`/`--no-sim` gives an instance from its loaded metadata, keeping what it did not name.
    Called with the instance folder lock held so concurrent edits merge against the latest saved profile."""
    if "kind" in m:
        raise Refused(f"{iid}: an Android emulator instance has no simulated phone profile")
    old = m.get("phone") or phone_profile.generate(iid)
    opts = phone_profile.normalize_options(spec or {})
    target_sim = opts.get("sim", old["sim"])
    merged = {k: old[k] for k in phone_profile.KEYS if k != "sim"}
    merged["sim"] = target_sim
    # A home network has one operator, name and country: setting one side of a pair sets the other too.
    for a, b in (("simOperator", "networkOperator"), ("simOperatorName", "networkOperatorName"),
                 ("simCountryIso", "networkCountryIso")):
        if a in opts and b not in opts:
            opts = {**opts, b: opts[a]}
        elif b in opts and a not in opts:
            opts = {**opts, a: opts[b]}
    old_op = old.get("simOperator") or ""
    if "imsi" in opts and "simOperator" not in opts and "networkOperator" not in opts:
        if old_op and not opts["imsi"].startswith(old_op):
            for k in ("simOperator", "networkOperator", "simOperatorName", "networkOperatorName",
                      "simCountryIso", "networkCountryIso", "phoneNumber"):
                merged.pop(k, None)
    new_op = opts.get("simOperator") or opts.get("networkOperator")
    if new_op is not None and new_op != old_op:
        for k in ("simOperatorName", "networkOperatorName", "simCountryIso", "networkCountryIso", "phoneNumber"):
            if k not in opts:
                merged.pop(k, None)
        if "imsi" not in opts:
            merged.pop("imsi", None)
    if not target_sim or not old["sim"]:
        for k in phone_profile.SIM_FIELDS:
            if k not in opts:
                merged.pop(k, None)
    merged.update(opts)
    try:
        return phone_profile.make(iid, merged)
    except phone_profile.Invalid as e:
        raise Refused(f"bad phone: {e}") from None


def main(argv):
    launcher = str(HERE.parent / "apksim")
    if argv[:1] == ["--apksim"]:
        launcher, argv = argv[1], argv[2:]
    p = argparse.ArgumentParser(prog="apksim instance", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True, metavar="COMMAND")

    def command(name, **kw):
        c = sub.add_parser(name, **kw)
        c.add_argument("--json", action="store_true", help="answer in JSON" if name != "create" else "read descriptions from stdin, answer in JSON")
        return c

    def about(c):
        c.add_argument("--name")
        c.add_argument("--category")
        c.add_argument("--tag", action="append")
        c.add_argument("--note")

    def natives(c, more):
        c.add_argument("--translate-library", action="append", metavar="NAME", help="run this library of the app, as libfoo.so, through the translator (macOS; repeatable" + (", or none, or default" if more else "") + ")")
        c.add_argument("--proc-maps", choices=("on", "off", *more.split()), help="whether /proc/self/maps is there (macOS)")

    c = command("create", help="save a new instance")
    c.add_argument("apk", nargs="?")
    c.add_argument("--device", help=", ".join(DEVICES) + ", a size, or a real device by its name in `apksim devices`")
    c.add_argument("--locale")
    c.add_argument("--timezone")
    about(c)
    c.add_argument("--no-adb", action="store_true", help="adb and the Android CLI do not see it")
    c.add_argument("--phone", action="append", metavar="KEY=VALUE", help="simulated phone identity (imei, imeiSv, meid, phoneType, iccid, imsi, simOperator, simOperatorName, simCountryIso, networkOperator, networkOperatorName, networkCountryIso, phoneNumber, networkType; repeatable)")
    c.add_argument("--no-sim", action="store_true", help="no SIM in the simulated phone")
    natives(c, "")
    c.add_argument("--emulator", action="store_true",
                   help="run the APK in the Android SDK's emulator, for an app that will not run in apksim (about 4.5 GB of memory each, two at a time)")
    c = command("import", help="make an instance of the data an app has in another state folder, by copying it")
    c.add_argument("folder", help="the state folder (APKSIM_HOME) it ran in; it is only read")
    c.add_argument("--apk", required=True)
    c.add_argument("--slot", default="default", help="its data slot there (default)")
    c.add_argument("--device", help="the device it ran as there, when that was not the default")
    c.add_argument("--locale")
    c.add_argument("--timezone")
    c.add_argument("--keep-damaged", action="store_true", help="also when a database of the app is damaged there")
    about(c)
    c = command("inspect", help="what an APK or a set of splits says of its app")
    c.add_argument("apk", nargs="+")
    c = command("set", help="change an instance's name, category, tags or note, its device, and whether adb sees it")
    c.add_argument("id")
    about(c)
    c.add_argument("--apk", help="another version of its app, or the same file chosen again; its data stays (while it is closed)")
    c.add_argument("--device", help="another device, as `create` takes it; its data and identity stay (while it is closed)")
    c.add_argument("--adb", choices=("on", "off"), help="whether adb and the Android CLI see it, from its next start")
    c.add_argument("--phone", action="append", metavar="KEY=VALUE", help="change the simulated phone identity (repeatable)")
    c.add_argument("--no-sim", action="store_true", help="take the SIM out of the simulated phone")
    c.add_argument("--no-tags", action="store_true")
    natives(c, "default")
    c = command("start", help="open instances")
    c.add_argument("id", nargs="+")
    how = c.add_mutually_exclusive_group()
    how.add_argument("--window", choices=WINDOWS, default="nofocus",
                     help="how its window opens (nofocus: shown, and the keyboard stays where it is; canvas: waits in the menu bar)")
    how.add_argument("--headless", action="store_true", help="no window")
    c = command("stop", help="close instances")
    c.add_argument("id", nargs="+")
    c.add_argument("--wait", type=float, metavar="SEC", help="how long the app has to end (15; an Android emulator 60)")
    c.add_argument("--force", action="store_true", help="after that, end its process")
    c = command("list", help="the instances and their state")
    c.add_argument("id", nargs="*")
    c = command("push", help="copy pictures and videos into an instance's storage (Movies, Pictures)")
    c.add_argument("id")
    c.add_argument("file", nargs="+")
    c = command("delete", help="delete instances and their apps' data")
    c.add_argument("id", nargs="+")
    c.add_argument("--yes", action="store_true", help="needed: the data cannot be brought back")
    c = command("backup", help="save an instance's data (an Android emulator's whole device), in place of its last backup")
    c.add_argument("id", nargs="+")
    c = command("restore", help="put an instance's backup back")
    c.add_argument("id", nargs="+")
    c.add_argument("--yes", action="store_true", help="needed: what the instance holds now is lost")
    command("apks", help="the library: the APKs apksim keeps, and which instances use them")
    c = command("add-apk", help="put APKs into the library without making an instance")
    c.add_argument("apk", nargs="+")
    c = command("delete-apk", help="delete APKs no instance uses from the library")
    c.add_argument("id", nargs="+", metavar="APK", help="its id, as `apks` says it, or the first characters of it (6 or more)")
    c.add_argument("--yes", action="store_true", help="needed: when the file it was made from is gone, there is no other")
    c = command("events", help="a JSON line for every change")
    c.add_argument("--stats", type=float, metavar="SEC", help="also the running instances' memory and CPU time, this often")
    a = p.parse_args(argv)

    if a.cmd == "events":
        try:
            events(a.stats)
        except (BrokenPipeError, KeyboardInterrupt):
            os.dup2(os.open(os.devnull, os.O_WRONLY), 1)  # nothing left to flush to
        return 0

    try:
        if a.cmd == "create":
            if a.json:
                try:
                    given = json.loads(sys.stdin.read(4 << 20))
                except (ValueError, RecursionError) as e:
                    raise Refused(f"stdin is not JSON: {printable(e)}") from None
                made = create(given if isinstance(given, list) else [given], launcher)
            else:
                made = create([{k: v for k, v in dict(apk=a.apk, name=a.name, device=a.device, locale=a.locale,
                                timezone=a.timezone, category=a.category, tags=a.tag, note=a.note,
                                adb=False if a.no_adb else None, phone=phone_spec(a),
                                native=native_spec(a),
                                kind=EMULATOR if a.emulator else None).items() if v is not None}], launcher)
            print(json.dumps([view(i) for i in made], ensure_ascii=False) if a.json else "\n".join(made))
            return 0
        if a.cmd == "import":
            stoppable()
            iid, copied = bring_in(a.folder, a.slot, {k: v for k, v in dict(apk=a.apk, name=a.name, device=a.device, locale=a.locale,
                                   timezone=a.timezone, category=a.category, tags=a.tag, note=a.note).items() if v is not None},
                                   launcher, a.keep_damaged)
            print(json.dumps({**view(iid), "import": copied}, ensure_ascii=False) if a.json else iid)
            print(f"apksim instance import: {copied['files']} files, {megabytes(copied['bytes'])}, compared with the source; "
                  f"{copied['databases']} databases open"
                  + (f", {copied['damagedDatabases']} damaged there too" if copied["damagedDatabases"] else "")
                  + (f", {copied['uncheckedDatabases']} not checked, as they need the app's own code" if copied["uncheckedDatabases"] else "")
                  + (f". Files that name the source folder: {copied['sourcePaths']}, listed in the instance's imported.json" if copied["sourcePaths"] else ""),
                  file=sys.stderr)
            if "sameDataAs" in copied:
                print(f"apksim instance import: warning: {', '.join(copied['sameDataAs'])} already has this slot's data: they are the "
                      "same phone to the app (serial number, ANDROID_ID, sign-in), so do not use them side by side", file=sys.stderr)
            return 0
        if a.cmd == "inspect":
            return report(a.apk, a.json)
        if a.cmd == "apks":
            return apks(a.json)
        if a.cmd == "push":
            rows = push(a.id, a.file)
            if a.json:
                print(json.dumps(rows, ensure_ascii=False))
            for r in rows:
                if r["ok"] and not a.json:
                    print(f"{printable(r['to'])}")
                elif not r["ok"]:
                    print(f"apksim instance push: {printable(r['file'])}: {r['error']}", file=sys.stderr)
            return 0 if all(r["ok"] for r in rows) else 1
        if a.cmd == "set":
            changes = {k: v for k, v in dict(name=a.name, category=a.category, note=a.note, adb=a.adb and a.adb == "on",
                                             tags=[] if a.no_tags else a.tag).items() if v is not None}
            phone = phone_spec(a)
            own = None if a.translate_library is None and a.proc_maps is None else (a.translate_library, a.proc_maps)
            if a.device is not None:
                change_device(a.id, changes, a.device, launcher, a.apk, phone, own)
            elif a.apk is None:
                edit(a.id, changes, phone, own)
            else:
                replace_apk(a.id, a.apk, changes, phone, own)
            print(json.dumps(view(a.id), ensure_ascii=False) if a.json else a.id)
            return 0
        if a.cmd == "list":
            rows = []
            for i in a.id or ids():
                try:
                    rows.append(view(i))
                except Refused:
                    if a.id:
                        raise  # else deleted between the two
            if a.json:
                print(json.dumps(rows, ensure_ascii=False))
                return 0
            for r in rows:
                if r["state"] == "broken":
                    print(f"{r['id']}  broken    {r['error']}")
                    continue
                adb = f", {r['adbSerial']}" if r["adbSerial"] else ""
                more = f"pid {r['pid']}{adb}" if r["pid"] else f"exit {r['exit']['code']}: {r['exit']['reason'] or 'ended from outside'}" if r["state"] == "failed" else ""
                if r.get("refusal"):
                    more += f", {r['refusal']}"
                print(f"{r['id']}  {r['state']:<8}  {'Android emulator' if 'kind' in r else r['device']:<17}  {r['app']['package']}  {r['name']}"
                      + (f"  [{more}]" if more else "") + ("  [proxy: cannot be opened yet]" if r["blocked"] else ""))
            return 0
    except (Refused, OSError) as e:
        if a.json and getattr(e, "code", None):
            print(json.dumps({"error": str(e), "code": e.code}, ensure_ascii=False))
        print(f"apksim instance {a.cmd}: {e}", file=sys.stderr)
        return 1

    if a.cmd == "delete" and not a.yes:
        print("apksim instance delete: deletes the apps' data for good; add --yes", file=sys.stderr)
        return 2
    if a.cmd == "restore" and not a.yes:
        print("apksim instance restore: what the instances hold now is lost; add --yes", file=sys.stderr)
        return 2

    if a.cmd == "delete-apk" and not a.yes:
        print("apksim instance delete-apk: the library's copy may be the only one left; add --yes", file=sys.stderr)
        return 2

    codes, said, came = {}, {}, []  # came: the signals of a `backup` or `restore` that were too late (too_late)

    def one(iid):
        try:
            if a.cmd == "start":
                start(iid, launcher, None if a.headless else a.window)
            elif a.cmd == "delete":
                delete(iid)
            elif a.cmd == "add-apk":
                said[iid] = add_apk(os.path.abspath(iid))
            elif a.cmd == "delete-apk":
                said[iid] = {"id": delete_apk(iid)}
            elif a.cmd in ("backup", "restore"):
                keep(iid, a.cmd, lambda: too_late(came))
            elif not stop(iid, None if a.wait is None else max(0.0, a.wait), a.force):
                raise Refused(f"{iid} is still open: " + ("its process did not end" if a.force else "its app did not quit (--force ends its process)"))
            return None
        except Refused as e:
            if e.code:
                codes[iid] = e.code
            return str(e)
        except OSError as e:  # a full disk, or deleted meanwhile
            return str(unfinished(iid, e)) if a.cmd == "delete" else f"{printable(iid)}: {printable(e)}"

    of_apks = a.cmd in ("add-apk", "delete-apk")
    wanted = list(dict.fromkeys(a.apk if a.cmd == "add-apk" else a.id))
    if a.cmd in ("backup", "restore"):
        # In this thread, which is the one a signal interrupts: in a worker it would go on to wait for the pushes and then
        # write, while this one only waited for it to end. What was begun is taken back on the way out (app_data).
        errors = {}
        try:
            for i in wanted:
                stoppable()  # first, then the look: a signal between the two ends this as any other
                if came:
                    raise KeyboardInterrupt
                errors[i] = one(i)
            if came and not any(errors.values()):
                print(f"apksim instance {a.cmd}: the cancel came too late, all of it is done", file=sys.stderr)
        except KeyboardInterrupt:
            done = " ".join(printable(i) for i, error in errors.items() if not error)
            print(f"apksim instance {a.cmd}: cancelled" + (f"; already done: {done}" if done else ""), file=sys.stderr)
            return 130
    else:
        with concurrent.futures.ThreadPoolExecutor(16 if a.cmd == "stop" else 1) as pool:
            errors = dict(zip(wanted, pool.map(one, wanted)))
    proxied = {"browserProxy": True} if a.cmd == "start" and os.environ.get(BROWSER_PROXY) else {}
    if proxied and None in errors.values():
        print("apksim instance start: APKSIM_BROWSER_PROXY is for the browser window and WebView pages only: the app's own "
              "connections do not go through it", file=sys.stderr)
    if a.json:
        print(json.dumps([{"apk" if of_apks else "id": i, "ok": e is None, "error": e, **said.get(i, {}), **({"code": codes[i]} if i in codes else {}),
                           **({} if e else proxied)}
                          for i, e in errors.items()], ensure_ascii=False))
    elif a.cmd == "add-apk":
        for i, row in said.items():
            print(f"{row['id'][:12]}  {'added' if row['new'] else 'already there'}  {printable(os.path.basename(os.path.abspath(i)))}")
    for e in errors.values():
        if e:
            print(f"apksim instance {a.cmd}: {e}", file=sys.stderr)
    return 1 if any(errors.values()) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
