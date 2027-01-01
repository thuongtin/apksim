#!/usr/bin/env python3
"""An account an app keeps in AccountManager is still there after the instance is quit and launched again, as on a phone.

Launches the test app headless, changes made-up accounts through AccountsReceiver, quits and launches again in the same
data slot (APKSIM_STANDBY=0): the account, its password, user data, auth token and visibility, through a removal, a
damaged file, another slot, two processes adding at once and --fresh. It writes only in STATE_DIR.

Usage: account-persist-check.py STATE_DIR APK [APKSIM]    (STATE_DIR: an APKSIM_HOME of its own)
"""
import os, pathlib, re, socket, stat, struct, subprocess, sys, time

state, apk = pathlib.Path(sys.argv[1]).resolve(), sys.argv[2]
apksim = sys.argv[3] if len(sys.argv) > 3 else str(pathlib.Path(__file__).resolve().parent.parent / "apksim")
port = int(os.environ.get("ACCOUNTCHECK_PORT", "7472"))
env = dict(os.environ, APKSIM_HOME=str(state), APKSIM_STANDBY="0")
pkg = "dev.apksim.composeapp"
log = state / "account-persist-check.log"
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


def accounts(op, value=None, name=None, receiver="AccountsReceiver", count=None):
    command = f"am broadcast -n {pkg}/.{receiver} --es op {op}"
    if value is not None:
        command += f" --es value {value}"
    if name is not None:
        command += f" --es name {name}"
    if count is not None:
        command += f" --ei count {count}"
    out = adb_shell(command)
    m = re.search(r'data="(.*)"', out)
    return m[1] if m else out


def check(what, got, want):
    global failed
    ok = got == want
    failed += not ok
    print(("ok   " if ok else "FAIL ") + what + ("" if ok else f": got {got!r}, want {want!r}"))


def up(slot="accountcheck", *options):
    global proc, f
    out = open(log, "a")
    proc = subprocess.Popen([apksim, "--headless", "--audio", "mute", "--control", str(port), "--data-slot", slot,
                             "--adb", str(port + 1), *options, apk],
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


def kept(name, password, color, token, visibility="{}"):
    return f"{name} password={password} color={color} number=null token={token} visibility={visibility} own=1"


hidden = "{com.example.other=3}"
try:
    try:
        socket.create_connection(("127.0.0.1", port), timeout=1).close()
        sys.exit(f"port {port} is taken: set ACCOUNTCHECK_PORT")
    except OSError:
        pass
    state.mkdir(parents=True, exist_ok=True)
    slots = state / "cache" / "data" / pkg
    file = slots / "accountcheck.device" / "apksim-accounts.json"

    up("accountcheck", "--fresh")
    check("a fresh slot has no account", accounts("list"), "none")
    check("added", accounts("add", "pw1"), "true")
    check("not added twice", accounts("add", "pw9"), "false")
    accounts("token", "tok1")
    check("hidden from another package", accounts("hide"), "true")
    check("authenticated", accounts("authenticated"), "true")
    check("seen through another Context", accounts("list"), kept("alice", "pw1", "blue", "tok1", hidden))
    down()
    check("the file is the owner's alone", stat.S_IMODE(file.stat().st_mode) if file.exists() else None, 0o600)
    check("and not in the app's data", list((slots / "accountcheck").rglob("apksim-accounts*")), [])

    up()
    check("the account is kept", accounts("list"), kept("alice", "pw1", "blue", "tok1", hidden))
    accounts("invalidate", "tok1")
    accounts("password", "pw2")
    accounts("data", "red")
    down()

    up()
    check("so are the changes", accounts("list"), kept("alice", "pw2", "red", "null", hidden))
    accounts("token", "tok2")
    accounts("add", "bobpw", "bob")
    check("removed", accounts("remove"), "true")
    down()
    check("nothing of the removed account stays", any(s in file.read_text() for s in ("alice", "tok2", "pw2")), False)

    up()
    check("a removal is kept", accounts("list"), kept("bob", "bobpw", "blue", "null"))
    accounts("add", "pw3")
    check("added again, without the old token", accounts("list"),
          kept("bob", "bobpw", "blue", "null") + " | " + kept("alice", "pw3", "blue", "null"))
    file.parent.chmod(0o500)  # the file cannot be replaced
    try:
        check("an add that cannot be saved still says it added", accounts("add", "carolpw", "carol"), "true")
        check("and a removal that it removed", accounts("remove", name="carol"), "true")
    finally:
        file.parent.chmod(0o700)
    down()

    up("other-slot")
    check("another slot has none of them", accounts("list"), "none")
    down()

    file.write_text("{not json")
    up()
    check("a damaged file: the app starts, with none", accounts("list"), "none")
    accounts("add", "pw4")
    down()

    up("accountcheck", "--processes", "declared")
    check("and is written anew", accounts("list"), kept("alice", "pw4", "blue", "null"))
    accounts("many", name="main", count=300)
    accounts("many", name="other", count=300, receiver="OtherAccountsReceiver")
    end = time.monotonic() + 120
    while time.monotonic() < end and (accounts("count", name="main"), accounts("count", name="other")) != ("300", "300"):
        time.sleep(0.5)
    check("two processes adding at once: none of the first's is lost", accounts("count", name="main"), "300")
    check("nor of the second's", accounts("count", name="other"), "300")
    down()

    up("accountcheck", "--fresh")
    check("--fresh forgets", accounts("list"), "none")
    down()
    check("and nothing is logged of them", any(s in log.read_text(errors="replace") for s in ("pw4", "bobpw", "tok2")), False)
finally:
    if proc:
        proc.kill()

print("accounts across launches: " + (f"{failed} failed" if failed else "all kept as on a device"))
sys.exit(1 if failed else 0)
