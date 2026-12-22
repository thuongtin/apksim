#!/usr/bin/env python3
"""A named device (`--device galaxy-a56`, `pixel-10-pro-fold`...) is the same device everywhere an app can ask:

    scripts/check-device-identity.py [--apk APK] [DEVICE...]   (default: every device of devices.tsv; needs a built runtime)

Part 1 (no JVM): devices.tsv itself: every line has a basis and a source that is listed, a value where it says there is one
and none where it says there is not, and a fingerprint is of the running Android release and made of the device's own parts.
Part 2 (headless launches of the test app, whose DeviceProbe logs what it reads in attachBaseContext, in onCreate
and in the first activity): Build, SystemProperties, native code's __system_property_get and `getprop` give the table's value for each property, and Runtime,
sysconf, /proc, ActivityManager, the display and the battery its figures; --build wins on every surface; a device with no
profile keeps what it had; and System.getProperty answers as ART does.
"""
import argparse
import concurrent.futures
import os
import re
import socket
import struct
import subprocess
import sys
import tempfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LAUNCHER = os.environ.get("APKSIM_LAUNCHER", os.path.join(ROOT, "apksim"))
TABLE = os.path.join(ROOT, "runtime/src/main/resources/dev/apksim/devices.tsv")
RELEASE = "17"
BASES = {"published", "measured", "inferred", "unpublished"}
FAILED = []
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
    """{device: {key: (value, basis, source)}} and the listed sources, as DeviceProfile.read has them."""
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
    return {k: v for k, v in devices.items() if k[0] != "+"}, sources


def check_table(devices, sources):
    for device, lines in devices.items():
        wrong = []
        for key, (value, basis, source) in lines.items():
            if basis not in BASES or source not in sources or (basis == "unpublished") != (value == ""):
                wrong.append(key)
        check(not wrong, f"{device}: each line has a basis, a listed source and a value to match {wrong or ''}")
        get = lambda k: lines[k][0]
        fingerprint = get("ro.build.fingerprint")
        if fingerprint:
            own = (f"{get('ro.product.brand')}/{get('ro.product.name')}/{get('ro.product.device')}:{RELEASE}/{get('ro.build.id')}/"
                   f"{get('ro.build.version.incremental')}:{get('ro.build.type')}/{get('ro.build.tags')}")
            check(fingerprint == own and lines["ro.build.fingerprint"][1] == "published",
                  f"{device}: its fingerprint is of a published Android {RELEASE} build, the one its other lines are of")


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


def probe(apk, *options, turned=False):
    """({stage: {surface: {key: value}}}, getprop's, adb's banner) of a launch with those options; turned: then in landscape and dark."""
    port, adb = free_port(), free_port()
    env = dict(os.environ, APKSIM_STANDBY="0", APKSIM_DEVICE_PROFILE="")
    with tempfile.TemporaryFile("w+", errors="replace") as log:
        p = subprocess.Popen([LAUNCHER, "--headless", "--control", str(port), "--adb", str(adb), "--jvm",
                              "-Ddev.apksim.testapp.device_probe=true", *options, apk], env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            drive(port, "wait 1000")
            props, banner, text = {}, "", ""
            for _ in range(60):  # the adb device starts after the first frame, and the activity is probed after that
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
        log.seek(0)
        launch = log.read()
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


def check_device(apk, device, lines):
    stages, props, banner = probe(apk, "--device", device, turned=True)
    wrong = differences(lines, stages, props) if stages["activity"] and props else ["the app or the adb device did not answer"]
    if "changed" not in stages:
        wrong.append("no configuration change after rotate and appearance")
    model = lines["ro.product.model"][0] or "apksim_" + re.sub(r"[^A-Za-z0-9._@-]", "_", device)
    if f"ro.product.model={model};" not in banner:
        wrong.append(f"adb's banner: {banner}")
    return wrong


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--apk", default=os.path.join(ROOT, "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk"))
    a.add_argument("--table-only", action="store_true", help="part 1 only")
    a.add_argument("-j", type=int, default=3, help="launches at a time")
    a.add_argument("device", nargs="*")
    o = a.parse_args()
    devices, sources = table()
    check_table(devices, sources)
    if o.table_only:
        sys.exit(1 if FAILED else 0)
    unknown = [d for d in o.device if d not in devices]
    if unknown:
        a.error(f"not in devices.tsv: {' '.join(unknown)}")
    names = o.device or list(devices)
    with concurrent.futures.ThreadPoolExecutor(o.j) as pool:
        results = {d: pool.submit(check_device, o.apk, d, devices[d]) for d in names}
        given = pool.submit(probe, o.apk, "--device", names[0], "--build", "MODEL=Given", "--build", "BRAND=given")
        printed = [d for d in names if devices[d]["ro.build.fingerprint"][0]]
        release = pool.submit(probe, o.apk, "--device", printed[0], "--build", "VERSION.RELEASE=18") if printed else None
        plain = pool.submit(probe, o.apk)
        given_serial = pool.submit(probe, o.apk, "--serial", "R5CT20ABCDE")
        for d, r in results.items():
            wrong = r.result()
            check(not wrong, f"{d}: Build, SystemProperties, native code, getprop and the figures agree with devices.tsv")
            for w in wrong:
                print("       " + w)
        stages, props, _ = given.result()
        said = [surfaces.get(s, {}).get(k) for surfaces in stages.values() for s in ("build", "systemproperties", "native")
                for k in ("ro.product.model", "ro.product.brand")] + [props.get("ro.product.model"), props.get("ro.product.brand")]
        check(said == ["Given", "given"] * 10, f"--build wins over the named device on every surface ({said})")
        said = stages["attach"].get("build", {}).get("ro.build.fingerprint")
        check(said == "unknown", f"and the device's fingerprint does not stay on another brand's ({said})")
        if release:
            stages, props, _ = release.result()
            said = [surfaces.get(s, {}).get("ro.build.fingerprint") for surfaces in stages.values() for s in ("build", "systemproperties", "native")]
            check(said == ["unknown", "", ""] * 3 and "ro.build.fingerprint" not in props and props.get("ro.build.version.release") == "18",
                  f"nor on another Android release's ({said})")
        stages, props, _ = plain.result()
        said = [surfaces.get("build", {}).get(k) for surfaces in stages.values() for k in ("ro.product.model", "ro.build.fingerprint")]
        check(said == ["robolectric", "robolectric"] * 3, f"a launch with no --device keeps its identity ({said})")
        java = stages["attach"].get("java", {})
        wrong = {k: java.get(k) for k, v in JAVA.items() if java.get(k) != v}
        check(java and not wrong, f"and System.getProperty answers as ART does there too {wrong or ''}")
        said = stages["attach"].get("javaset", {}).get("jdk.debug")
        check(said == "the app's", f"and gives a property the app set before it asked for any ({said})")
        said = stages["activity"].get("battery", {})
        check(near(said.get("design.mah"), 4000, 0.5) and near(said.get("charge.uah"), 40000 * int(said.get("level", 0)), 1000),
              f"and its battery is one of 4000 mAh in PowerProfile and in its charge ({said})")
        stages, props, _ = given_serial.result()
        said = [s.get("serial") for s in stages.values()]
        check(props.get("ro.serialno") == props.get("ro.boot.serialno") == "R5CT20ABCDE" and
              said == [{"getSerial": "refused", "field": "unknown", **NO_SERIAL}] * 3, f"--serial is the shell's, and refused to the app ({said})")
    sys.exit(1 if FAILED else 0)


if __name__ == "__main__":
    main()
