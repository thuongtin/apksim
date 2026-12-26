#!/usr/bin/env python3
"""A runtime permission is still as it was left after the instance is quit and launched again, as on a phone.

Launches the test app headless, quits it and launches it again in the same data slot, with APKSIM_STANDBY=0, and checks
what `permission` says and what PermissionsActivity (apksim://permissions) hears: a grant by command and by `pm grant`,
"Don't allow" once (asked again) and twice (not asked again), revoke, reset, a launch option's grant (not kept),
--permissions deny over a kept grant, a damaged file, a permission the manifest no
longer asks for and --fresh. It writes only in STATE_DIR.

Usage: permission-persist-check.py STATE_DIR APK [APKSIM]    (STATE_DIR: an APKSIM_HOME of its own)
"""
import os, pathlib, re, socket, struct, subprocess, sys, time

state, apk = pathlib.Path(sys.argv[1]).resolve(), sys.argv[2]
apksim = sys.argv[3] if len(sys.argv) > 3 else str(pathlib.Path(__file__).resolve().parent.parent / "apksim")
port = int(os.environ.get("PERMCHECK_PORT", "7468"))
env = dict(os.environ, APKSIM_HOME=str(state), APKSIM_STANDBY="0")
slot, pkg = "permcheck", "dev.apksim.composeapp"
log = state / "permission-persist-check.log"
failed, proc, f = 0, None, None


def say(cmd):
    f.write(cmd + "\n")
    f.flush()
    return f.readline().strip()


def adb_shell(command):
    """One shell command over the adb protocol straight to the instance, without the machine's adb server."""
    def packet(cmd, a0, a1, data=b""):
        word = struct.unpack("<I", cmd)[0]
        return struct.pack("<IIIIII", word, a0, a1, len(data), sum(data), word ^ 0xFFFFFFFF) + data

    with socket.create_connection(("127.0.0.1", port + 1), timeout=20) as s:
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


def check(what, read, want, seconds=10):
    global failed
    end = time.monotonic() + seconds
    while not want(got := read()) and time.monotonic() < end:
        time.sleep(0.1)
    ok = want(got)
    failed += not ok
    print(("ok   " if ok else "FAIL ") + what + ("" if ok else f": got {got!r}"))


def granted(answer=None):
    m = re.search(r"; granted: ([^;]*)", answer or say("permission"))
    return set() if not m or m[1] == "none" else set(m[1].split(", "))


def waiting():
    return re.sub(r"^waiting: (.*?); granted: .*", r"\1", say("permission"))


def heard():
    return next(iter(re.findall(r'text="fragment: ([^"]*)"', say("nodes"))), None)


def rationale(want, what):
    """What shouldShowRequestPermissionRationale answers the app about CAMERA."""
    say("open apksim://permissions")
    check("the screen that asks is up", heard, lambda h: h == "nothing yet")
    check("asked about the rationale", lambda: say("tap-text Show rationale"), lambda a: a.startswith("tapped"))
    check(what, lambda: next(iter(re.findall(r'text="rationale: CAMERA (\w+)', say("nodes"))), None),
          lambda r: r == want)


def up(*options):
    global proc, f
    out = open(log, "a")
    proc = subprocess.Popen([apksim, "--headless", "--audio", "mute", "--control", str(port), "--data-slot", slot, "--adb", str(port + 1),
                             *options, apk],
                            env=env, stdin=subprocess.DEVNULL, stdout=out, stderr=out)
    end = time.monotonic() + 180
    while time.monotonic() < end and proc.poll() is None:
        try:
            sock = socket.create_connection(("127.0.0.1", port), timeout=60)
            f = sock.makefile("rw")
            if "Activity" in say("activity"):
                return
        except OSError:
            pass
        time.sleep(0.2)
    sys.exit(f"no instance on port {port}: see {log}")


def down():
    global proc
    say("quit")
    proc.wait(timeout=60)
    proc = None


def ask():
    """Opens a new PermissionsActivity and has its fragment ask for CAMERA."""
    say("open apksim://permissions")
    check("the screen that asks is up", heard, lambda h: h == "nothing yet")
    check("asked", lambda: say("tap-text Ask from fragment"), lambda a: a.startswith("tapped"))


def answered(how):
    check("the dialog waits", waiting, lambda w: w == "CAMERA")
    say("permission " + how)
    check(f"and hears the {how}", heard,
          lambda h: h == f"CAMERA {'granted' if how == 'allow' else 'denied'} (request 7, instance 1)")


def silent(result, what):
    """Asked, and answered [result] with no dialog."""
    ask()
    check(what, heard, lambda h: h == f"CAMERA {result} (request 7, instance 1)")
    check("with nothing waiting", waiting, lambda w: w == "none")


try:
    try:
        socket.create_connection(("127.0.0.1", port), timeout=1).close()
        sys.exit(f"port {port} is taken: set PERMCHECK_PORT")
    except OSError:
        pass
    state.mkdir(parents=True, exist_ok=True)
    up("--fresh")
    check("a fresh slot has no permission", granted, lambda g: not g)
    adb_shell(f"pm grant {pkg} android.permission.CAMERA")
    check("granted by `pm grant`", granted, lambda g: g == {"CAMERA"})
    down()

    up()
    check("`pm grant` is kept", granted, lambda g: g == {"CAMERA"})
    silent("granted", "and the app has it")
    adb_shell(f"pm revoke {pkg} android.permission.CAMERA")
    check("revoked by `pm revoke`", granted, lambda g: not g)
    down()

    up()
    check("a revoke is kept", granted, lambda g: not g)
    ask()
    answered("allow")
    say("permission grant RECORD_AUDIO")
    down()

    up()
    check("Allow in the dialog and `permission grant` are kept", granted, lambda g: g == {"CAMERA", "RECORD_AUDIO"})
    say("permission reset")
    down()

    up()
    check("`permission reset` is kept", granted, lambda g: not g)
    ask()
    answered("deny")
    down()

    up()
    check("denied once", lambda: say("permission"), lambda s: s.endswith("; denied: CAMERA"))
    rationale("true", "denied once: a rationale is called for")
    say("permission grant --session CAMERA")
    rationale("false", "none while `grant --session` holds it")
    down()

    up("--permissions", "grant")
    rationale("false", "none while --permissions grant holds it")
    down()

    up()
    rationale("true", "without the option the denial and its rationale are back")
    ask()  # once denied, the dialog comes again
    answered("deny")
    check("the status tells a second denial apart", lambda: say("permission"),
          lambda s: s.endswith("; denied: CAMERA; not asked again: CAMERA"))
    down()

    up()
    silent("denied", "denied twice: not asked again")
    say("permission grant CAMERA")
    check("a grant by command lifts it", granted, lambda g: g == {"CAMERA"})
    say("permission reset")
    down()

    up("--permissions", "grant")
    silent("granted", "--permissions grant answers")
    down()

    up()
    check("and keeps nothing", granted, lambda g: not g)
    say("permission grant CAMERA")
    down()

    up("--permissions", "deny")
    check("--permissions deny wins over a kept grant", granted, lambda g: not g)
    down()

    up()
    check("which is kept for the next launch", granted, lambda g: g == {"CAMERA"})
    down()

    kept = state / "cache" / "data" / pkg / (slot + ".device") / "apksim-permissions.properties"
    check("the grant is in the slot's device folder", lambda: kept.is_file(), bool, 0)
    kept.write_bytes(b"\\uZZZZ not properties")
    up()
    check("a damaged file: the app starts, with nothing granted", granted, lambda g: not g)
    say("permission grant CAMERA")
    down()

    # As after an update that no longer asks for a permission: what was kept for it goes, the rest stays.
    kept.write_text("android.permission.CAMERA=granted\nandroid.permission.READ_SMS=granted\n")
    up()
    check("a permission the manifest does not ask for is not granted", granted, lambda g: g == {"CAMERA"})
    check("and is forgotten", kept.read_text, lambda t: "READ_SMS" not in t and "CAMERA=granted" in t, 0)
    down()

    up("--fresh")
    check("--fresh forgets", granted, lambda g: not g)
    # A directory at the target makes publication fail even for a privileged runner.
    kept.mkdir()
    try:
        for how in ("deny", "allow"):
            ask()
            check("the dialog waits", waiting, lambda w: w == "CAMERA")
            reply = say("checked permission " + how)
            check(f"{how} reports the unsaved decision", lambda: reply,
                  lambda r: r.startswith("failed error: permissions changed in memory but not saved:"), 0)
    finally:
        kept.rmdir()
    check("the last answer reaches disk on retry", lambda: kept.is_file() and "CAMERA=granted" in kept.read_text(), bool)
    down()
finally:
    if proc:
        proc.kill()

print("permissions across launches: " + (f"{failed} failed" if failed else "all kept as on a device"))
sys.exit(1 if failed else 0)
