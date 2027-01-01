"""Copies of an app's data that are checked before anything uses them: `apksim instance backup`, `restore` and `import`
(scripts/instance.py, docs/instances.md "Backup", "Bringing in data").

What a data slot is made of are up to three folders, its parts: the app's data (`slot`), what the slot keeps of the
device (`slot.device`) and its browser's cookies (`browser`). A copy has their files with content, mode, time and extended
attributes, and is compared with the source by SHA-256. The source is only read: copy() looks at every file's time and
size again at the end, so a source that somebody wrote to meanwhile is an error.
"""
import contextlib
import ctypes
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import stat
import sys
import tempfile

PARTS = ("slot", "slot.device", "browser")
SQLITE = b"SQLite format 3\0"
# What apksim locks at the top of a part: SlotLock's in the slot and `.device`, the two browsers' in `browser`.
LOCKS = (".lock", ".lock-webview")


class Bad(Exception):
    """The data cannot be copied, or a copy is not what it was made of."""


def shown(name):
    """A file's name for a message: an app may put an account's number in one."""
    return re.sub(r"[0-9]{6,}", "#", "".join(c if c.isprintable() else "?" for c in name))


def is_lock(rel, st):
    """apksim's lock files at the top of a part. They are never opened here: closing a file lets go of the fcntl lock that
    this process has on it, which keeps the app from being opened meanwhile. A launch makes them again. A folder or a link
    of such a name is the app's (SlotLock), and so is any other name."""
    return rel in LOCKS and stat.S_ISREG(st.st_mode)


def is_half_written(top, rel, st):
    """What a killed write of AccountManager's accounts left in a `.device` (AccountStore): passwords, and nobody's data."""
    return (os.path.basename(top).endswith(".device") and rel.startswith("apksim-accounts.json.") and rel.endswith(".tmp")
            and os.sep not in rel and stat.S_ISREG(st.st_mode))


def walk(top):
    """(relative name, os.stat_result) of everything under a folder, folders before what is in them."""
    def failed(e):
        raise e

    yield ".", os.lstat(top)
    for at, dirs, names in os.walk(top, onerror=failed):
        dirs.sort()
        for name in sorted(dirs + names):
            path = os.path.join(at, name)
            rel = os.path.relpath(path, top)
            st = os.lstat(path)
            if not is_lock(rel, st) and not is_half_written(top, rel, st):
                yield rel, st


def attributes(path):
    """Extended attributes, without the ones macOS gives a file by itself."""
    if sys.platform == "linux":
        return {n: os.getxattr(path, n, follow_symlinks=False) for n in os.listxattr(path, follow_symlinks=False)}
    if sys.platform != "darwin":
        return {}
    libc = ctypes.CDLL(None, use_errno=True)
    libc.listxattr.restype = libc.getxattr.restype = ctypes.c_ssize_t
    file, nofollow = os.fsencode(path), 1

    def ask(call, *name):
        size = call(file, *name, None, ctypes.c_size_t(0), *((0,) if name else ()), nofollow)
        if size <= 0:
            if size:
                raise OSError(ctypes.get_errno(), os.strerror(ctypes.get_errno()), path)
            return b""
        buffer = ctypes.create_string_buffer(size)
        size = call(file, *name, buffer, ctypes.c_size_t(size), *((0,) if name else ()), nofollow)
        if size < 0:
            raise OSError(ctypes.get_errno(), os.strerror(ctypes.get_errno()), path)
        return buffer.raw[:size]

    names = [n for n in ask(libc.listxattr).split(b"\0") if n and not n.startswith(b"com.apple.")]
    return {os.fsdecode(n): ask(libc.getxattr, n) for n in names}


def copy_file(source, to):
    """One file with all that belongs to it; on APFS a clone, which takes no space until one of the two changes."""
    if sys.platform != "darwin":
        shutil.copy2(source, to, follow_symlinks=False)
        return
    libc = ctypes.CDLL(None, use_errno=True)
    everything, exclusive, nofollow, clone = 0xF, 1 << 17, 3 << 18, 1 << 24  # <copyfile.h>; clone: or an ordinary copy
    if libc.copyfile(os.fsencode(source), os.fsencode(to), None, ctypes.c_uint32(everything | exclusive | nofollow | clone)):
        raise OSError(ctypes.get_errno(), os.strerror(ctypes.get_errno()), str(source))


def manifest(top, find=()):
    """What is in a folder, by name: kind, mode, time, content. With `find`, also the names of the files that have one of
    those byte strings in them."""
    out, found, longest = {}, [], max(map(len, find), default=1)
    for rel, st in walk(top):
        path = os.path.join(top, rel)
        if stat.S_ISLNK(st.st_mode):
            out[rel] = ["link", os.readlink(path)]
            continue
        extra = hashlib.sha256(repr(sorted(attributes(path).items())).encode()).hexdigest()
        if stat.S_ISDIR(st.st_mode):
            out[rel] = ["folder", stat.S_IMODE(st.st_mode), st.st_mtime_ns, extra]
        elif stat.S_ISREG(st.st_mode):
            sha, before, has = hashlib.sha256(), b"", False
            with open(path, "rb") as f:
                for more in iter(lambda: f.read(1 << 20), b""):
                    sha.update(more)
                    if find and not has:
                        has = any(n in before + more for n in find)
                        before = more[-longest:]
            out[rel] = ["file", stat.S_IMODE(st.st_mode), st.st_mtime_ns, st.st_size, sha.hexdigest(), extra]
            if has:
                found.append(rel)
    return (out, found) if find else out


def looks(top):
    """What would differ after a write to a folder or to anything in it."""
    return {rel: (st.st_ino, st.st_mode, st.st_size, st.st_mtime_ns, st.st_ctime_ns) for rel, st in walk(top)}


def moved(target, places, link, top):
    """Where a link of the copy points: a whole path into one of the folders copied leads to the copy's own place. A
    relative one that leaves the folder it is copied with (`top`; `link` is where it was) would lead somewhere else from
    the copy, so it is made whole first."""
    if places and not os.path.isabs(target):
        within = os.path.normpath(os.path.join(os.path.relpath(os.path.dirname(link), top), target))
        if within != ".." and not within.startswith(".." + os.sep):
            return target
        target = os.path.normpath(os.path.join(os.path.dirname(link), target))
    for old, new in places:
        if target == old or target.startswith(old + "/"):
            return new + target[len(old):]
    return target


def dress(target, source, st):
    """A folder's extended attributes, times and mode, from `source` as `st` found it. It loses those `source` has not."""
    for name in attributes(target).keys() - attributes(source).keys():
        if sys.platform == "linux":
            os.removexattr(target, name)
        elif ctypes.CDLL(None, use_errno=True).removexattr(os.fsencode(target), os.fsencode(name), 1):  # no link followed
            raise OSError(ctypes.get_errno(), os.strerror(ctypes.get_errno()), str(target))
    if sys.platform == "darwin" and attributes(source):
        flags = 1 << 2 | 3 << 18  # COPYFILE_XATTR, and no link followed
        if ctypes.CDLL(None, use_errno=True).copyfile(os.fsencode(source), os.fsencode(target), None, ctypes.c_uint32(flags)):
            raise OSError(ctypes.get_errno(), os.strerror(ctypes.get_errno()), source)
    elif sys.platform == "linux":
        for n, v in attributes(source).items():
            os.setxattr(target, n, v)
    os.utime(target, ns=(st.st_atime_ns, st.st_mtime_ns))
    os.chmod(target, stat.S_IMODE(st.st_mode))


def copy(parts, to, places=(), find=()):
    """Copies `parts` (name in PARTS: folder) into the new folder `to` and compares. `places`: (old, new) paths for links.
    The answer: what was copied (manifests by part), and the names of the files that hold one of `find`."""
    before = {name: looks(top) for name, top in parts.items()}
    said, found = {}, []
    try:
        for name, top in parts.items():
            folders = []
            for rel, st in walk(top):
                source, target = os.path.join(top, rel), os.path.join(to, name) if rel == "." else os.path.join(to, name, rel)
                if stat.S_ISDIR(st.st_mode):
                    os.mkdir(target, 0o700)
                    folders.append((target, source, st))
                elif stat.S_ISLNK(st.st_mode):
                    os.symlink(moved(os.readlink(source), places, source, top), target)
                elif stat.S_ISREG(st.st_mode):
                    copy_file(source, target)
                # else a socket or a pipe, which nothing can be on the other end of
            for target, source, st in reversed(folders):  # last: making a file changes its folder's time
                dress(target, source, st)
            theirs, has = manifest(top, find) if find else (manifest(top), [])
            theirs = {rel: ["link", moved(v[1], places, os.path.join(top, rel), top)] if v[0] == "link" else v
                      for rel, v in theirs.items()}
            mine = manifest(os.path.join(to, name))
            if mine != theirs:
                differ = sorted(k for k in mine.keys() | theirs.keys() if mine.get(k) != theirs.get(k))
                raise Bad(f"the copy differs from its source: {name}/{shown(differ[0])}" + (f" and {len(differ) - 1} more" if differ[1:] else ""))
            said[name] = mine
            found += [f"{name}/{rel}" for rel in has]
    except PermissionError as e:
        raise Bad(f"cannot be read, so nothing was copied: {shown(str(e.filename))}") from None
    if {name: looks(top) for name, top in parts.items()} != before:
        raise Bad("something wrote to the data while it was copied")
    return said, found


def total(said):
    """One number for what a copy holds, to know it again."""
    return hashlib.sha256(json.dumps(said, sort_keys=True).encode("utf-8", "surrogateescape")).hexdigest()


def databases(top, scratch):
    """Opens a copy of every SQLite database under `top`, never the file itself, as opening one can write to it. The answer:
    (how many are whole, names of the damaged, names of those that need a module only the app has)."""
    whole, damaged, unknown = 0, [], []
    for rel, st in walk(top):
        path = os.path.join(top, rel)
        if not stat.S_ISREG(st.st_mode) or st.st_size < 100:
            continue
        with open(path, "rb") as f:
            if f.read(16) != SQLITE:
                continue
        with tempfile.TemporaryDirectory(dir=scratch, prefix=".new-db-") as d:
            for end in ("", "-wal", "-journal"):  # what was committed last can still be in one of these
                if os.path.isfile(path + end) and not os.path.islink(path + end):
                    copy_file(path + end, os.path.join(d, "db" + end))
                    os.chmod(os.path.join(d, "db" + end), 0o600)
            try:
                with contextlib.closing(sqlite3.connect(os.path.join(d, "db"))) as db:
                    good = db.execute("PRAGMA quick_check(1)").fetchone()[0] == "ok"
            except sqlite3.DatabaseError as e:
                # Its own collation, tokenizer or virtual table: an OperationalError that says nothing of the file.
                if re.search("no such|unknown|unsupported", str(e)):
                    unknown.append(rel)
                    continue
                good = False
        if good:
            whole += 1
        else:
            damaged.append(rel)
    return whole, damaged, unknown


# Backup and restore -----------------------------------------------------------------------------------------------------
# In the instance's folder: `backup` (about.json and the parts), and while one is made or put back `backup.new`,
# `backup.old`, `restore.new`, `restore.old`. All renames are on one volume.

def remove(path, remove_tree):
    if path.is_dir() and not path.is_symlink():
        remove_tree(path)


# A restore exchanges what is in a part's folder and leaves the folder and the lock files at its top where they are: moved
# away, or gone for a moment, they would let a launch of the same slot (`--data-slot`) in halfway. One lock file does go:
# where the data has a folder of its name (`shift`), and the lock of the folder beside it still holds that launch out.

def entries(top):
    return [n for n in os.listdir(top) if not is_lock(n, os.lstat(os.path.join(top, n)))]


def writable(folder):
    os.chmod(folder, stat.S_IMODE(os.lstat(folder).st_mode) | 0o700)


def shift(source, to):
    for name in entries(source):
        one, there = os.path.join(source, name), os.path.join(to, name)
        # The app's folder `.lock` where a lock file was made meanwhile: a folder cannot be renamed onto a file. The lock
        # beside the slot still keeps a launch out.
        if name in LOCKS and os.path.isdir(one) and not os.path.islink(one) and os.path.isfile(there) and not os.path.islink(there):
            os.unlink(there)
        move(one, there)


def empty(folder, remove_tree):
    writable(folder)
    for path in (folder / n for n in entries(folder)):
        if path.is_dir() and not path.is_symlink():
            remove_tree(path)
        else:
            path.unlink()


def folder_modes(place):
    found = {n: os.lstat(os.path.join(place, n)).st_mode for n in entries(place)}
    return {n: stat.S_IMODE(mode) for n, mode in found.items() if stat.S_ISDIR(mode)}


def recover(d, live, remove_tree):
    """Takes back an exchange that was cut short. `live`: the parts' own places. With the instance closed and its slot held."""
    now, old = d / "backup", d / "backup.old"
    if old.is_dir() and not now.exists():
        os.rename(old, now)
    went = d / "restore.old"
    if (went / "about.json").is_file():
        about = json.loads((went / "about.json").read_text())
        had = about["had"]
        for name, place in live.items():
            saved, whole = went / name, went / f"{name}.out"
            if saved.is_dir():
                place.mkdir(parents=True, exist_ok=True)
                writable(place)
                if whole.exists():  # all of the old had left the place: what is there now is the backup's
                    empty(place, remove_tree)
                    dress(place, saved, os.lstat(saved))
                    writable(place)
                    whole.unlink()  # before the old comes back: cut short again, none of it is taken for the backup's
                writable(saved)
                shift(saved, place)
                # A move that was cut short can have left a read-only folder writable (move).
                for folder, mode in about.get("modes", {}).get(name, {}).items():
                    path = place / folder
                    if path.is_dir() and not path.is_symlink():
                        os.chmod(path, mode)
            elif name not in had and place.is_dir():
                empty(place, remove_tree)
                if not os.listdir(place):
                    place.rmdir()
        for name, (mode, atime, mtime) in about["roots"].items():  # last: the moves above changed them
            if live[name].is_dir():
                os.utime(live[name], ns=(atime, mtime))
                os.chmod(live[name], mode)
    for left in ("backup.old", "backup.new", "restore.old", "restore.new", "restore.done"):
        remove(d / left, remove_tree)


def backup(d, live, now, remove_tree, committing):
    recover(d, live, remove_tree)
    parts = {n: p for n, p in live.items() if p.is_dir()}
    new = d / "backup.new"
    new.mkdir(mode=0o700)
    try:
        said, _ = copy(parts, new)
        (new / "about.json").write_text(json.dumps({"id": d.name, "created": now, "holds": total(said), "parts": sorted(parts)}))
        os.sync()
        if (d / "backup").exists():
            os.rename(d / "backup", d / "backup.old")
        committing()
        os.rename(new, d / "backup")
    finally:
        recover(d, live, remove_tree)


def restore(d, live, remove_tree, committing):
    recover(d, live, remove_tree)
    about = json.loads((d / "backup" / "about.json").read_text())
    new, old = d / "restore.new", d / "restore.old"
    try:
        new.mkdir(mode=0o700)
        parts = {n: d / "backup" / n for n in PARTS if (d / "backup" / n).is_dir()}
        said, _ = copy(parts, new)
        if total(said) != about.get("holds") or sorted(parts) != about.get("parts"):
            raise Bad("its backup is damaged: the instance's data stays as it is")
        os.sync()
        old.mkdir(mode=0o700)
        write = old / "about.new"
        roots = {n: os.lstat(p) for n, p in live.items() if p.is_dir()}  # as they were, before anything is touched
        roots = {n: [stat.S_IMODE(st.st_mode), st.st_atime_ns, st.st_mtime_ns] for n, st in roots.items()}
        about = {"had": list(roots), "roots": roots, "modes": {}}

        def note():
            write.write_text(json.dumps(about))
            os.rename(write, old / "about.json")

        note()
        for name, place in live.items():
            if place.is_dir():
                st = os.lstat(place)
                writable(place)
                about["modes"][name] = folder_modes(place)  # now that it can be listed; of what `move` moves
                note()
                (old / name).mkdir(mode=0o700)
                shift(place, old / name)
                dress(old / name, place, st)
                (old / f"{name}.out").touch()
            if name in parts:
                place.mkdir(parents=True, exist_ok=True)
                writable(place)
                st = os.lstat(new / name)
                writable(new / name)
                shift(new / name, place)
                dress(place, new / name, st)
            elif place.is_dir() and not os.listdir(place):
                place.rmdir()
        committing()
        os.rename(old, d / "restore.done")  # from here on it is the restored one
    finally:
        recover(d, live, remove_tree)


def move(source, to):
    """rename(2) of a folder to another parent has to write its "..": one that the app made read-only is refused."""
    st = os.lstat(source)
    mode = stat.S_IMODE(st.st_mode)
    if mode & 0o200 or not stat.S_ISDIR(st.st_mode):
        os.rename(source, to)
        return
    os.chmod(source, mode | 0o200)
    os.rename(source, to)
    os.chmod(to, mode)
