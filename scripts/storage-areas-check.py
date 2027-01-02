#!/usr/bin/env python3
"""What an app keeps in its device protected storage is still there after the instance is quit or killed and launched
again, apart from the same names in credential protected storage, as on a phone.

Launches the test app headless with `--env STORAGE_AREAS=...` (ComposeApp sends StorageAreasReceiver the operations; it
logs what it finds, read with logcat over adb) in one data slot, APKSIM_STANDBY=0: files, cache, code_cache, noBackup,
getDir, SharedPreferences and SQLite in both areas, from a second process too, moveSharedPreferencesFrom and
moveDatabaseFrom, another slot, another --device and --fresh; on the default engine also kill -9, and a copy of the slot as a backup takes
it. It writes only in STATE_DIR.

Usage: storage-areas-check.py STATE_DIR APK [APKSIM] [--engine default|art]    (STATE_DIR: an APKSIM_HOME of its own)
"""
import os, pathlib, re, shutil, socket, struct, subprocess, sys, time

import app_data

args = sys.argv[1:]
engine = "default"
if "--engine" in args:
    at = args.index("--engine")
    engine = args[at + 1]
    del args[at:at + 2]
state, apk = pathlib.Path(args[0]).resolve(), args[1]
apksim = args[2] if len(args) > 2 else str(pathlib.Path(__file__).resolve().parent.parent / "apksim")
port = int(os.environ.get("STORAGECHECK_PORT", "7474"))
env = dict(os.environ, APKSIM_HOME=str(state), APKSIM_STANDBY="0")
pkg = "dev.apksim.composeapp"
log = state / "storage-areas-check.log"
art = engine == "art"
failed, proc, control = 0, None, None

# What `write` puts in each area, and the folders of shared storage, which belong to neither.
KEPT = ("files", "cache", "codeCache", "noBackup", "dir", "hidden")
SHARED = ("externalFiles", "externalCache", "media", "obb")


def adb_shell(command):
    """One shell command over the adb protocol straight to the instance, without the machine's adb server."""
    def packet(cmd, a0, a1, data=b""):
        word = struct.unpack("<I", cmd)[0]
        return struct.pack("<IIIIII", word, a0, a1, len(data), sum(data), word ^ 0xFFFFFFFF) + data

    with socket.create_connection(("127.0.0.1", port + 1), timeout=30) as s:
        stream = s.makefile("rb")

        def read():
            cmd, a0, _, size, _, _ = struct.unpack("<IIIIII", stream.read(24))
            return struct.pack("<I", cmd), a0, stream.read(size)

        s.sendall(packet(b"CNXN", 0x01000001, 256 * 1024, b"host::\0"))
        read()
        s.sendall(packet(b"OPEN", 1, 0, f"shell:{command}\0".encode()))
        out = b""
        while True:
            cmd, remote, data = read()
            if cmd == b"WRTE":
                out += data
                s.sendall(packet(b"OKAY", 1, remote))
            elif cmd == b"CLSE":
                return out.decode(errors="replace").strip()


def check(what, got, want):
    global failed
    ok = got == want
    failed += not ok
    print(("ok   " if ok else "FAIL ") + what + ("" if ok else f": got {got!r}, want {want!r}"))


def run(ops, *options, slot="storagecheck", kill=False):
    """One launch that does `ops` and ends, by quit or by kill -9. The answer: {(op, key): value}."""
    global proc, control
    slots = ["--engine", "art", "--data-slots", slot] if art else ["--data-slot", slot]
    out = open(log, "a")
    proc = subprocess.Popen([apksim, "--headless", "--audio", "mute", "--control", str(port), "--adb", str(port + 1),
                             "--env", f"STORAGE_AREAS={','.join(ops)}", *slots, *options, apk],
                            env=env, stdin=subprocess.DEVNULL, stdout=out, stderr=out)
    end = time.monotonic() + 180
    control = None
    while time.monotonic() < end and proc.poll() is None and not control:
        try:
            f = socket.create_connection(("127.0.0.1", port), timeout=60).makefile("rw")
            f.write("activity\n")
            f.flush()
            if "Activity" in f.readline():
                control = f
        except OSError:
            pass
        time.sleep(0.2)
    if not control:
        sys.exit(f"no instance on port {port}: see {log}")
    text = ""
    while time.monotonic() < end and f"{ops[-1]} done" not in text:
        time.sleep(0.25)
        try:
            text = adb_shell("logcat -d -s StorageAreas")
        except OSError:
            pass
    if f"{ops[-1]} done" not in text:
        sys.exit(f"the app did not answer: see {log}")
    if kill:
        proc.kill()  # the launcher execs the JVM, so this is the instance
    else:
        control.write("quit\n")
        control.flush()
        control.readline()
    proc.wait(timeout=60)
    proc = None
    return {(m[1], m[2]): m[3] for m in re.finditer(r"StorageAreas\S*:? +(\S+) ([\w.]+)=(.*?)\s*$", text, re.M)}


def holds(what, said, op, ce, de, shared=None):
    """Every kind of storage has `ce` in one area and `de` in the other, each as "VALUE" or "none"."""
    for area, value in (("ce", ce), ("de", de)):
        tag = value.split("-", 1)[-1]
        want = {f"{area}.{k}": "none" if value == "none" else f"{k}-{area}-{tag}" for k in KEPT}
        want.update({f"{area}.prefs": value, f"{area}.database": value})
        check(f"{what}: {area}", {k: said.get((op, k)) for k in want}, want)
    if shared:
        check(f"{what}: shared storage", {k: said.get((op, k)) for k in SHARED}, {k: f"{k}-{shared}" for k in SHARED})


def crc32c(data):
    """The checksum an ART slot image ends with (java.util.zip.CRC32C)."""
    table = []
    for n in range(256):
        for _ in range(8):
            n = n >> 1 ^ 0x82F63B78 * (n & 1)
        table.append(n)
    crc = 0xFFFFFFFF
    for byte in data:
        crc = crc >> 8 ^ table[(crc ^ byte) & 0xFF]
    return crc ^ 0xFFFFFFFF


def as_before_the_areas(image):
    """The image as a build with one folder for both areas would have left it: no device protected entries."""
    data = image.read_bytes()[:-8]  # the checksum
    magic, = struct.unpack_from(">I", data)
    out, at, dropped = bytearray(data[:4]), 4, 0

    def utf():
        nonlocal at
        size, = struct.unpack_from(">H", data, at)
        at += 2 + size
        return data[at - size:at]

    while True:
        start = at
        path = utf()
        if not path:
            break
        mode, _, _, size = struct.unpack_from(">IqqI", data, at)
        size -= (size >> 31) << 32
        at += 24
        if mode & 1 << 16:  # extended attributes
            count, = struct.unpack_from(">I", data, at)
            at += 4
            for _ in range(count):
                utf()
                length, = struct.unpack_from(">I", data, at)
                at += 4 + length
        if size == -2:  # a link's text
            utf()
        at += max(size, 0)
        if b"/.apksim_device_protected" in path:
            dropped += 1
        else:
            out += data[start:at]
    assert dropped and magic, f"no device protected entries in {image}"
    out += data[start:]  # the empty name and the settings
    image.write_bytes(bytes(out) + struct.pack(">q", crc32c(out)))


def upgrade_full_slots():
    """An image from before the two areas, with much in it: the first launch must not fill the slot with copies."""
    quota = 32  # MiB, in place of the gigabyte
    small = ["--jvm", f"-Dapksim.art.slotQuota={quota << 20}"]
    for slot, fill, what, copied in (("storagehalf", 15, "a slot half full", "ce-v1"), ("storagefull", 20, "a fuller slot", "none")):
        run(["write:v1", f"fill:{fill}", "read"], "--fresh", *small, slot=slot)
        images = list(state.rglob(f"{slot}-0.bin"))
        assert len(images) == 1, images
        as_before_the_areas(images[0])
        said = run(["read", "sizes", "grow:8"], *small, slot=slot)
        check(f"{what}, upgraded: its own data", (said.get(("read", "ce.files")), said.get(("sizes", "ce.bigFill"))),
              ("files-ce-v1", str(fill << 20)))
        check(f"{what}, upgraded: preferences and database copied", (said.get(("read", "de.prefs")), said.get(("read", "de.database"))),
              (copied, copied))
        check(f"{what}, upgraded: the large file not copied", said.get(("sizes", "de.bigFill")), "0")
        said = run(["sizes", "read"], *small, slot=slot)
        check(f"{what}: what the session added is saved", said.get(("sizes", "ce.bigGrown")), "8")
        check(f"{what}: and stays upgraded", (said.get(("read", "de.prefs")), said.get(("read", "ce.prefs"))), (copied, "ce-v1"))


try:
    try:
        socket.create_connection(("127.0.0.1", port), timeout=1).close()
        sys.exit(f"port {port} is taken: set STORAGECHECK_PORT")
    except OSError:
        pass
    state.mkdir(parents=True, exist_ok=True)

    said = run(["write:v1", "paths", "read"], "--fresh")
    holds("written", said, "read", "ce-v1", "de-v1", "v1")
    check("the areas are two folders", said.get(("paths", "ce.files")) != said.get(("paths", "de.files")), True)
    check("isDeviceProtectedStorage", (said.get(("paths", "ce.isDeviceProtected")), said.get(("paths", "de.isDeviceProtected"))),
          ("false", "true"))
    check("ApplicationInfo names the device protected one", said.get(("paths", "info")), said.get(("paths", "de")))

    check("an open file of each has its own name in /proc/self/fd",
          (said.get(("paths", "ce.descriptor")), said.get(("paths", "de.descriptor"))), ("own", "own"))

    said = run(["read", "other:read"])
    holds("after a relaunch", said, "read", "ce-v1", "de-v1", "v1")
    holds("in another process", said, "other:read", "ce-v1", "de-v1", "v1")

    said = run(["move:v2", "moved"])
    check("moved", (said.get(("move:v2", "prefs")), said.get(("move:v2", "database"))), ("true", "true"))
    moved = {"ce.prefs": "none", "ce.database": "none", "de.prefs": "moved-v2", "de.database": "moved-v2"}
    check("from one area to the other", {k: said.get(("moved", k)) for k in moved}, moved)
    said = run(["again", "moved"])
    check("moving again", (said.get(("again", "prefs")), said.get(("again", "database"))), ("true", "true"))
    check("leaves what is there", {k: said.get(("moved", k)) for k in moved}, moved)
    said = run(["moved"])
    check("and stays there", {k: said.get(("moved", k)) for k in moved}, moved)

    if not art:  # ART writes its slot when it ends (docs/art-engine.md)
        run(["write:v3"], kill=True)
        holds("after kill -9", run(["read"]), "read", "ce-v3", "de-v3", "v3")
        slot = state / "cache" / "data" / pkg / "storagecheck"
        work = state / "copies"
        shutil.rmtree(work, ignore_errors=True)
        (work / "copy").mkdir(parents=True)
        app_data.copy({"slot": str(slot), "slot.device": str(slot) + ".device"}, str(work / "copy"))
        shutil.rmtree(slot)
        shutil.rmtree(str(slot) + ".device")
        shutil.copytree(work / "copy" / "slot", slot, symlinks=True)
        shutil.copytree(work / "copy" / "slot.device", str(slot) + ".device", symlinks=True)
        shutil.rmtree(work)
        holds("restored from a copy", run(["read"]), "read", "ce-v3", "de-v3", "v3")

    last = "v1" if art else "v3"
    holds("another slot", run(["read"], slot="storageother"), "read", "none", "none")
    holds("the first again", run(["read"]), "read", f"ce-{last}", f"de-{last}")
    holds("as another device", run(["read"], "--device", "pixel-10-pro-fold"), "read", f"ce-{last}", f"de-{last}")
    holds("--fresh forgets", run(["read"], "--fresh"), "read", "none", "none")
    if art:
        upgrade_full_slots()
finally:
    if proc:
        proc.kill()

print(f"storage areas ({engine}): " + (f"{failed} failed" if failed else "both kept as on a device"))
sys.exit(1 if failed else 0)
