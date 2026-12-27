"""Copies pictures and videos into an instance's storage (`apksim instance push`, docs/instances.md): Movies or Pictures,
never over a file that is there, and under a hidden name until whole, so no app lists half a video."""
import ctypes
import errno
import fcntl
import os
from pathlib import Path
import secrets
import shlex
import shutil
import stat

MOVIES = ("mp4", "mov", "m4v", "webm", "mkv", "3gp")
PICTURES = ("jpg", "jpeg", "png", "webp", "heic", "heif", "gif")
HIDDEN = ".apksim-push-"
# A dot before and this after is a file on its way in, which MediaStoreProvider's scan leaves out.
ARRIVING = ".adbpush"
# MediaStoreProvider's attribute of a file that came from outside the app, which is not the app's own.
PUSHED = "user.apksim.pushed"


class Unfit(Exception):
    """This file cannot be copied; the message says why."""


def kind(file):
    """The folder of shared storage a file belongs in, and its name there."""
    name = os.path.basename(file).lstrip(".")  # a name behind a dot is no picture or video to MediaStore
    ext = os.path.splitext(name)[1][1:].lower()
    where = "Movies" if ext in MOVIES else "Pictures" if ext in PICTURES else None
    if where is None:
        raise Unfit("not a picture or a video")
    try:
        if not stat.S_ISREG(os.stat(file).st_mode):
            raise Unfit("not a file")
    except FileNotFoundError:
        raise Unfit("no such file") from None
    return where, name


def names(name, taken):
    """The name, then `name (1).ext` and so on, without those taken. Compared without case, as shared storage does."""
    stem, ext = os.path.splitext(name)
    taken, n = {t.casefold() for t in taken}, 0
    while True:
        candidate = f"{stem} ({n}){ext}" if n else name
        if candidate.casefold() not in taken:
            yield candidate
        n += 1


def folder_in(sdcard, where):
    """sdcard/WHERE, made if it is not there. A link in its place could lead anywhere on the Mac."""
    for p in (sdcard, sdcard / where):
        p.mkdir(exist_ok=True)
        if p.is_symlink():
            raise Unfit(f"{p.name} in the app's storage leads out of it")
    return sdcard / where


def mark_pushed(file):
    """As `adb push` does (MediaStoreProvider.markPushed): MediaStore lists it only to an app allowed to read media."""
    try:
        if hasattr(os, "setxattr"):
            os.setxattr(file, PUSHED, b"\x01")
            return
        libc = ctypes.CDLL(None, use_errno=True)
        if libc.setxattr(os.fsencode(file), PUSHED.encode(), b"\x01", ctypes.c_size_t(1), ctypes.c_uint32(0), 0):
            raise OSError(ctypes.get_errno(), os.strerror(ctypes.get_errno()))
    except OSError as e:
        if e.errno not in (errno.ENOTSUP, errno.EPERM):  # a file system without attributes keeps none, as for adb push
            raise


def to_storage(sdcard, file):
    """Copies one file into the storage folder of an instance that apksim runs. The path on the device."""
    where, name = kind(file)
    folder = folder_in(sdcard, where)
    part = folder / f"{HIDDEN}{secrets.token_hex(6)}{ARRIVING}"
    try:
        with open(file, "rb") as source, open(part, "xb", opener=lambda p, f: os.open(p, f, 0o600)) as out:
            shutil.copyfileobj(source, out, 1 << 20)
        mark_pushed(part)  # before it has its name, so that no scan sees it unmarked
        for candidate in names(name, os.listdir(folder)):
            try:
                os.link(part, folder / candidate)  # fails when another copy took the name meanwhile
            except FileExistsError:
                continue
            except OSError as e:
                if e.errno not in (errno.ENOTSUP, errno.EPERM):
                    raise
                # A file system without hard links: one copy at a time looks and renames, as a rename replaces what is
                # there. Nothing stands under the name before the file does: MediaStore would list it as the app's own.
                held = os.open(folder, os.O_RDONLY)
                try:
                    fcntl.flock(held, fcntl.LOCK_EX)
                    if os.path.lexists(folder / candidate):
                        continue
                    os.rename(part, folder / candidate)
                finally:
                    os.close(held)
            return f"/sdcard/{where}/{candidate}"
    finally:
        part.unlink(missing_ok=True)


def to_device(adb, file):
    """The same for an Android emulator that is on. `adb(*words, timeout=...)` answers None when it failed."""
    where, name = kind(file)
    folder = f"/sdcard/{where}"
    listed = adb("shell", f"mkdir -p {folder} && ls -1A {folder}")
    if listed is None:
        raise Unfit("the emulator did not answer")
    part = f"{folder}/{HIDDEN}{secrets.token_hex(6)}"
    try:
        if adb("push", os.path.abspath(file), part, timeout=1800) is None:
            raise Unfit("adb could not copy it")
        for candidate in names(name, listed.splitlines()):
            to = f"{folder}/{candidate}"
            # mv -n leaves both when the name is taken, and its status does not tell that from another failure
            p, t = shlex.quote(part), shlex.quote(to)
            left = adb("shell", f"mv -n {p} {t}; if [ -e {p} ]; then [ -e {t} ] && echo taken || echo stuck; fi")
            if left is None:
                raise Unfit("the emulator did not answer")
            if not left:
                return to
            if left != "taken":
                raise Unfit(f"the emulator could not name it in {where}")  # as with a number that makes it too long
            listed += "\n" + candidate
    finally:
        adb("shell", f"rm -f {shlex.quote(part)}")
