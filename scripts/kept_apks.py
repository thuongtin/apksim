"""The APKs saved instances run from: each instance opens a copy of its own, so the file it was made from can be moved or
deleted. Instances with the same APK share one copy. `apksim instance` uses this (docs/instances.md "The APK").

A copy is instances/.apks/CONTENT/NAME: CONTENT is the SHA-256 of what is in it, NAME what the first file (or folder of
splits) with that content was called. What each instance's own was called is in its instance.json. The copy is an APFS
clone, which takes no space, or a plain one from another disk. It is made under another name and moved into place whole, so
a copy that is there is complete.

What uses a copy is what the instance.json files say: there is no count that could go wrong. The lock is held from before
a copy is looked for until the instance.json that names it is saved, and while copies are deleted, so neither can fall
between the other's two steps. With an instance.json that cannot be read nothing is deleted, as it may name any of them.
"""
import contextlib
import ctypes
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import stat
import sys

FOLDER = ".apks"
CONTENT = re.compile(r"[0-9a-f]{64}")
DATALESS = 0x40000000  # SF_DATALESS: what is in the file is still in iCloud, and a clone of it would be as empty


def content(path):
    """CONTENT when the path is that of a copy, in this state folder or wherever it was before; else None."""
    parts = Path(path).parts
    return parts[-2] if len(parts) > 3 and parts[-3] == FOLDER and CONTENT.fullmatch(parts[-2]) else None


def held(entry):
    """What is in a copy's folder: the one file or folder of splits, or None."""
    try:
        names = [n for n in os.listdir(entry) if n != ".DS_Store"]
    except OSError:
        return None
    return entry / names[0] if len(names) == 1 else None


def here(top, path):
    """Where a copy is now: the state folder may have been moved since the path was saved. Another path is as it was."""
    of = content(path)
    found = of and held(top / FOLDER / of)
    return str(found) if found else path


def is_kept(top, path):
    of = content(path)
    return of is not None and held(top / FOLDER / of) == Path(path)


@contextlib.contextmanager
def lock(top):
    """The lock on every copy. `top` is the folder of all instances."""
    own = top / FOLDER
    own.mkdir(mode=0o700, exist_ok=True)
    if own.is_symlink():
        raise OSError(f"{own} is a link")
    fd = os.open(own / ".lock", os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        yield
    finally:
        os.close(fd)


def files(path):
    """The files that make up an APK: itself, or the APKs of a folder of splits, as Splits.java takes them. OSError when one
    is a link to something that is not there now, on a disk that is not mounted say: a copy without it would not be whole."""
    if not os.path.isdir(path):
        return [Path(path)]
    apks = [Path(path) / n for n in sorted(os.listdir(path)) if n.lower().endswith(".apk")]
    return [f for f in apks if stat.S_ISREG(f.stat().st_mode)]


def clone(source, to):
    """False when the file system cannot: another disk, or not APFS."""
    if sys.platform != "darwin" or os.stat(source).st_flags & DATALESS:
        return False
    libc = ctypes.CDLL(None, use_errno=True)
    return libc.clonefile(os.fsencode(source), os.fsencode(to), 0) == 0


def copy(source, to):
    """One file, with its time: android_emulator.fingerprint tells versions apart by it."""
    source = os.path.realpath(source)  # a set of the manager's is a folder of links
    if not clone(source, to):
        shutil.copyfile(source, to)
    if sys.platform == "darwin":  # a locked file's copy is not locked: it could not be deleted
        os.chflags(to, os.stat(to).st_flags & ~(stat.UF_IMMUTABLE | stat.UF_APPEND))
    said = os.stat(source)
    os.utime(to, ns=(said.st_atime_ns, said.st_mtime_ns))
    os.chmod(to, 0o400)
    fd = os.open(to, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def digest(path):
    """What is in it. An archive's kind is only in its name, so that counts too, and in a folder every name does."""
    whole = os.path.isdir(path)
    out = hashlib.sha256(b"folder\n" if whole else os.path.splitext(path)[1].lower().encode() + b"\n")
    for f in files(path):
        own = hashlib.sha256()
        with open(f, "rb") as src:
            for more in iter(lambda: src.read(1 << 20), b""):
                own.update(more)
        out.update(f"{f.name if whole else ''}\0{own.hexdigest()}\n".encode("utf-8", "surrogateescape"))
    return out.hexdigest()


def sizes(path):
    return [(f.name, f.stat().st_size) for f in files(path)] if os.path.isdir(path) else os.stat(path).st_size


def add(top, apk):
    """The path of the copy of this APK, made unless there is one with the same content. With the lock held. OSError: no
    room for it, say; nothing is left then."""
    if is_kept(top, apk):
        return apk
    sweep(top)  # the room that takes may be what this one needs
    staged = top / FOLDER / f".new-{secrets.token_hex(8)}"
    staged.mkdir(mode=0o700)
    try:
        new = staged / (os.path.basename(apk) or "app")
        if os.path.isdir(apk):
            new.mkdir(mode=0o700)
            for f in files(apk):
                copy(f, new / f.name)
        else:
            copy(apk, new)
        entry = top / FOLDER / digest(new)  # of the copy: the original may be written to meanwhile
        there = held(entry)
        if there is None or there.is_dir() != new.is_dir() or sizes(there) != sizes(new):
            if os.path.lexists(entry):  # somebody took files out of it
                os.rename(entry, top / FOLDER / f".old-{secrets.token_hex(8)}")
            os.rename(staged, entry)
            there = entry / new.name
        return str(there)
    finally:
        shutil.rmtree(staged, ignore_errors=True)


def used(top):
    """CONTENT of every copy an instance names, or None when that cannot be told."""
    out = set()
    for d in top.iterdir():
        if not re.fullmatch(r"i[0-9a-f]{10}", d.name):
            continue
        try:
            if d.is_symlink():
                return None
            out.add(content(json.loads((d / "instance.json").read_text())["app"]["apk"]))
        except FileNotFoundError:
            pass  # a `create` or a `delete` that was cut short: nothing says what it would use
        except (OSError, ValueError, KeyError, TypeError, RecursionError):
            return None
    return out


def sweep(top):
    """Deletes what a copying that was cut short left. With the lock held, so none is going on."""
    for entry in (top / FOLDER).iterdir():
        if entry.name.startswith((".new-", ".old-")):
            shutil.rmtree(entry, ignore_errors=True)


def collect(top):
    """Deletes the copies no instance uses, and what `sweep` does. With the lock held."""
    sweep(top)
    keep = used(top)
    for entry in (top / FOLDER).iterdir():
        if keep is not None and CONTENT.fullmatch(entry.name) and entry.name not in keep:
            shutil.rmtree(entry, ignore_errors=True)
