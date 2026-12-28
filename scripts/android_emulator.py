#!/usr/bin/env python3
"""The Android emulator behind an instance of kind "emulator" (docs/instances.md "Android emulator instances").

`apksim instance` calls the functions here with the instance's folder and its instance.json. For such an instance it is
Google's own emulator that runs the unmodified APK on a system image of the Android SDK this Mac has: nothing is
installed or upgraded in that SDK. The instance owns one virtual device (instances/ID/avd), one port and so one serial,
and nothing here acts on an emulator that is not the one this instance opened: before every signal and every command
that changes something, the process must be the one it started, with its AVD's name and its port, and what answers on the
port must give the same name.

  android_emulator.py run JSON     the supervisor `start` leaves behind: opens the emulator, then the app, waits for the end
"""
import ctypes
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time

import apk_info

DEVICE = "galaxy-a56"  # the size of its display only: the model stays the emulator's own
WIDTH, HEIGHT, DENSITY = 1080, 2340, 450
LIMIT = 2         # open at once
MEMORY_MB = 4500  # what the manager's queue counts for each (3.7-4.2 GB measured with a large app)
RAM_MB, DISK_GB = 4096, 12
PLATFORM, TAG = "android-36.1", "google_apis_playstore"
IMAGE = f"system-images/{PLATFORM}/{TAG}/arm64-v8a"
PACKAGE = IMAGE.replace("/", ";")  # as sdkmanager calls it
# Console ports; adb's is the next one. Above those of ordinary instances (5554-5584), and from the top, because other
# emulators take the lowest that is free.
PORTS = range(5680, 5584, -2)
BOOT_SECONDS = 600
CUT_SECONDS = 20  # what Android has to turn itself off, at least, before `stop` closes the emulator over it
# Without the shared netsimd: an emulator that loses its connection to it ends with SIGABRT, and any other emulator of
# the Mac can end it. What that costs is Bluetooth, UWB and Wi-Fi between emulators; the network itself is not affected.
OPTIONS = ("-no-snapshot", "-no-boot-anim", "-no-metrics",
           "-feature", "-WiFiPacketStream", "-feature", "-BluetoothEmulation", "-feature", "-Uwb")
RUNNING = re.compile(r"^(?:.*/)?(?:emulator|qemu-system-[a-z0-9_-]+) -avd (\S+) -port (\d+)(?= |$)")
OURS = re.compile(r"(?: -avd |@)(apksim_i[0-9a-f]{10})(?= |$)")
LAUNCH_FILES = ("exit", "stopping", "wrapper", "opened", "emulator.pid", "stage", "refusal")
# What Android calls the refusals of an APK that its person can do something about, and what that is.
REFUSALS = {
    "INSTALL_FAILED_UPDATE_INCOMPATIBLE": "the app in the emulator is signed with another key. Uninstall it there, which "
                                          "deletes its data, then stop and start the instance",
    "INSTALL_FAILED_VERSION_DOWNGRADE": "the app in the emulator is a newer version. Uninstall it there, which deletes its "
                                        "data, then stop and start the instance",
    "INSTALL_FAILED_TEST_ONLY": "the APK is marked testOnly, as Android Studio's Run makes it. Stop the "
                                "instance, give it one from Build APK or Gradle's assemble with `set --apk`, and start it",
}


class Unusable(Exception):
    """It cannot be done; the message says why. `code` names the reasons a program over this wants to tell apart."""

    def __init__(self, why, code=None):
        super().__init__(why)
        self.code = code


class NotInstalled(Unusable):
    """Android is up and did not take the APK."""


def avd_name(d):
    return f"apksim_{d.name}"


def serial(port):
    return f"emulator-{port}"


def number(path):
    try:
        return int(path.read_text())
    except (OSError, ValueError):
        return None


# The SDK --------------------------------------------------------------------------------------------------------------

def complete(image):
    """The folder can hold the image's description without the image: a download that was cut short, or removed."""
    return all((image / f).is_file() for f in ("system.img", "kernel-ranchu"))


def find_sdk():
    """The Android SDK to run with: the first that has the emulator, adb and the system image."""
    places = [os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
              os.path.join(os.path.expanduser("~"), "Library/Android/sdk" if sys.platform == "darwin" else "Android/Sdk")]
    places = [Path(os.path.abspath(p)) for p in dict.fromkeys(places) if p]
    usable = [p for p in places if os.access(p / "emulator/emulator", os.X_OK) and os.access(p / "platform-tools/adb", os.X_OK)]
    if not usable:
        raise Unusable("this Mac has no Android SDK with the emulator and platform-tools (looked in "
                       + ", ".join(map(str, places)) + "): install them with Android Studio", "no-sdk")
    for p in usable:
        if complete(p / IMAGE):
            return p
    raise Unusable(f"the Android SDK in {usable[0]} has no complete system image \"{PACKAGE}\": install it in Android "
                   f"Studio's SDK Manager, or with sdkmanager \"{PACKAGE}\"", "no-image")


# The virtual device ---------------------------------------------------------------------------------------------------

def make(d, name, destination=None):
    """The virtual device's description. Its disks are made by the emulator, at the first start."""
    avd = d / "avd" / f"{avd_name(d)}.avd"
    avd.mkdir(mode=0o700, parents=True)
    config = {
        "PlayStore.enabled": "true", "abi.type": "arm64-v8a", "hw.cpu.arch": "arm64", "hw.cpu.ncore": 4,
        "hw.ramSize": f"{RAM_MB}M", "vm.heapSize": "512M", "disk.dataPartition.size": f"{DISK_GB}G",
        "image.sysdir.1": IMAGE + "/", "tag.id": TAG, "tag.display": "Google Play", "target": PLATFORM,
        "hw.lcd.width": WIDTH, "hw.lcd.height": HEIGHT, "hw.lcd.density": DENSITY, "hw.initialOrientation": "portrait",
        "hw.gpu.enabled": "yes", "hw.gpu.mode": "host", "hw.keyboard": "yes", "hw.mainKeys": "no",
        "hw.camera.back": "none", "hw.camera.front": "none", "hw.audioInput": "no", "hw.battery": "yes",
        "hw.accelerometer": "yes", "hw.gyroscope": "yes", "hw.gps": "yes", "showDeviceFrame": "no",
        "fastboot.forceColdBoot": "yes", "runtime.network.latency": "none", "runtime.network.speed": "full"}
    (avd / "config.ini").write_text("".join(f"{k}={v}\n" for k, v in config.items()))
    describe(d, name, destination)


def is_device(d, top):
    """Whether `top`, the instance's `avd` or its backup's, has a virtual device in it: a description that names the system
    image, without which the emulator opens nothing."""
    avd = top / f"{avd_name(d)}.avd"
    if top.is_symlink() or avd.is_symlink():
        return False
    try:
        config = (avd / "config.ini").read_bytes()
    except OSError:
        return False
    return any(line.partition(b"=")[0].strip() == b"image.sysdir.1" for line in config.splitlines())


def need_device(d):
    """Refuses what the emulator cannot open, and a device without the data that its backup has: of a disk that is gone the
    emulator makes an empty one, and the next backup would be of that. A backup without data has none to lose."""
    now, kept = d / "avd", d / "backup" / "avd"
    saved = backed_up(d) is not None
    lost = saved and was_opened(d, kept) and (not is_whole(d, now) or lacks_data(d, now, kept))
    if is_device(d, now) and not lost:
        return
    if not saved:
        raise Unusable("its virtual device is missing or damaged")
    if can_go_back(d):
        raise Unusable("its virtual device is missing or damaged: restore its backup")
    raise Unusable("its virtual device is missing or damaged, and its backup cannot be put back: create a new instance")


def describe(d, name, destination=None):
    """What changes between starts: where the folder is now, and the window's title, which is the instance's name."""
    need_device(d)
    top, avd = d / "avd", d / "avd" / f"{avd_name(d)}.avd"
    published = (destination or d) / "avd" / avd.name
    (top / f"{avd_name(d)}.ini").write_text(f"avd.ini.encoding=UTF-8\npath={published}\npath.rel=avd/{avd.name}\ntarget={PLATFORM}\n")
    config = avd / "config.ini"
    lines = [l for l in config.read_text().splitlines() if not l.startswith("avd.ini.displayname=")]
    title = " ".join(name.split())
    new = avd / "config.ini.new"  # never half a description: without the backup it could not be made again
    new.write_text("\n".join(lines + [f"avd.ini.displayname={title}"]) + "\n")
    os.replace(new, config)


# Processes ------------------------------------------------------------------------------------------------------------

def processes():
    """Every process of the Mac and what it was started with."""
    if sys.platform != "darwin":  # the Linux image has no ps
        found = []
        for p in Path("/proc").glob("[0-9]*/cmdline"):
            try:
                found.append((int(p.parent.name), p.read_bytes().decode("utf-8", "replace").rstrip("\0").replace("\0", " ")))
            except OSError:
                pass  # it ended
        return found
    out = subprocess.run(["ps", "-axww", "-o", "pid=,command="], capture_output=True).stdout.decode("utf-8", "replace")
    return [(int(pid), said) for pid, _, said in (l.strip().partition(" ") for l in out.splitlines()) if pid.isdigit()]


def command_line(pid):
    if sys.platform != "darwin":
        return dict(processes()).get(pid, "")
    out = subprocess.run(["ps", "-ww", "-o", "command=", "-p", str(pid)], capture_output=True).stdout
    return out.decode("utf-8", "replace").strip()


def is_ours(d, said, port):
    """Whether a command line is that of this instance's emulator: the program, its AVD's name and its port."""
    m = RUNNING.match(said)
    return bool(m) and m[1] == avd_name(d) and int(m[2]) == port


def emulator(d):
    """The PID and port of the emulator this instance opened, or (None, None). The number in the file may be another
    process's by now, so it counts only while that process is an emulator with this AVD on this port."""
    pid, port = number(d / "emulator.pid"), number(d / "port")
    if pid and pid > 1 and port in PORTS and is_ours(d, command_line(pid), port):
        return pid, port
    return None, None


def others_on_avd(d, own):
    """Processes that run this instance's virtual device and are not the emulator it opened."""
    return [pid for pid, said in processes() if pid != own and (m := OURS.search(said)) and m[1] == avd_name(d)]


def adb(sdk, port, *words, timeout=20):
    """adb to this one serial. None when it failed or did not answer. The adb server is everybody's: never restarted here."""
    try:
        r = subprocess.run([str(sdk / "platform-tools/adb"), "-s", serial(port), *words], stdin=subprocess.DEVNULL,
                           capture_output=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired):
        return None
    return r.stdout.decode("utf-8", "replace").strip() if r.returncode == 0 else None


def tell_adb(port):
    """Has adb's server look at this port again if it does not know the emulator, as the emulator itself did when it
    opened: a server that was started since looks by itself only up to 5585. No server is started or restarted here."""
    def ask(words):
        with socket.create_connection(("127.0.0.1", int(os.environ.get("ANDROID_ADB_SERVER_PORT") or 5037)), timeout=5) as s:
            s.sendall(f"{len(words):04x}{words}".encode())
            return s.recv(4)

    try:
        if ask(f"host-serial:{serial(port)}:get-state") != b"OKAY":
            ask(f"host:emulator:{port + 1}")
    except (OSError, ValueError):
        pass


def answers(d, sdk, port):
    """The name of the AVD behind the port, asked now: True when it is this instance's, None when nothing answers."""
    said = adb(sdk, port, "emu", "avd", "name", timeout=5)
    return None if not said else said.splitlines()[0].strip() == avd_name(d)


def sdk_of(d):
    """The SDK it was opened with, for what is said to it afterwards."""
    try:
        return Path((d / "sdk").read_text())
    except OSError:
        return find_sdk()


def free(port):
    """Whether an emulator could have this console port: with it go adb's, the next one, and gRPC's, 3000 above."""
    for n in (port, port + 1, port + 3000):
        for family, host in ((socket.AF_INET, "127.0.0.1"), (socket.AF_INET6, "::1")):
            try:
                with socket.socket(family) as s:  # no SO_REUSEADDR: macOS would allow a port another process listens on
                    s.bind((host, n))
            except OSError as e:
                if family == socket.AF_INET or e.errno == 48 or e.errno == 98:  # EADDRINUSE; else a Mac without IPv6
                    return False
    return True


def silent(port):
    """Whether nothing listens there. Its own port of a moment ago is not free() yet, with old connections in TIME_WAIT,
    and the emulator can have it all the same."""
    for n in (port, port + 1, port + 3000):
        for host in ("127.0.0.1", "::1"):
            try:
                socket.create_connection((host, n), timeout=1).close()
                return False
            except TimeoutError:
                return False
            except OSError:
                pass
    return True


def choose_port(d, others, running):
    """Its port of last time, or one that no other instance has, no running emulator was given and nothing listens on."""
    given = {int(n) for _, said in running for n in re.findall(r" -ports? (\d+)", said)}
    usable = lambda n: n not in given and free(n)
    mine = number(d / "port")
    if mine in PORTS and mine not in given and silent(mine):
        return mine
    taken = {number(o / "port") for o in others}
    port = next((n for n in PORTS if n not in taken and usable(n)), None) or next((n for n in PORTS if usable(n)), None)
    if port is None:
        raise Unusable("no port is free for another Android emulator", "no-port")
    (d / "port").write_text(str(port))
    return port


# Start ----------------------------------------------------------------------------------------------------------------

def open_ones(others, locked):
    """The other instances of this state folder whose Android emulator is open."""
    return sorted(o.name for o in others if emulator(o)[0] or locked(o) and stage(o) not in ("backup", "restore", "copying"))


def start(d, m, lock, others, locked, window):
    """Opens the emulator and, once Android is up, the app. Called with the lock on the folder of all instances held, so
    that two `start` commands cannot choose one port or both be the second of two; `lock` is the instance's run.lock."""
    recover(d)
    sdk = find_sdk()
    running = processes()
    if others_on_avd(d, None):
        raise Unusable(f"its virtual device is in use by process {others_on_avd(d, None)[0]}")
    already = open_ones(others, locked)
    if len(already) >= LIMIT:
        raise Unusable(f"{LIMIT} Android emulators are open already ({', '.join(already)}), which is the most at a time: stop one first", "limit")
    describe(d, m["name"])
    port = choose_port(d, others, running)
    for old in LAUNCH_FILES:
        (d / old).unlink(missing_ok=True)
    if os.path.lexists(d / "log"):
        os.replace(d / "log", d / "log.1")
    (d / "sdk").write_text(str(sdk))
    (d / "stage").write_text("booting")
    (d / "opened").write_text("")
    told = json.dumps({"folder": str(d), "sdk": str(sdk), "port": port, "package": m["app"]["package"],
                       "apk": m["app"]["apk"], "window": window})
    with open(d / "log", "wb") as log:
        p = subprocess.Popen([sys.executable, "-B", os.path.abspath(__file__), "run", told], stdin=lock, stdout=log,
                             stderr=subprocess.STDOUT, cwd="/", start_new_session=True)
    (d / "wrapper").write_text(str(p.pid))


class Asked(Exception):
    """SIGTERM: `stop`, before Android was up."""


def supervise(told):
    """One launch from its start to its end. It holds run.lock as its stdin and the emulator is its own child, so the
    PID it ends in an error is the one it started, whatever else has happened."""
    d, sdk, port = Path(told["folder"]), Path(told["sdk"]), told["port"]
    began, child, code, why, early = time.monotonic(), None, 0, "", []

    def asked(*_):
        if child is None:  # it may be starting at this moment: only once it is known can it be ended
            early.append(True)
        else:
            raise Asked

    signal.signal(signal.SIGTERM, asked)
    env = {k: v for k, v in os.environ.items() if not k.startswith("ANDROID_") or k == "ANDROID_ADB_SERVER_PORT"}
    env.update(ANDROID_AVD_HOME=str(d / "avd"), ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk))
    cmd = [str(sdk / "emulator/emulator"), "-avd", avd_name(d), "-port", str(port), *OPTIONS]
    if not told["window"]:
        cmd += ["-no-window", "-no-audio"]
    try:
        child = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, env=env, cwd="/")
        (d / "emulator.pid").write_text(str(child.pid))
        if early:
            raise Asked
        boot(d, sdk, port, child)
        try:
            install(d, sdk, port, told["package"], told["apk"])
            (d / "stage").write_text("starting")
            if open_app(sdk, port, told["package"], child):
                print(f"[apksim] first-frame {int((time.monotonic() - began) * 1000)} ms", flush=True)
                (d / "stage").unlink(missing_ok=True)
            else:  # Android stays on, for its person to see why
                print("[apksim] the app does not stay open: `adb logcat -b crash` may say why", flush=True)
                (d / "stage").write_text("unopened")
        except NotInstalled as e:  # Android stays on, for its person to uninstall what is in the way: nothing here does
            try:
                child.wait(2)  # its window was closed meanwhile, and adb lost it: that is no refusal
            except subprocess.TimeoutExpired:
                print(f"[apksim] {e}", flush=True)
                (d / "refusal").write_text(str(e))
                (d / "stage").write_text("refused")
        except Unusable:
            if child.poll() is None:
                raise  # else its window was closed, or it ended by itself: its status says which
        while child.poll() is None:
            try:
                child.wait(20)
            except subprocess.TimeoutExpired:
                tell_adb(port)
        code = child.returncode
        if code:
            why = "the Android emulator ended by itself" + (f" with signal {-code}" if code < 0 else f" with status {code}")
            code = 128 - code if code < 0 else code
    except Asked:
        code, why = 143, "stopped before the app was open" if (d / "stage").exists() else "ended by a signal"
    except Unusable as e:
        code, why = 1, str(e)
    except OSError as e:
        code, why = 1, f"cannot open the Android emulator: {e}"
    except Exception as e:  # a damaged APK set has several of its own
        code, why = 1, f"{type(e).__name__}: {e}"
    finally:
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
        end(child)
        if why:
            print(f"[apksim] exit {code}: {' '.join(why.split())}", flush=True)
        for f in ("emulator.pid", "stage", "refusal"):
            (d / f).unlink(missing_ok=True)
        (d / "exit").write_text(str(code))
    return code


def end(child):
    """Ends the supervisor's own child: not reaped yet, so its number cannot have become another process's."""
    for ask in (lambda: child.terminate(), lambda: child.kill()):
        if child is None or child.poll() is not None:
            return
        ask()
        try:
            child.wait(20)
        except subprocess.TimeoutExpired:
            pass


def boot(d, sdk, port, child):
    until = time.monotonic() + BOOT_SECONDS
    while adb(sdk, port, "shell", "getprop", "sys.boot_completed", timeout=10) != "1":
        if child.poll() is not None:
            raise Unusable(said_last(d) or f"the Android emulator ended with status {child.returncode} before Android was up")
        if time.monotonic() > until:
            raise Unusable(f"Android was not up after {BOOT_SECONDS} s")
        time.sleep(1)
    if not answers(d, sdk, port):  # before anything is changed in it
        raise Unusable(f"what answers as {serial(port)} is another emulator")
    # Its Bluetooth service has nothing to talk to (OPTIONS), and would crash and start again for ever.
    adb(sdk, port, "shell", "cmd", "bluetooth_manager", "disable")


def said_last(d):
    """The emulator's own reason, in what it printed: no room on the disk, for example."""
    try:
        lines = (d / "log").read_bytes()[-65536:].decode("utf-8", "replace").splitlines()
    except OSError:
        return None
    errors = [l.split("|")[-1].strip() for l in lines if re.match(r"\s*(FATAL|ERROR)\b", l)]
    return f"the Android emulator says: {errors[-1]}" if errors else None


def fingerprint(apk):
    """Tells one version of the APK's files from another without reading them."""
    files = [os.path.join(apk, n) for n in sorted(os.listdir(apk)) if n.lower().endswith(".apk")] if os.path.isdir(apk) else [apk]
    said = [(os.path.basename(f), os.stat(f).st_size, os.stat(f).st_mtime_ns) for f in files]
    return hashlib.sha256(json.dumps(said).encode()).hexdigest()


def same_apk(d, old, new):
    """The APK is in another place, or under another name, and is the same: what was installed from `old`, here and in the
    backup, is not installed again for that."""
    for note in (d / "avd" / "installed", d / "backup" / "avd" / "installed"):
        if note.is_file() and not note.is_symlink() and note.read_text() == fingerprint(old):
            note.write_text(fingerprint(new))


def install(d, sdk, port, package, apk):
    """The APK as it is, when the app is not in there yet or the file changed since. What was installed is noted beside
    the disks, so a restored backup brings its own note back."""
    note, now = d / "avd" / "installed", fingerprint(apk)
    there = adb(sdk, port, "shell", "pm", "path", package)
    if there and note.is_file() and note.read_text() == now:
        return
    (d / "stage").write_text("installing")
    with tempfile.TemporaryDirectory(prefix="apksim-apks-") as tmp:
        files = []
        try:
            with apk_info.App(apk, int(re.search(r"\d+", PLATFORM)[0])) as app:  # not apksim's Android version
                for i, z in enumerate(app.apks):
                    if os.path.isdir(apk) or not apk_info.is_set(apk):
                        files.append(z.filename)
                        continue
                    files.append(os.path.join(tmp, f"{i}.apk"))
                    z.fp.seek(0)
                    with open(files[-1], "wb") as f:
                        shutil.copyfileobj(z.fp, f, 1 << 20)
        except apk_info.Unreadable as e:
            raise Unusable(f"cannot read the APK: {e}") from None
        try:
            r = subprocess.run([str(sdk / "platform-tools/adb"), "-s", serial(port),
                                *(["install", "-r"] if len(files) == 1 else ["install-multiple", "-r"]), *files],
                               stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=600)
        except subprocess.TimeoutExpired:
            raise NotInstalled("Android did not install the app: it took more than 10 minutes") from None
    said = r.stdout.decode("utf-8", "replace").strip()
    if r.returncode or "Failure" in said:
        # Android's own words, without the files' paths that adb puts before them.
        why = re.search(r"Failure \[(.+)\]", said)
        why = why[1] if why else (said.splitlines() or ["no answer"])[-1]
        do = REFUSALS.get(re.match(r"\w*", why)[0])
        raise NotInstalled(f"Android did not install the app: {f'{do} ({why[:300]})' if do else why[:300]}")
    note.write_text(now)


def launcher_activity(sdk, port, package, child):
    """What the app's icon opens. Just after the boot, on a busy Mac, there may be no answer yet."""
    until = time.monotonic() + 60
    while True:
        # Not resolve-activity: for an app with two icons it names Android's own "open with" screen.
        said = adb(sdk, port, "shell", "cmd", "package", "query-activities", "--brief", "-a",
                   "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", package) or ""
        for activity in said.split():
            if re.fullmatch(r"[\w.]+/[\w.$]+", activity) and activity.startswith(package + "/"):
                return activity
        still(child)
        if time.monotonic() > until:
            raise Unusable("the app has no screen to open")
        time.sleep(2)


def still(child):
    if child.poll() is not None:
        raise Unusable("the Android emulator was closed")


def open_app(sdk, port, package, child):
    """Opens the app as its icon does; True once something other than the home screen shows at two looks in a row, with
    the app in one process: one that stops at its start shows for a moment too, and then Android's box about it does. A
    first start's own set-up can bring the home screen up over the app, so it is then asked for again. Not `am start -W`,
    which waits for ever when that happens. Nothing in the app is answered for the person using it."""
    activity = launcher_activity(sdk, port, package, child)
    until, stayed, away, process = time.monotonic() + 90, 0, 0, None
    while time.monotonic() < until:
        still(child)
        if away % 3 == 0 and not stayed:
            said = adb(sdk, port, "shell", "am", "start", "-a", "android.intent.action.MAIN", "-c",
                       "android.intent.category.LAUNCHER", "-n", f"'{activity}'")
            if said and "Error" in said:
                raise Unusable(f"Android did not open the app: {said.splitlines()[-1][:300]}")
        time.sleep(1.5)
        home, was = at_home(sdk, port), process
        process = adb(sdk, port, "shell", "pidof", package)
        box = re.search(r"mCurrentFocus=.*? Application (Error|Not Responding): ([\w.]+)",
                        adb(sdk, port, "shell", "dumpsys", "window", "displays") or "")
        if box and box.groups() == ("Error", package):
            return False
        stayed = 0 if home is not False or box else stayed + 1 if process == was else 1
        away += home is True
        if stayed == 2:
            return True
    return False


def at_home(sdk, port):
    """Whether Android shows its home screen; None when it does not say."""
    top = re.search(r"topResumedActivity=.*? u\d+ ([\w.]+)/", adb(sdk, port, "shell", "dumpsys", "activity", "activities") or "")
    home = adb(sdk, port, "shell", "cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
               "-c", "android.intent.category.HOME")
    return home.splitlines()[-1].startswith(top[1] + "/") if top and home else None


# What is so now -------------------------------------------------------------------------------------------------------

def stage(d):
    try:
        return (d / "stage").read_text() or None
    except OSError:
        return None


def refusal(d):
    """Why Android did not take the APK, while its `stage` is `refused`."""
    try:
        return (d / "refusal").read_text() if stage(d) == "refused" else None
    except OSError:
        return None


def windowed(pid):
    return " -no-window" not in command_line(pid)


class Usage(ctypes.Structure):
    """<sys/resource.h>'s rusage_info_v0."""
    _fields_ = [("uuid", ctypes.c_uint8 * 16)] + [(n, ctypes.c_uint64) for n in (
        "user", "system", "idleWakeups", "interruptWakeups", "pageins", "wired", "resident", "footprint", "start", "exit")]


def stats(d):
    """Its memory and CPU time as `apksim instance events --stats` tells them, or None. macOS counts the guest's memory
    in full on top of the pages of it that are in use, so that is taken off: what is left is what `footprint` says
    (2.7, 3.0 and 3.7 GB where the plain number was 6.6, 6.9 and 7.6)."""
    pid, _ = emulator(d)
    if not pid:
        return None
    if sys.platform == "darwin":
        lib, use = ctypes.CDLL(None), Usage()
        if lib.proc_pid_rusage(pid, 0, ctypes.byref(use)):
            return None
        base = (ctypes.c_uint32 * 2)()
        lib.mach_timebase_info(base)
        return {"footprintMb": max(0, (use.footprint >> 20) - RAM_MB), "cpuMs": (use.user + use.system) * base[0] // base[1] // 1_000_000}
    try:
        fields = Path(f"/proc/{pid}/stat").read_text().rpartition(")")[2].split()
    except OSError:
        return None
    return {"footprintMb": int(fields[21]) * os.sysconf("SC_PAGE_SIZE") >> 20,
            "cpuMs": (int(fields[11]) + int(fields[12])) * 1000 // os.sysconf("SC_CLK_TCK")}


# Stop -----------------------------------------------------------------------------------------------------------------

def signal_emulator(d, sig):
    """Signals the emulator this instance opened, looked at once more just before."""
    pid, _ = emulator(d)
    if pid:
        try:
            os.kill(pid, sig)
        except ProcessLookupError:
            pass


def signal_supervisor(d, sig, locked):
    pid = number(d / "wrapper")
    said = command_line(pid) if pid and pid > 1 else ""
    if "android_emulator.py run " in said and json.dumps(str(d)) in said and locked(d):  # as start() wrote it
        try:
            os.kill(pid, sig)
            return True
        except ProcessLookupError:
            pass
    return False


def stop(d, locked, wait, force):
    """Turns Android off as its power button does, so the app's data is written out, and waits for the emulator to go.
    True when it ended (or was not open). An Android that does not turn off is cut after CUT_SECONDS at the earliest, so a
    `wait` shorter than that leaves it to `force`."""
    def ended():
        return not locked(d) and not emulator(d)[0]

    if ended():
        return True
    began, asked, killed, sdk = time.monotonic(), None, False, sdk_of(d)
    while time.monotonic() < began + wait:
        if ended():
            return True
        pid, port = emulator(d)
        late = time.monotonic() > max((asked or began) + CUT_SECONDS, began + wait * 0.6)
        up = stage(d) in (None, "unopened", "refused") or not locked(d)  # without its supervisor, only the emulator itself can be asked
        if pid and up and (not asked or late and not killed):
            here = answers(d, sdk, port)
            if here is False:
                raise Unusable(f"not stopped: what answers as {serial(port)} is another emulator")
            if here and late:
                killed = adb(sdk, port, "emu", "kill") is not None
            elif here:
                tell_adb(port)  # `emu` goes to the emulator itself and `shell` through the server
                asked = time.monotonic() if adb(sdk, port, "shell", "reboot", "-p") is not None else None
        elif not pid and up and (kept := number(d / "emulator.pid")) and (said := command_line(kept)):
            time.sleep(1)  # one that has just ended is still listed for a moment
            if command_line(kept) and not emulator(d)[0] and number(d / "emulator.pid") == kept:
                raise Unusable(f"not stopped: process {kept} is not the Android emulator it opened ({said[:80]})")
        elif not asked:
            asked = time.monotonic() if signal_supervisor(d, signal.SIGTERM, locked) else None  # Android is not up: it ends its own child
        time.sleep(0.2)
    for sig in (signal.SIGTERM, signal.SIGKILL) if force else ():
        signal_emulator(d, sig)
        until = time.monotonic() + 5
        while time.monotonic() < until:
            if ended():
                return True
            time.sleep(0.1)
    return ended()


# Backup ---------------------------------------------------------------------------------------------------------------

# What a device's data is in: Android's /data, and the key it is encrypted with (/metadata). Each is an image and the layer
# over it that takes the writes. The emulator makes them at the first start, so a device that was never opened has none,
# and one that is gone later it makes again, empty. Its other disks hold nothing that it cannot make again.
DATA = ("userdata-qemu.img", "userdata-qemu.img.qcow2", "encryptionkey.img", "encryptionkey.img.qcow2")
QCOW2 = b"QFI\xfb"  # what a layer begins with, in every version of the format (QEMU's docs/interop/qcow2.rst, "Header")


def size_of(disk):
    """0 also for a layer that is none: zeros, as a crash of the Mac can leave a file, or less than its first bytes."""
    if disk.suffix == ".qcow2":
        try:
            with open(disk, "rb") as f:
                if f.read(len(QCOW2)) != QCOW2:
                    return 0
        except OSError:
            pass  # it cannot be read, which says nothing about what is in it
    return disk.stat().st_size


def disks(d, top):
    """The size of each disk of the data that the device in `top` has."""
    avd = top / f"{avd_name(d)}.avd"
    return {name: size_of(avd / name) for name in DATA if (avd / name).is_file()}


def was_opened(d, top):
    """Whether the device in `top` can hold anything of its person's. The layers are the last that the first start makes,
    before Android runs, so a device whose first start was cut earlier has no more than one that was never opened."""
    return any(name.endswith(".qcow2") for name in disks(d, top))


def is_whole(d, top):
    """Whether the device in `top` can be one that works, by its files: what is wrong inside a disk is not seen."""
    has = disks(d, top)
    return is_device(d, top) and 0 not in has.values() and not (DATA[1] in has and DATA[0] not in has)


def lacks_data(d, top, other):
    """Whether a disk of the data that the device in `other` has is missing in `top`."""
    return any(size and name not in disks(d, top) for name, size in disks(d, other).items())


def can_go_back(d):
    """Whether `restore` would put the backup in the device's place."""
    kept = d / "backup" / "avd"
    return is_whole(d, kept) and not lacks_data(d, kept, d / "avd")


def backed_up(d):
    """When the backup was made, in seconds since 1970, or None."""
    try:
        said = json.loads((d / "backup" / "about.json").read_text())
        return said["created"] if said["id"] == d.name else None
    except (OSError, ValueError, KeyError, TypeError):
        return None


def recover(d):
    """Finishes or takes back an exchange of folders that was cut short: at every moment one of the two was whole."""
    for name in ("avd", "backup"):
        now, old, new = (d / f"{name}{end}" for end in ("", ".old", ".new"))
        if old.is_dir() and not now.exists():
            os.rename(old, now)
        for left in (old, new):
            if left.is_dir() and not left.is_symlink():
                shutil.rmtree(left)


def copy(source, target):
    """A copy that shares the disks' blocks until one of the two changes them, where the volume can (APFS, btrfs, XFS)."""
    how = ["/bin/cp", "-c", "-R", "-p"] if sys.platform == "darwin" else ["cp", "-a", "--reflink=auto"]
    r = subprocess.run([*how, str(source), str(target)], stdin=subprocess.DEVNULL, capture_output=True)
    if r.returncode:
        raise Unusable(f"not copied: {r.stderr.decode('utf-8', 'replace').strip()[:300]}")
    for lock in target.rglob("*.lock"):
        lock.unlink()


def exchange(d, name, committing):
    now, old, new = (d / f"{name}{end}" for end in ("", ".old", ".new"))
    if now.exists():
        os.rename(now, old)
    committing()
    os.rename(new, now)
    if old.exists():
        shutil.rmtree(old)


def closed(d):
    """With run.lock held: nothing may have the disks open."""
    if used := others_on_avd(d, None):
        raise Unusable(f"its virtual device is in use by process {used[0]}: stop it first")


def backup(d, committing):
    """The whole virtual device, app and data, as the one backup the instance has."""
    closed(d)
    recover(d)
    # The backup there may be the last whole one.
    if not is_whole(d, d / "avd"):
        raise Unusable("its virtual device is missing or damaged: its backup stays as it is, restore it" if backed_up(d)
                       else "its virtual device is missing or damaged")
    if lacks_data(d, d / "avd", d / "backup" / "avd"):
        raise Unusable("its virtual device lacks a data disk that its backup has: the backup stays as it is, restore it")
    try:
        (d / "stage").write_text("backup")
        new = d / "backup.new"
        new.mkdir(mode=0o700)
        copy(d / "avd", new / "avd")
        (new / "about.json").write_text(json.dumps({"id": d.name, "created": int(time.time())}))
        exchange(d, "backup", committing)
    finally:
        (d / "stage").unlink(missing_ok=True)
        recover(d)  # of a copy that failed nothing stays: it can be as large as the device


def restore(d, committing):
    """Puts the backup in the place of the virtual device. The backup stays, and it is only ever this instance's: two
    copies of one device in use would be two phones with one identity."""
    closed(d)
    recover(d)
    if backed_up(d) is None:
        raise Unusable("it has no backup of its own", "no-backup")
    if not is_whole(d, d / "backup" / "avd"):
        raise Unusable("its backup is damaged: the virtual device stays as it is")
    if lacks_data(d, d / "backup" / "avd", d / "avd"):
        if not was_opened(d, d / "backup" / "avd"):
            raise Unusable("its backup is from before the first start and has no data: the virtual device stays as it is, "
                           "create a new instance for an empty one")
        raise Unusable("its backup lacks a data disk that the virtual device has: the virtual device stays as it is")
    try:
        (d / "stage").write_text("restore")
        copy(d / "backup" / "avd", d / "avd.new")
        exchange(d, "avd", committing)
    finally:
        (d / "stage").unlink(missing_ok=True)
        recover(d)


if __name__ == "__main__":
    if sys.argv[1:2] != ["run"] or len(sys.argv) != 3:
        sys.exit(__doc__)
    fcntl.fcntl(0, fcntl.F_SETFD, fcntl.FD_CLOEXEC)  # run.lock is this process's alone
    sys.exit(supervise(json.loads(sys.argv[2])))
