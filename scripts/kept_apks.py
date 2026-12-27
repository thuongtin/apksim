"""The APKs saved instances run from, and those they can be made of: apksim's library. Each instance opens a copy of its
own, so the file it was made from can be moved or deleted. Instances with the same APK share one copy, and it stays after
the last of them, until `apksim instance delete-apk`. `apksim instance` uses this (docs/instances.md "The APK", "The library").

A copy is instances/.apks/CONTENT/NAME: CONTENT is the SHA-256 of what is in it, NAME what the first file (or folder of
splits) with that content was called. What each instance's own was called is in its instance.json. The copy is an APFS
clone, which takes no space, or a plain one from another disk. It is made under another name and moved into place whole, so
a copy that is there is complete.

What uses a copy is what the instance.json files say: there is no count that could go wrong. The lock is held from before
a copy is looked for until the instance.json that names it is saved, and while copies are deleted, so neither can fall
between the other's two steps. With an instance.json that cannot be read nothing is deleted, as it may name any of them.

What a copy says of its app is kept beside the copies, in .apks/.info/CONTENT.json and the icon's file, since reading it
takes a tenth of a second. It is only a cache: anybody may delete it. When a copy was last used is its folder's time. An
apksim from before the library reads all this as it is, but its create, `set --apk` and delete delete every copy that no
instance uses.
"""
import base64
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

import ctl

FOLDER = ".apks"
MOVES = "moves-"  # a record of will_move's
CONTENT = re.compile(r"[0-9a-f]{64}")
INFO = ".info"
READER = 1  # what info() keeps; a new number has everything read again
PICTURES = {"image/png": "png", "image/webp": "webp", "image/jpeg": "jpg", "image/svg+xml": "svg"}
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


def uses(top):
    """What instances name: {CONTENT: their ids}, and the ids of those whose instance.json does not tell."""
    out, unknown = {}, []
    for d in sorted(top.iterdir()):
        if not re.fullmatch(r"i[0-9a-f]{10}", d.name):
            continue
        try:
            if d.is_symlink():
                raise ValueError("a link")
            of = content(json.loads((d / "instance.json").read_text())["app"]["apk"])
            if of:
                out.setdefault(of, []).append(d.name)
        except FileNotFoundError:
            pass  # a `create` or a `delete` that was cut short: nothing says what it would use
        except (OSError, ValueError, KeyError, TypeError, RecursionError):
            unknown.append(d.name)
    return out, unknown


def will_move(staging, iid, places):
    """Writes down, in a folder of `staging` work, where an instance's data is about to be moved, before its instance is
    there: `sweep` deletes it from there when the command was cut off before it could. The paths are written from the
    state folder, which may be elsewhere by then, or a copy."""
    state = Path(staging).parents[2]  # <state>/instances/.apks/<staging>
    said = []
    for p in places:
        for kind in ("cache/data", "browser"):
            base = Path(os.path.realpath(state / kind))
            if Path(p).is_relative_to(base):
                said.append(str(kind / Path(p).relative_to(base)))
    file = Path(staging) / f"{MOVES}{iid}.json"
    with open(file.with_name(file.name + ".part"), "x") as f:
        json.dump(said, f)
        f.flush()
        os.fsync(f.fileno())
    os.rename(f.name, file)


def moved_for_nothing(top, staging):
    """The data in place for an instance that `staging` work never made: what `will_move` wrote down there."""
    out = []
    for file in staging.glob(f"{MOVES}*.json"):
        iid = file.name[len(MOVES):-len(".json")]
        if os.path.lexists(top / iid):
            continue  # it was made: the data is its own
        said = json.loads(file.read_text())
        if not isinstance(said, list) or not all(isinstance(s, str) for s in said):
            raise ValueError("not a list of paths")
        out += [written_place(top.parent, iid, s) for s in said]
    return out


def written_place(state, iid, said):
    """The folder a record names, which is deleted only if it is one that instance.places gives the instance in this
    state folder: cache/data/<package>/<iid> or <iid>.device, or browser/<package>/<iid>, with no link below the first
    part. ValueError for anything else."""
    p = Path(said)
    kind, names = (2, (iid, f"{iid}.device")) if p.parts[:2] == ("cache", "data") else (1, (iid,))
    if p.parts[:kind] not in (("cache", "data"), ("browser",)) or len(p.parts) != kind + 2 or ".." in p.parts or p.name not in names:
        raise ValueError("a path that is not the instance's")
    to = Path(os.path.realpath(state.joinpath(*p.parts[:kind]))).joinpath(*p.parts[kind:])
    if os.path.realpath(to) != str(to):
        raise ValueError("a link")
    return to


TOLD = set()  # the leftovers a warning was printed for: a command may sweep twice


def sweep(top):
    """Deletes what a copying that was cut short left. With the lock held, so none is going on. What cannot be deleted is
    said, and stays with what was written down about it, for the next sweep."""
    for entry in (top / FOLDER).iterdir():
        if not entry.name.startswith((".new-", ".old-")):
            continue
        try:
            left = [p for p in moved_for_nothing(top, entry) if os.path.lexists(p)]
            for p in left:
                ctl.remove_tree(p)
            ctl.remove_tree(entry)
            continue
        except OSError as e:
            said = f"could not delete what a copying left in {entry}: {e.strerror or type(e).__name__}"
        except (ValueError, TypeError, RecursionError):
            # Which data was moved is not known: only that it is of an instance that was never made.
            never = sorted(f.name[len(MOVES):-len(".json")] for f in entry.glob(f"{MOVES}*.json"))
            never = ", ".join(i for i in never if not os.path.lexists(top / i))
            said = (f"a record of what a copying moved cannot be used, so nothing was deleted. Delete by hand {entry}, and in "
                    f"{top.parent} whatever cache/data/*/ and browser/*/ have under the name of {never} (also with .device)")
        if entry not in TOLD:
            TOLD.add(entry)
            with contextlib.suppress(OSError):  # the terminal may have gone
                print(f"apksim instance: {said}", file=sys.stderr)


def entries(top):
    """CONTENT of every copy."""
    try:
        return {n for n in os.listdir(top / FOLDER) if CONTENT.fullmatch(n)}
    except FileNotFoundError:
        return set()


def undo(top, had):
    """Deletes the copies that were made since `had`, the entries then, and that no instance uses: those of a command that
    failed. With the lock held since then, so nobody else's are among them."""
    new = entries(top) - had
    if new:
        named, unknown = uses(top)
        for of in new - set(named):
            if not unknown:
                remove(top, of)


def remove(top, of):
    """Deletes a copy, at once for whoever looks. With the lock held."""
    old = top / FOLDER / f".old-{secrets.token_hex(8)}"
    os.rename(top / FOLDER / of, old)
    shutil.rmtree(old, ignore_errors=True)
    forget(top, of)


# The library ------------------------------------------------------------------------------------------------------------

def touch(top, path):
    """The copy at `path` is used now."""
    of = content(path)
    if of:
        with contextlib.suppress(OSError):
            os.utime(top / FOLDER / of)


def library(top, describe):
    """A row for every copy, the last used first, and the ids of the instances whose instance.json does not say which they
    use. `describe` is apk_info's. It takes no lock: a copy that is deleted meanwhile is left out."""
    there = entries(top)
    named, unknown = uses(top) if there else ({}, [])
    rows = []
    for of in there:
        entry = top / FOLDER / of
        try:
            used = entry.stat().st_mtime
        except FileNotFoundError:
            continue
        for iid in named.get(of, ()):  # an apksim from before the library leaves the folder's time as it is
            with contextlib.suppress(OSError):
                used = max(used, (top / iid / "opened").stat().st_mtime)
        apk = held(entry)
        row = {"id": of, "apk": str(apk) if apk else None, "file": apk.name if apk else None, "used": used,
               "instances": named.get(of, [])}
        try:
            if not apk:
                raise ValueError("files were taken out of it or put into it")
            row.update(info(top, of, apk, describe), error=None)
        except (OSError, ValueError) as e:  # ValueError: apk_info.Unreadable too
            row.update(bytes=room(entry), error=str(e))
            if not entry.exists():  # last, as it may be deleted at any moment before
                continue
        rows.append(row)
    with contextlib.suppress(OSError):
        for name in os.listdir(top / FOLDER / INFO):
            if CONTENT.fullmatch(name.split(".")[0]) and name.split(".")[0] not in there:
                (top / FOLDER / INFO / name).unlink()
    rows.sort(key=lambda r: (-r["used"], r["id"]))  # by the exact time: several are added within a second
    return [{**r, "used": int(r["used"])} for r in rows], unknown


def room(folder):
    """The bytes of the files that are in it. They may be going meanwhile."""
    total = 0
    for at, _, names in os.walk(folder):
        for name in names:
            with contextlib.suppress(OSError):
                total += os.lstat(os.path.join(at, name)).st_size
    return total


def info(top, of, apk, describe):
    """What the copy says of its app: from the last reading, unless what is there has another size now."""
    own, found = top / FOLDER / INFO, [f.stat().st_size for f in files(apk)]
    now = {"reader": READER, "bytes": sum(found), "files": len(found)}
    try:
        kept = json.loads((own / f"{of}.json").read_text())
        if {k: kept[k] for k in now} == now and (not kept["icon"] or os.path.isfile(own / kept["icon"])):
            return told(own, kept)
    except (OSError, ValueError, KeyError, TypeError, RecursionError):
        pass
    app = describe(str(apk))
    kept = {**now, **{k: app[k] for k in ("package", "label", "version", "versionCode")}, "icon": None}
    with contextlib.suppress(OSError):  # with no room for it, it is read again the next time
        own.mkdir(mode=0o700, exist_ok=True)
        if app["icon"] and app["icon"]["type"] in PICTURES:
            name = f"{of}.{PICTURES[app['icon']['type']]}"
            place(own / name, base64.b64decode(app["icon"]["data"]))
            kept["icon"] = name
        place(own / f"{of}.json", json.dumps(kept).encode())
    return told(own, kept)


def told(own, kept):
    return {**{k: kept[k] for k in ("package", "label", "version", "versionCode", "bytes", "files")},
            "icon": str(own / kept["icon"]) if kept["icon"] else None}


def place(path, data):
    """Whole or not at all: two that list at once may write the same one."""
    tmp = path.with_name(f".{path.name}.{secrets.token_hex(4)}")
    try:
        tmp.write_bytes(data)
        os.replace(tmp, path)
    finally:
        tmp.unlink(missing_ok=True)


def forget(top, of):
    for end in ("json", *PICTURES.values()):
        with contextlib.suppress(OSError):
            (top / FOLDER / INFO / f"{of}.{end}").unlink()
