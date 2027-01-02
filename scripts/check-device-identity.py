#!/usr/bin/env python3
"""A named device (`--device galaxy-a56`, `pixel-10-pro-fold`...) is the same device everywhere an app can ask:

    scripts/check-device-identity.py [--apk APK] [DEVICE...]   (default: every device of devices.tsv; needs a built runtime)

Part 1 (no JVM): devices.tsv itself: every line has a basis and a source that is listed, a value where it says there is one
and none where it says there is not, and a fingerprint is of the running Android release and made of the device's own parts.
Part 2 (headless launches of the test app, whose DeviceProbe logs what it reads in attachBaseContext, in onCreate
and in the first activity): Build, SystemProperties, native code's __system_property_get and `getprop` give the table's value for each property, and Runtime,
sysconf, /proc, ActivityManager, the display and the battery its figures; a WebView's pages and workers the processors, the memory and Android's platform; an HttpURLConnection sends http.agent; --build wins on every surface; and System.getProperty
answers as ART does. The same for a launch that names no device (phone, tablet, a WxH...), which is apksim's own, on both
engines: and there and everywhere else, none of what is read here says "robolectric" (the folders the app is given among it), and neither System.getProperty, setProperty and clearProperty nor Boolean.getBoolean, Integer.getInteger and Long.getLong have any of the engine's robolectric.*.
"""
import argparse
import concurrent.futures
import http.server
import os
import platform
import re
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LAUNCHER = os.environ.get("APKSIM_LAUNCHER", os.path.join(ROOT, "apksim"))
TABLE = os.path.join(ROOT, "runtime/src/main/resources/dev/apksim/devices.tsv")
RELEASE = "17"
OWN = "+apksim-"  # the groups of the devices that are apksim's own, by kind
# A launch's --device, and the kind of device it is; None is a launch without one.
DEFAULTS = {None: "phone", "tablet": "tablet", "foldable": "foldable", "desktop": "desktop", "tv": "tv", "watch-small": "watch", "auto": "auto",
            "400x800": "phone", "xr": "xr", "glasses": "glasses"}
ART = {None: "phone", "tablet": "tablet", "tv": "tv"}  # those launched with --engine art too
# Without these the Mac's processor cannot run the test app's libraries, and the engine interprets them all.
ART_NATIVELY = ("--move-shared-data", "--skip-library", "pagefixturefar")
# Its pages run scripts only when asked to, and only on such a Mac.
ART_PAGES = ("--webview", "offline") if sys.platform == "darwin" and platform.machine() == "arm64" else ()
BASES = {"published", "measured", "inferred", "unpublished"}
FAILED = []
NO_PAGES = []  # why WebViews had no page that runs scripts, a launch each
NO_SERIAL = {f"{by}.{key}": "" for by in ("systemproperties", "native") for key in ("ro.serialno", "ro.boot.serialno")}

# What libcore of Android 17 answers (java.lang.AndroidHardcodedSystemProperties, sun.misc.Version), whatever the device.
JAVA = {
    "os.name": "Linux", "java.vendor": "The Android Project", "java.vendor.url": "http://www.android.com/", "java.version": "0",
    "java.home": "/apex/com.android.art", "java.vm.name": "Dalvik", "java.vm.vendor": "The Android Project", "java.vm.version": "2.1.0",
    "java.vm.specification.name": "Dalvik Virtual Machine Specification", "java.vm.specification.vendor": "The Android Project",
    "java.vm.specification.version": "0.9", "java.specification.name": "Dalvik Core Library",
    "java.specification.vendor": "The Android Project", "java.specification.version": "0.9", "java.runtime.name": "Android Runtime",
    "java.runtime.version": "0.9", "java.class.version": "50.0", "java.class.path": ".", "user.home": "", "user.dir": "/",
    "java.vm.info": "<null>", "sun.arch.data.model": "<null>", "jdk.debug": "<null>",
}


def check(ok, what):
    if not ok:
        FAILED.append(what)
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    return ok


def table():
    """{device: {key: (value, basis, source)}} and the listed sources, as DeviceFigures.read has them."""
    devices, sources = groups_too()
    return {k: v for k, v in devices.items() if k[0] != "+"}, sources


def groups_too():
    devices, sources = {}, {}
    with open(TABLE, encoding="utf-8") as f:
        for line in f.read().split("\n"):
            if not line or line[0] == "#":
                continue
            fields = line.split("\t")
            if line[0] == "@":
                sources[fields[0][1:]] = fields[1]
                continue
            device, key, value, basis, source = fields
            mine = devices.setdefault(device, {})
            if key == "include":
                for k, v in devices[value].items():
                    mine[k] = (v[0], "inferred", source) if basis == "inferred" and v[0] else v
            else:
                mine[key] = (value, basis, source)
    return devices, sources


def check_table(devices, sources):
    for device, lines in devices.items():
        own = device.startswith(OWN)
        wrong = []
        for key, (value, basis, source) in lines.items():
            if basis not in (BASES | {"own"} if own else BASES) or source not in sources or (basis == "unpublished") != (value == ""):
                wrong.append(key)
        check(not wrong, f"{device}: each line has a basis, a listed source and a value to match {wrong or ''}")
        get = lambda k: lines[k][0]
        if get("ro.product.brand") == "samsung" and not own:  # Samsung: a phone is named after its model until its owner renames it
            check("hw.name" in lines and get("hw.name").startswith("Galaxy "), f"{device}: the name its Settings starts with is the one it is sold under")
        fingerprint = get("ro.build.fingerprint")
        if fingerprint:
            own = (f"{get('ro.product.brand')}/{get('ro.product.name')}/{get('ro.product.device')}:{RELEASE}/{get('ro.build.id')}/"
                   f"{get('ro.build.version.incremental')}:{get('ro.build.type')}/{get('ro.build.tags')}")
            check(fingerprint == own and lines["ro.build.fingerprint"][1] == "published",
                  f"{device}: its fingerprint is of a published Android {RELEASE} build, the one its other lines are of")


def check_framework(lines):
    """The build that apksim's own device says it runs is the framework's here: devices.tsv is to follow a new one."""
    lib = os.path.join(ROOT, "work/lib")
    jars = [f for f in (os.listdir(lib) if os.path.isdir(lib) else []) if re.fullmatch(r"android-all-.*\.jar", f)]
    if len(jars) != 1:
        return print(f"SKIP the framework's build.prop: {len(jars)} android-all jars in work/lib")
    with zipfile.ZipFile(os.path.join(lib, jars[0])) as z:
        props = dict(re.findall(r"^([\w.]+)=(.*)$", z.read("build.prop").decode(), re.M))
    wrong = {k: (v[0], props.get("ro.build.id" if k == "ro.build.display.id" else k)) for k, v in lines.items() if v[2] == "framework"}
    wrong = {k: v for k, v in wrong.items() if v[0] != v[1]}
    check(not wrong, f"apksim's own device runs the build of {jars[0]} {wrong or ''}")


def adb_shell(port, command):
    """The command's output and the device's banner, over the adb protocol straight to the instance: not the machine's adb server."""
    def packet(cmd, a0, a1, data=b""):
        c = struct.unpack("<I", cmd)[0]
        return struct.pack("<IIIIII", c, a0, a1, len(data), sum(data) & 0xFFFFFFFF, c ^ 0xFFFFFFFF) + data

    with socket.create_connection(("127.0.0.1", port), timeout=20) as s:
        stream = s.makefile("rb")

        def read():
            cmd, a0, a1, size, _, _ = struct.unpack("<IIIIII", stream.read(24))
            return struct.pack("<I", cmd), a0, a1, stream.read(size)

        s.sendall(packet(b"CNXN", 0x01000001, 256 * 1024, b"host::\0"))
        banner = read()[3].decode()
        s.sendall(packet(b"OPEN", 1, 0, f"shell:{command}\0".encode()))
        out = b""
        while True:
            cmd, remote, _, data = read()
            if cmd == b"WRTE":
                out += data
                s.sendall(packet(b"OKAY", 1, remote))
            elif cmd == b"CLSE":
                break
    return out.decode(errors="replace"), banner


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def drive(port, *cmds):
    return subprocess.run([sys.executable, os.path.join(ROOT, "scripts/drive.py"), str(port), *cmds], capture_output=True, text=True, timeout=180).stdout


class Agents(http.server.BaseHTTPRequestHandler):
    """Answers with the User-Agent headers of the request, at /xml as a document; at /offline, once the instance is offline."""

    def do_GET(self):
        if self.path == "/offline":
            drive(self.server.control, "network offline")
        said = "|".join(self.headers.get_all("User-Agent") or ["none"]).encode()
        if self.path == "/xml":
            said = b"<a>" + said + b"</a>"
        self.send_response_only(200)
        for name in ("Date", "Expires", "Last-Modified"):
            self.send_header(name, "Fri, 01 Jan 2021 00:00:00 GMT")
        self.send_header("Content-Encoding", "none")
        self.send_header("Content-Type", "text/xml" if self.path == "/xml" else "text/plain")
        self.send_header("Content-Length", str(len(said)))
        self.end_headers()
        try:
            self.wfile.write(said)
        except OSError:
            pass  # the connection went with the network

    def log_message(self, *args):
        pass


def probe(apk, *options, turned=False, engine=(), said=None):
    """({stage: {surface: {key: value}}}, getprop's, adb's banner) of a launch with those options; turned: then in landscape and dark.
    said: a list that takes what the launch printed."""
    port, adb = free_port(), free_port()
    env = dict(os.environ, APKSIM_STANDBY="0", APKSIM_DEVICE_PROFILE="")
    with tempfile.TemporaryFile("w+", errors="replace") as log, http.server.ThreadingHTTPServer(("127.0.0.1", 0), Agents) as agents:
        agents.control = port
        threading.Thread(target=agents.serve_forever, daemon=True).start()
        p = subprocess.Popen([LAUNCHER, "--headless", "--control", str(port), "--adb", str(adb), "--env",
                              "DEVICE_PROBE=true", "--env", f"DEVICE_PROBE_SERVER=http://127.0.0.1:{agents.server_port}/",
                              "--network-host", f"probe.test=127.0.0.1:{agents.server_port}", "--permissions", "grant", *engine, *options, apk],
                             env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            drive(port, "wait 1000")
            props, banner, text = {}, "", ""
            for _ in range(120):  # the adb device starts after the first frame, and the activity is probed after that, a WebView's page last
                try:
                    out, banner = adb_shell(adb, "getprop")
                    props = dict(re.findall(r"^\[(.+?)\]: \[(.*)\]$", out, re.M))
                    text = adb_shell(adb, "logcat -d -s DeviceProbe")[0]
                    if "activity done" in text:
                        break
                except (OSError, struct.error):
                    pass
                time.sleep(0.25)
            if turned:
                drive(port, "rotate right", "appearance dark", "wait 300")
                for _ in range(40):
                    text = adb_shell(adb, "logcat -d -s DeviceProbe")[0]
                    if text.count("changed done") >= 2:
                        break
                    time.sleep(0.25)
        finally:
            drive(port, "quit")
            try:
                p.wait(timeout=60)
            except subprocess.TimeoutExpired:
                p.kill()
            agents.shutdown()
        log.seek(0)
        launch = log.read()
    if said is not None:
        said.append(launch)
    stages = {"attach": {}, "create": {}, "activity": {}, "changed": {}}
    for stage, surface, key, value in re.findall(r"DeviceProbe\S*:? +(attach|create|activity|changed) (\w+) ([\w.]+)=(.*)$", text, re.M):
        stages[stage].setdefault(surface, {})[key] = value.rstrip()
    if not stages["changed"]:
        del stages["changed"]
    if not stages["activity"] or not props:
        print(launch[-3000:])
    return stages, props, banner


def near(a, b, tolerance):
    try:
        return abs(float(a) - float(b)) <= tolerance
    except (TypeError, ValueError):
        return False


def differences(lines, stages, props):
    """What each surface says that the device's lines do not, as text; a figure they do not have is not compared."""
    wrong = []

    def same(where, got, want, tolerance=None):
        if not (near(got, want, tolerance) if tolerance is not None else got == want):
            wrong.append(f"{where}: {got!r}, not {want!r}")

    get = lambda k: lines.get(k, ("",))[0]
    for stage, surfaces in stages.items():
        s = lambda surface, key: surfaces.get(surface, {}).get(key)
        if get("hw.refresh.hz"):
            for key in ("refresh.hz", "mode.hz"):
                same(f"{stage} display {key}", s("display", key), get("hw.refresh.hz"), 0.1)
        size = s("display", "size")
        for surface, key in (("display", "mode.size"), ("resources", "size"), ("window", "size")):
            if stage != "changed" or key != "mode.size":  # the mode's is the panel's own way up
                same(f"{stage} {surface} {key}", s(surface, key), size)
        if get("hw.inches"):
            w, h = map(int, s("display", "size").split("x"))
            for surface, key in (("display", "xdpi"), ("display", "ydpi"), ("resources", "xdpi")):
                same(f"{stage} {surface} {key}", s(surface, key), (w * w + h * h) ** 0.5 / float(get("hw.inches")), 1)
        if stage == "changed":
            continue
        for key in lines:
            if key.startswith("hw.") or key == "screen":
                continue
            value = get(key)
            for surface in ("systemproperties", "native"):
                same(f"{stage} {surface} {key}", surfaces.get(surface, {}).get(key), value)
            build = surfaces.get("build", {})
            if key in build and not (key == "ro.build.date.utc" and not value):
                same(f"{stage} Build {key}", build[key], value or "unknown")
            if stage == "activity":
                same(f"getprop {key}", props.get(key, ""), value)
        own = props.get("ro.serialno", "")
        same(f"{stage} the shell's serial is a device's", bool(re.fullmatch("[A-Z0-9]{8,}", own)) and props.get("ro.boot.serialno") == own, True)
        same(f"{stage} serial", surfaces.get("serial"), {"getSerial": "refused", "field": "unknown", **NO_SERIAL})
        groups = [g.split(":") for g in get("hw.cpus").split(",")]
        cpus = sum(int(g[0]) for g in groups if g[0])  # they may not be known
        for surface, key in (("runtime", "cpus"), ("native", "cpus"), ("native", "affinity"), ("proc", "cpus")):
            if cpus:
                same(f"{stage} {surface} {key}", s(surface, key), str(cpus))
        parts = {}
        for g in groups:
            if len(g) > 1:
                parts[g[2]] = parts.get(g[2], 0) + int(g[0])
        if parts:
            same(f"{stage} /proc/cpuinfo's parts", s("proc", "parts"), ",".join(f"{n}:{p}" for p, n in parts.items()))
            same(f"{stage} cpu0's highest frequency", s("sys", "cpu0.max.khz"), groups[0][6])
        # Those of the device's cores, or none when they were not found: never the host's.
        same(f"{stage} /proc/cpuinfo's implementers", s("proc", "implementers"), ",".join(dict.fromkeys(g[1] for g in groups if len(g) > 1)))
        for surface in ("native", "proc", "activitymanager"):  # sysconf counts 16 KB pages
            same(f"{stage} {surface} memory", s(surface, "memory.kb"), get("hw.mem.kb"), 16)
        if get("hw.mem.advertised.mb"):
            same(f"{stage} advertised memory", s("activitymanager", "memory.advertised"), str(int(get("hw.mem.advertised.mb")) << 20))
        same(f"{stage} available memory within the total", s("activitymanager", "available.fits"), "true")
        if get("dalvik.vm.heapsize"):
            same(f"{stage} large memory class", s("activitymanager", "heap.large.mb") + "m", get("dalvik.vm.heapsize"))
        if get("dalvik.vm.heapgrowthlimit"):
            same(f"{stage} memory class", s("activitymanager", "heap.mb") + "m", get("dalvik.vm.heapgrowthlimit"))
            same(f"{stage} Runtime.maxMemory", int(s("runtime", "heap.kb")) // 1024, int(get("dalvik.vm.heapgrowthlimit")[:-1]))
        if get("hw.battery.mah"):
            same(f"{stage} battery", s("battery", "design.mah"), get("hw.battery.mah"), 0.5)
        kernel = get("hw.kernel")
        if kernel:
            same(f"{stage} uname", s("native", "kernel"), kernel)
        same(f"{stage} os.version", s("java", "os.version"), s("native", "kernel"))
        same(f"{stage} SecurityStateManager's kernel", s("security", "kernel"), s("native", "kernel").split("-")[0])
        for key, value in JAVA.items():
            same(f"{stage} System.getProperty {key}", s("java", key), value)
        model = get("ro.product.model") or "unknown"
        agent = f"Dalvik/2.1.0 (Linux; U; Android {RELEASE}; {model}" + f" Build/{get('ro.build.id') or 'unknown'})"
        same(f"{stage} http.agent", s("java", "http.agent"), agent)
    sizes = [stages[stage]["display"]["size"] for stage in ("attach", "create", "activity")]
    same("the display's size in attachBaseContext, onCreate and the activity", sizes, [get("screen") or sizes[2]] * 3)
    if "changed" in stages:
        same("the display's size turned", stages["changed"]["display"]["size"], "x".join(reversed(sizes[2].split("x"))))
    charge = stages["activity"]["battery"]
    if get("hw.battery.mah"):
        same("the battery's charge", int(charge["charge.uah"]) / 1000, int(get("hw.battery.mah")) * int(charge["level"]) / 100, 1)
    return wrong


def page_differences(stages, workers=True):
    """
    What a page's scripts read, in every place a WebView runs one: Runtime.availableProcessors, and the platform and the memory
    Android's WebView tells of the same device (MemTotal to the nearest power of two, 1 to 8 GB).
    """
    said = stages["activity"].get("webview", {})
    if said.get("engine", "no answer") != "no answer":
        NO_PAGES.append(said["engine"])
        return []
    activity = stages["activity"]
    memory = min((1, 2, 4, 8), key=lambda gb: abs(gb * 1024 - int(activity["proc"]["memory.kb"]) // 1024))
    want = {"processors": activity["runtime"]["cpus"], "memory": str(memory), "platform": f"Linux {activity['java']['os.arch']}"}
    return [f"a WebView's {where} says {key} {said.get(f'{where}.{key}')!r}, not {value!r}"
            for where in ("page", "frame", *(("worker", "nested") if workers else ())) for key, value in want.items() if said.get(f"{where}.{key}") != value]


def agent_differences(stages, art=False):
    """HttpURLConnection names itself by http.agent, as Android's does, unless the app gives it a name. And a getter that declares no exception throws none offline."""
    activity = stages["activity"]
    agent = activity["java"]["http.agent"]
    want = {"sent": agent, "own": "own/1", "changed": "changed/1", "back": agent,
            "stream": agent, "content": agent, "typed": agent, "document": agent, "date": agent,
            "theirs": "none", "theirs.opened": "none",  # a connection class of the app's own
            "cleared": "none" if art else agent,  # the app has no http.agent: the default engine keeps its first one (network.md)
            "nulled": agent, "routed.content": agent, "routed.typed": agent}
    if not art:  # a null value: ART's own handling comes with upstream's connection (network.md)
        want.update({"kept": "own/1", "unset": "false"})
    said = activity.get("http", {})
    wrong = [f"HttpURLConnection's User-Agent, {key}: {said.get(key)!r}, not {value!r}" for key, value in want.items() if said.get(key) != value]
    want = {"network": "gone", **{f"{where}.{key}": value for where, when, encoding in (("loopback", "1609459200000", "none"), ("name", "0", "null"))  # loopback needs no network
                                  for key, value in (("date", when), ("expiration", when), ("modified", when), ("encoding", encoding))}}
    if art:  # the default engine's getters are not part of this: it answers loopback's offline
        want.update({f"{where}.{key}": value for where in ("loopback", "name")
                     for key, value in (("header", "null"), ("first", "null"), ("type", "null"), ("length", "-1"), ("number", "-7"), ("headers", "0"))})
        want.update({"secure.header": "[null]", "secure.length": "[-1]", "secure.date": "[0]"})
    said = activity.get("offline", {})
    return wrong + [f"HttpURLConnection offline, {key}: {said.get(key)!r}, not {value!r}" for key, value in want.items() if said.get(key) != value]


def names(lines, stages, props, banner, device, art=False):
    """Where the device's name is not its model, and where what runs the app shows."""
    wrong = []
    model = lines["ro.product.model"][0]
    for key in ("ro.product.name", "ro.product.model", "ro.product.device"):
        want = lines[key][0] or ("apksim" if key == "ro.product.name" else "apksim_" + re.sub(r"[^A-Za-z0-9._@-]", "_", device or "phone"))
        if f"{key}={want};" not in banner:
            wrong.append(f"adb's banner: {banner}, without {key}={want}")
    activity = stages["activity"]
    said = activity.get("settings", {}).get("device_name")
    name = lines.get("hw.name", ("",))[0] or model or "unknown"
    if said != name:
        wrong.append(f"Settings' device_name: {said!r}, not {name!r}")
    said = activity.get("settings", {}).get("bluetooth.adapter")
    if said != name:
        wrong.append(f"the Bluetooth adapter's name: {said!r}, not {name!r}")
    agent = activity.get("webview", {}).get("user.agent", "")
    want = f"(Linux; Android {RELEASE}; {model or 'unknown'} Build/{lines['ro.build.id'][0] or 'unknown'}; wv)"
    if want not in agent:
        wrong.append(f"WebView's user agent: {agent!r}, without {want}")
    said = [(f"{stage} {surface} {key}", value) for stage, surfaces in stages.items() for surface, of in surfaces.items() for key, value in of.items()]
    said += [(f"getprop {key}", value) for key, value in props.items()] + [("adb's banner", banner)]
    wrong += [f"{stage} the engine's {key[9:]} (System, Boolean, Integer or Long): {value!r}, not null" for stage, surfaces in stages.items()
              for key, value in surfaces.get("paths", {}).items()
              if key.startswith("property.") and key not in ("property.offline.readback", "property.offline.propsReadback", "property.offline.cleared") and value != "<null>"]
    for stage, surfaces in stages.items():
        paths = surfaces.get("paths")
        if not paths:
            continue
        expected = [("property.offline.readback", "true"), ("property.offline.propsReadback", "true"),
                    ("property.offline.cleared", "true"), ("props.os.name", "Linux"),
                    ("props.java.vm.name", "Dalvik"), ("props.view.remove", "v1")]
        for form in ("empty", "wrapped"):  # a replaced set, then the old one put back
            expected += [(f"props.{form}.meanwhile", "v2"), (f"props.{form}.left", "<null>"), (f"props.{form}.tmpdir", "true")]
        if not art:  # ART's GuestSystem.getProperties() clones when adding live keys
            expected.append(("props.view.write", "v1"))
        for key, want in expected:
            if paths.get(key) != want:
                wrong.append(f"{stage} {key}: {paths.get(key)!r}, not {want!r}")
    return wrong + [f"{where}: {value!r}" for where, value in said if "robolectric" in value.lower()]


def check_device(apk, device, lines):
    stages, props, banner = probe(apk, *(("--device", device) if device else ()), turned=True)
    if not stages["activity"] or not props:
        return ["the app or the adb device did not answer"]
    wrong = differences(lines, stages, props) + names(lines, stages, props, banner, device) + page_differences(stages) + agent_differences(stages)
    if "changed" not in stages:
        wrong.append("no configuration change after rotate and appearance")
    return wrong


def check_art(apk, device, lines, translated):
    """The same device under --engine art, its libraries interpreted or run by the Mac's processor, but for two things that engine does not have: a serial number nobody gave, and PowerProfile."""
    said = []
    stages, props, banner = probe(apk, *(("--device", device) if device else ()), said=said, engine=("--engine", "art", "--allow-native", *ART_PAGES, *(("--translate-arm64",) if translated else ART_NATIVELY)))
    if not stages["activity"] or not props:
        return ["the app or the adb device did not answer"]
    wrong = names(lines, stages, props, banner, device, art=True) + page_differences(stages, workers=False) + agent_differences(stages, art=True)  # WebKit lets nobody say it for a worker
    if not translated and "running ARM64 Android libraries natively" not in said[0]:
        why = re.search(r"interpreting ARM64 Android libraries: .*", said[0])
        wrong.append(f"the libraries did not run natively ({why[0] if why else 'the launch does not say why'})")
    absent = re.compile(r"\w+ (the shell's serial is a device's: False|battery: .*ClassNotFoundException: com.android.internal.os.PowerProfile)")
    return wrong + [w for w in differences(lines, stages, props) if not absent.match(w)]


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--apk", default=os.path.join(ROOT, "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk"))
    a.add_argument("--table-only", action="store_true", help="part 1 only")
    a.add_argument("--defaults-only", action="store_true", help="of part 2, apksim's own devices only")
    a.add_argument("-j", type=int, default=3, help="launches at a time")
    a.add_argument("device", nargs="*")
    o = a.parse_args()
    everything, sources = groups_too()
    devices = {k: v for k, v in everything.items() if k[0] != "+"}
    own = {k[len(OWN):]: v for k, v in everything.items() if k.startswith(OWN)}
    check_table({**devices, **{OWN + k: v for k, v in own.items()}}, sources)
    check(set(own) == set(DEFAULTS.values()), f"and every kind of apksim's own device is in it ({', '.join(own)})")
    check_framework(own["phone"])
    if o.table_only:
        sys.exit(1 if FAILED else 0)
    unknown = [d for d in o.device if d not in devices]
    if unknown:
        a.error(f"not in devices.tsv: {' '.join(unknown)}")
    named = o.device or list(devices)
    with concurrent.futures.ThreadPoolExecutor(o.j) as pool:
        results = {d: pool.submit(check_device, o.apk, d, devices[d]) for d in (() if o.defaults_only else named)}
        plain = {d: pool.submit(check_device, o.apk, d, own[kind]) for d, kind in (() if o.device else DEFAULTS.items())}
        art = os.path.isfile(os.path.join(ROOT, "work/art.jar"))
        natively = (False, True) if sys.platform == "darwin" and platform.machine() == "arm64" else (False,)
        on_art = {(d, by): pool.submit(check_art, o.apk, d, own[kind], not by)
                  for d, kind in (ART.items() if art and not o.device else ()) for by in natively}
        # A device whose processors are not WebKit's own number, which is 8 at most.
        on_webkit = pool.submit(probe, o.apk, "--device", "galaxy-z-flip7", "--jvm", "-Dapksim.webview=webkit") if ART_PAGES and not o.device else None
        given = pool.submit(probe, o.apk, "--device", named[0], "--build", "MODEL=Given", "--build", "BRAND=given")
        printed = [d for d in named if devices[d]["ro.build.fingerprint"][0]]
        release = pool.submit(probe, o.apk, "--device", printed[0], "--build", "VERSION.RELEASE=18") if printed else None
        own_given = pool.submit(probe, o.apk, "--build", "MODEL=Given", "--build", "BRAND=given")
        # A device with a sales name of its own: a given model is the name there too.
        renamed = pool.submit(probe, o.apk, "--device", "galaxy-a56", "--build", "MODEL=Given")
        # The adapter's name by either way to it, each the first question of a launch of its own.
        bluetooth = {(d, way): pool.submit(probe, o.apk, *(("--device", d) if d else ()), "--env", f"DEVICE_PROBE_BLUETOOTH={way}")
                     for d in (None, "galaxy-a56") for way in ("adapter", "manager", "attach")}
        # A device without Bluetooth has no adapter, whoever asks first.
        no_bluetooth = pool.submit(probe, o.apk, "--feature", "android.hardware.bluetooth=false", "--env", "DEVICE_PROBE_BLUETOOTH=adapter")
        given_serial = pool.submit(probe, o.apk, "--serial", "R5CT20ABCDE")
        for d, r in results.items():
            wrong = r.result()
            check(not wrong, f"{d}: Build, SystemProperties, native code, getprop and the figures agree with devices.tsv")
            for w in wrong:
                print("       " + w)
        for d, r in plain.items():
            wrong = r.result()
            check(not wrong, f"{'--device ' + d if d else 'no --device'}: apksim's own device on every surface, and nothing says robolectric")
            for w in wrong:
                print("       " + w)
        if not art:
            print("SKIP --engine art: no work/art.jar (scripts/build-art.sh)")
        for (d, by), r in on_art.items():
            wrong = r.result()
            check(not wrong, f"{'--device ' + d if d else 'no --device'} --engine art, libraries {'run natively' if by else 'interpreted'}: the same device of apksim's own")
            for w in wrong:
                print("       " + w)
        if on_webkit:
            stages = on_webkit.result()[0]
            wrong = page_differences(stages, workers=False) if stages["activity"] else ["the app did not answer"]
            check(not wrong, f"galaxy-z-flip7, its WebViews on the Mac's WebKit: the device's processors {wrong or ''}")
        for d, launch in ((named[0], given), ("apksim's own device", own_given)):
            stages, props, banner = launch.result()
            said = [surfaces.get(s, {}).get(k) for surfaces in stages.values() for s in ("build", "systemproperties", "native")
                    for k in ("ro.product.model", "ro.product.brand")] + [props.get("ro.product.model"), props.get("ro.product.brand")]
            check(said == ["Given", "given"] * 10 and "ro.product.model=Given;" in banner, f"--build wins over {d} on every surface ({said})")
            said = stages["attach"].get("build", {}).get("ro.build.fingerprint")
            check(said == "unknown", f"and the device's fingerprint does not stay on another brand's ({said})")
        stages = renamed.result()[0]
        said = [stages["activity"].get("settings", {}).get(k) for k in ("device_name", "bluetooth.adapter")]
        check(said == ["Given", "Given"], f"--build MODEL= is the name of a device that is sold under another ({said})")
        for (d, way), r in bluetooth.items():
            lines = devices[d] if d else own["phone"]
            name = lines.get("hw.name", ("",))[0] or lines["ro.product.model"][0]
            stages = r.result()[0]
            said = stages["create"].get("bluetooth", {})
            want = {"adapter": name, "manager": name, "on": "true", "named.adapter": "Named by the app", "named.manager": "Named by the app"}
            check(said == want, f"{'--device ' + d if d else 'no --device'}: Bluetooth's name asked for by BluetoothAdapter and BluetoothManager, the {way} first ({said})")
            if way == "attach":
                said = stages["attach"].get("bluetooth", {})
                check(said == {"adapter": name}, f"{'--device ' + d if d else 'no --device'}: and in attachBaseContext ({said})")
        said = no_bluetooth.result()[0]["create"].get("bluetooth", {})
        check(said.get("adapter") == said.get("manager") == "<null>", f"--feature android.hardware.bluetooth=false: no adapter, BluetoothAdapter asked first ({said})")
        if release:
            stages, props, _ = release.result()
            said = [surfaces.get(s, {}).get("ro.build.fingerprint") for surfaces in stages.values() for s in ("build", "systemproperties", "native")]
            check(said == ["unknown", "", ""] * 3 and "ro.build.fingerprint" not in props and props.get("ro.build.version.release") == "18",
                  f"nor on another Android release's ({said})")
        stages, props, _ = given_serial.result()
        said = stages["attach"].get("javaset", {}).get("jdk.debug")
        check(said == "the app's", f"System.getProperty gives a property the app set before it asked for any ({said})")
        said = [s.get("serial") for s in stages.values()]
        check(props.get("ro.serialno") == props.get("ro.boot.serialno") == "R5CT20ABCDE" and
              said == [{"getSerial": "refused", "field": "unknown", **NO_SERIAL}] * 3, f"--serial is the shell's, and refused to the app ({said})")
    if NO_PAGES:
        print(f"SKIP what a page's scripts read in {len(NO_PAGES)} launches: no WebView page ({', '.join(sorted(set(NO_PAGES)))})")
    sys.exit(1 if FAILED else 0)


if __name__ == "__main__":
    main()
