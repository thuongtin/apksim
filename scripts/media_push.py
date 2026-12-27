"""Copies pictures and videos into an instance's storage (`apksim instance push`, docs/instances.md): Movies or Pictures,
never over a file that is there, and under a hidden name until whole, so no app lists half a video. The app may rename
what is in its storage or swap it for a link at any time, and this runs outside its sandbox: folders are held by
descriptor and every step goes through one (as `Dir` in mcp.py), never through a path that is resolved again."""
import contextlib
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


@contextlib.contextmanager
def folder_in(root, *below):
    """root/below..., held by descriptor: each part under root is made if it is not there, and none is reached through a
    link, which could lead anywhere on the Mac. `root` is a folder the app cannot replace."""
    flags = os.O_RDONLY | os.O_DIRECTORY
    fd = os.open(root, flags)
    try:
        for name in below:
            with contextlib.suppress(FileExistsError):
                os.mkdir(name, dir_fd=fd)
            try:
                inner = os.open(name, flags | os.O_NOFOLLOW, dir_fd=fd)
            except OSError as e:
                if e.errno not in (errno.ELOOP, errno.ENOTDIR):
                    raise
                raise Unfit(f"the instance's {name} folder cannot be used: it is a link or not a folder") from None
            os.close(fd)
            fd = inner
        yield fd
    finally:
        os.close(fd)


def mark_pushed(fd):
    """As `adb push` does (MediaStoreProvider.markPushed): MediaStore lists it only to an app allowed to read media."""
    try:
        if hasattr(os, "setxattr"):
            os.setxattr(fd, PUSHED, b"\x01")
            return
        libc = ctypes.CDLL(None, use_errno=True)
        if libc.fsetxattr(fd, PUSHED.encode(), b"\x01", ctypes.c_size_t(1), ctypes.c_uint32(0), 0):
            raise OSError(ctypes.get_errno(), os.strerror(ctypes.get_errno()))
    except OSError as e:
        if e.errno not in (errno.ENOTSUP, errno.EPERM):  # a file system without attributes keeps none, as for adb push
            raise


def publish(folder, part, candidate):
    """Gives the file at `part` the name `candidate`, both in `folder`. False when the name is taken."""
    try:
        # linkat without AT_SYMLINK_FOLLOW: a link swapped in at `part` is not followed. It fails on a taken name, and
        # Python 3.9, the oldest a Mac brings, has it, where RENAME_EXCL would need a call of our own.
        os.link(part, candidate, src_dir_fd=folder, dst_dir_fd=folder, follow_symlinks=False)
    except FileExistsError:
        return False
    except OSError as e:
        if e.errno not in (errno.ENOTSUP, errno.EPERM):
            raise
        # A file system without hard links: one copy at a time looks and renames, as a rename replaces what is there.
        # Nothing stands under the name before the file does: MediaStore would list it as the app's own.
        fcntl.flock(folder, fcntl.LOCK_EX)
        try:
            try:
                os.stat(candidate, dir_fd=folder, follow_symlinks=False)
                return False
            except FileNotFoundError:
                os.rename(part, candidate, src_dir_fd=folder, dst_dir_fd=folder)
        finally:
            fcntl.flock(folder, fcntl.LOCK_UN)
    return True


def to_storage(root, file, below=()):
    """Copies one file into the storage folder root/below of an instance that apksim runs. The path on the device."""
    where, name = kind(file)
    with folder_in(root, *below, where) as folder:
        part = f"{HIDDEN}{secrets.token_hex(6)}{ARRIVING}"
        with open(file, "rb") as source:
            fd = os.open(part, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=folder)
            try:
                with os.fdopen(fd, "wb", closefd=False) as out:
                    shutil.copyfileobj(source, out, 1 << 20)
                mark_pushed(fd)  # before it has its name, so that no scan sees it unmarked
                written = os.fstat(fd)
                for candidate in names(name, os.listdir(folder)):
                    if not publish(folder, part, candidate):
                        continue
                    named = os.stat(candidate, dir_fd=folder, follow_symlinks=False)
                    if (named.st_dev, named.st_ino) != (written.st_dev, written.st_ino):
                        with contextlib.suppress(OSError):
                            os.unlink(candidate, dir_fd=folder)
                        raise Unfit("the app changed its storage while the file was copied")
                    return f"/sdcard/{where}/{candidate}"
            finally:
                os.close(fd)
                with contextlib.suppress(OSError):
                    os.unlink(part, dir_fd=folder)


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
