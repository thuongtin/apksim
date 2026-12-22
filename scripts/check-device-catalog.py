#!/usr/bin/env python3
"""The device catalogue and `apksim devices` (docs/internals/device-catalogue.md); needs a built runtime:

    scripts/check-device-catalog.py [--apk APK [DEVICE...]]

Part 1: the catalogue's files are whole, and say of no device what its sources did not: a build only where a probe ran
Android 17, and a fingerprint made of that device's own parts.
Part 2: `apksim devices` in a state folder of its own, with a small made list in place of Google's: finding a device by each of
its names, the filters, codes that several devices share, records with something missing, devices apksim cannot be, and a
bad list refused. No network.
Part 3, with --apk (the test app): devices of the catalogue launched, and every surface compared with what `apksim devices show` says of
them, by check-device-identity.py's code; one of them, with the made list, as a model code nobody measured.
"""
import argparse
import concurrent.futures
import importlib.util
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
DATA = ROOT / "runtime/src/main/resources/dev/apksim/catalog"
RELEASE = "17"
SHARDS = 16
# Launched by part 3: measured with a build of the running release, measured without one, known from the
# catalogue alone (its battery, rate and panel assumed), and with a battery and a rate from its open Android build.
LAUNCHED = ["google/grizzly", "samsung/a16", "Lenovo/TB336FU", "Xiaomi/fuxi"]
# Of one build, or of one phone. A probe's serial numbers and the like never belong in the files.
BUILD = {"ro.build.id", "ro.build.display.id", "ro.build.version.incremental", "ro.build.version.security_patch",
         "ro.build.fingerprint", "ro.build.date.utc", "ro.build.user", "ro.build.host", "ro.bootloader", "hw.kernel"}
MODEL = {"ro.product.brand", "ro.product.manufacturer", "ro.product.model", "ro.product.name", "ro.product.device",
         "ro.product.board", "ro.hardware", "ro.board.platform", "ro.soc.manufacturer", "ro.soc.model",
         "ro.product.first_api_level", "ro.build.type", "ro.build.tags", "dalvik.vm.heapstartsize", "dalvik.vm.heapgrowthlimit",
         "dalvik.vm.heapsize", "dalvik.vm.heapmaxfree", "hw.mem.kb", "hw.cpus", "hw.dpi", "hw.android"}
# Launched with the made list: another model code of a device measured on the running release, so with no build of its own.
OTHER_MODEL = "google/akita/Nobody's 8a"
FAILED = []

# Rows as Google's list has them. Devices of the catalogue, and the shapes that need a rule: a device with several model
# codes, one listed under its maker's name too, a code of two devices, a folding device, a device the catalogue does not have.
LIST = [
    ("Samsung", "Galaxy A16", "a16", "SM-A165F"), ("Samsung", "Galaxy A16", "a16", "SM-A165M"),
    ("Samsung", "Galaxy A16 5G", "a16x", "SM-A166B"), ("Samsung", "Galaxy A16 5G", "a16x", "SM-A166P"),
    ("Google", "Pixel 11 Pro", "grizzly", "Pixel 11 Pro"), ("Google", "Pixel 8a", "akita", "Pixel 8a"), ("Google", "Pixel 8a", "akita", "Nobody's 8a"),
    ("Redmi", "Redmi Note 8", "ginkgo", "GINKGO"), ("Xiaomi", "Redmi Note 8", "ginkgo", "Redmi Note 8"),
    ("Lenovo", "Lenovo Idea Tab", "TB336FU", "TB336FU"), ("Google", "Nexus 6P", "angler", "Nexus 6P"),
    ("Samsung", "Galaxy Z Fold7", "q7q", "SM-F966B"), ("Samsung", "Galaxy Z Fold7", "q7q", "SM-F966U"),
    ("Redmi", "Redmi Note 10 Pro", "sweet", "SAME-1"), ("ZTE", "Blade", "sweet", "SAME-1"),
    ("Made Up", "Nobody's \"One\", with a comma", "nobodys_one", "NB-1"),
]


# What a launch takes of a device whose record has several screens, or a panel's size with the density of a smaller mode:
# a tablet's size in a phone's record, two modes, only the panel's, and a size that belongs to the density.
SCREENS = {"samsung/a30s": (720, 1560, 280), "OnePlus/OnePlus9Pro": (1080, 2412, 480), "samsung/e3q": (1080, 2340, 450),
           "samsung/pa2q": (1080, 2340, 450), "google/raven": (1440, 3120, 560)}


def check(ok, what):
    if not ok:
        FAILED.append(what)
    print(("ok   " if ok else "FAIL ") + what, flush=True)
    return ok


def files():
    keys, wrong, seventeen, records, figures = {}, [], [], 0, {}
    for i in range(SHARDS):
        rows = [line.split("\t") for line in (DATA / f"{i:02d}.tsv").read_text(encoding="utf-8").rstrip("\n").split("\n")]
        records += len(rows)
        if [r[0].lower().encode() for r in rows] != sorted(r[0].lower().encode() for r in rows):
            wrong.append(f"{i:02d}.tsv is not sorted by code name")
        for r in rows:
            key = f"{r[1]}/{r[0]}"
            if len(r) != 15 or sum(r[0].lower().encode()) % SHARDS != i or key in keys:
                wrong.append(f"{key}: {len(r)} columns, in {i:02d}.tsv")
                continue
            for f in r[14].split("|") if r[14] else ():
                m = re.fullmatch(r"(hw\.battery\.mah|hw\.refresh\.hz|hw\.inches)=(\d+(?:\.\d+)?)@(lineageos|androidsdk)", f)
                if m and float(m[2]) > 0:
                    figures[m[1]] = figures.get(m[1], 0) + 1
                else:
                    wrong.append(f"{key}: {f}")
            facts = dict(f.split("=", 1) for f in r[13].split("|")) if r[13] else {}
            keys[key] = facts
            other = set(facts) - MODEL - (BUILD if facts.get("hw.android") == RELEASE else set())
            if other:
                wrong.append(f"{key}: {sorted(other)} of Android {facts.get('hw.android')}")
            if facts.get("ro.build.fingerprint"):
                seventeen.append(key)
                own = ("{ro.product.brand}/{ro.product.name}/{ro.product.device}:" + RELEASE + "/{ro.build.id}/"
                       "{ro.build.version.incremental}:{ro.build.type}/{ro.build.tags}")
                own = re.sub(r"\{(.+?)\}", lambda m: facts.get(m.group(1), "?"), own)
                if own != facts["ro.build.fingerprint"] or key != f"{facts['ro.product.brand']}/{facts['ro.product.device']}":
                    wrong.append(f"{key}: {facts['ro.build.fingerprint']}")
    about = dict(line.split("\t") for line in (DATA / "about.tsv").read_text().rstrip("\n").split("\n"))
    check(not wrong, f"the catalogue's files are sorted, whole and in their shards, with builds of Android {RELEASE} only {wrong[:5] or ''}")
    counts = (records, sum(bool(f) for f in keys.values()), len(seventeen))
    said = tuple(int(about[k]) for k in ("catalogue.records", "measured.devices", "measured.android17"))
    check(counts == said, f"they have the devices, measured ones and Android {RELEASE} builds about.tsv counts ({counts}, {said})")
    said = {k: int(about[f"figures.{n}"]) for k, n in (("hw.battery.mah", "battery"), ("hw.refresh.hz", "refresh"), ("hw.inches", "inches"))}
    check(figures == said, f"and its batteries, refresh rates and panel sizes ({figures}, {said})")
    lines = [line.split("\t") for line in (DATA / "groups.tsv").read_text().rstrip("\n").split("\n")]
    bad = [g for g in lines if len(g) != 5 or g[2] in BUILD]
    check(not bad, f"what is inferred for a chip or a brand is never of a build {bad or ''}")


def devices(home, *args):
    """(exit code, stdout, stderr) of `apksim devices ARGS`."""
    p = subprocess.run([str(ROOT / "apksim"), "devices", *args], capture_output=True, text=True, timeout=120,
                       env=dict(os.environ, APKSIM_HOME=str(home)))
    return p.returncode, p.stdout, p.stderr.strip()


def google(path, rows, header="Retail Branding,Marketing Name,Device,Model"):
    line = lambda r: ",".join('"' + c.replace('"', '""') + '"' if set(c) & set(',"') else c for c in r)
    path.write_bytes(("\r\n".join([header] + [line(r) for r in rows]) + "\r\n").encode("utf-16"))


def command(work):
    empty, home = work / "empty", work / "home"
    filler = [("Filler", f"Filler {i}", f"filler{i}", f"FL-{i}") for i in range(20000)]
    google(work / "list.csv", LIST + filler)
    google(work / "short.csv", LIST)
    google(work / "other.csv", LIST + filler, "Brand,Name,Device,Model")
    said = devices(home, "update", "--from", str(work / "list.csv"))
    if not check(said[0] == 0 and str(len(LIST) + 20000) in said[1], f"update takes a list in the form of Google's {said}"):
        return
    kept = (home / "devices/models.zip").read_bytes()
    bad = [devices(home, "update", "--from", str(work / f)) for f in ("short.csv", "other.csv")]
    check(all(b[0] == 1 and b[2] for b in bad) and (home / "devices/models.zip").read_bytes() == kept,
          f"and refuses one far too short or with other columns, keeping the one it had {[b[2] for b in bad]}")

    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        ask = lambda *a, at=home: pool.submit(devices, at, *a)
        find = lambda *a, at=home: ask(*a, "--limit", "0", "--json", at=at)
        found = lambda f: json.loads(f.result()[1])["devices"]
        keys = lambda f: [d["key"] for d in found(f)]
        by = {t: find(*t.split()) for t in ("SM-A165M", "samsung galaxy a16", "grizzly", "lenovo tab k11 gen 2", "NB-1")}
        filters = find("--brand", "samsung", "--form", "tablet", "--sdk", "36", "--abi", "arm64-v8a", "--runnable")
        measured, tvs = find("--data", "measured"), find("--form", "tv")
        pages = [ask("--brand", "google", "--limit", "7", "--offset", str(n), "--json") for n in (0, 7)]
        bare = find("SM-A165M", at=empty)
        show = {k: ask("show", k, "--json") for k in ("SM-A165M", "SM-A165F", "samsung/a16x", "samsung/a16x/SM-A166B", "GRIZZLY",
                                                       "google/grizzly", "xiaomi/ginkgo", "LENOVO/tb336fu", "qti/kalama", "galaxy-a56",
                                                       "samsung/q7q", "samsung/q7q/SM-F966B", "samsung/q7q/SM-F966U", "google/angler", "Redmi/sweet", "Xiaomi/fuxi", "google/shiba",
                                                       "made up/nobodys_one", *SCREENS)}
        bad = {k: ask("show", k) for k in ("sweet", "SAME-1", "samsung/a16/SM-NONE", "samsung/none", "NB-1")}
        bare_show = ask("show", "samsung/a16x", at=empty)
        wrong = {" ".join(a): ask(*a) for a in (("--form", "toaster"), ("--sdk", "x"), ("--brand",), ("--what",))}
        stats, plain = ask("stats", "--json"), {k: ask("show", k) for k in ("Xiaomi/fuxi", "samsung/a16x")}

        check(keys(by["SM-A165M"]) == ["samsung/a16"], f"a device is found by its model code {keys(by['SM-A165M'])}")
        check({"samsung/a16", "samsung/a16x"} <= set(keys(by["samsung galaxy a16"])), "by its maker's and its own name")
        check(keys(by["grizzly"]) == ["google/grizzly"] and "Lenovo/TB336FU" in keys(by["lenovo tab k11 gen 2"]),
              f"and by its code name, or a name in capitals {keys(by['lenovo tab k11 gen 2'])}")
        only = found(by["NB-1"])
        check(len(only) == 1 and only[0]["data"] == "name" and not only[0]["runnable"] and only[0]["reason"] and only[0]["screen"] is None,
              f"one that only Google's list has is found, and is not runnable {only}")
        got = found(filters)
        check(len(got) > 10 and all(d["brand"] == "samsung" and d["form"] == "tablet" and 36 in d["sdks"] and "arm64-v8a" in d["abis"]
                                    and d["runnable"] for d in got), f"the filters hold together ({len(got)} devices)")
        about = json.loads(stats.result()[1])
        check(len(found(measured)) == about["data"]["measured"] and all(d["data"] == "measured" for d in found(measured)),
              f"so does the one by how much is known ({len(found(measured))} measured)")
        got = found(tvs)
        check(len(got) == about["forms"]["tv"] and not any(d["runnable"] for d in got) and all(d["reason"] for d in got),
              f"every TV is there, not runnable, with the reason ({len(got)})")
        one, two = (json.loads(p.result()[1]) for p in pages)
        a, b = ([d["key"] for d in p["devices"]] for p in (one, two))
        check(len(a) == len(b) == 7 and not set(a) & set(b) and one["total"] == two["total"] > 14, f"pages follow each other ({a[-1]}, {b[0]})")
        check(json.loads(bare.result()[1])["models"] is None and not found(bare), "without Google's list, model codes are said to be missing")

        shown = {k: json.loads(f.result()[1]) for k, f in show.items()}
        value = lambda d, k: {f["key"]: f for f in d["fields"]}.get(k, {"value": None})
        model = lambda name: (shown[name]["device"], value(shown[name], "ro.product.model")["value"])
        check(model("SM-A165M") == ("samsung/a16/SM-A165M", "SM-A165M") and model("SM-A165F") == ("samsung/a16", "SM-A165F"),
              f"a model code is a device with that code, and the measured one is the usual one ({model('SM-A165M')}, {model('SM-A165F')})")
        check(value(shown["SM-A165M"], "ro.product.name")["value"] is None and value(shown["SM-A165F"], "ro.product.name")["value"] is not None,
              "what was measured of one model code is not said of another")
        check(model("LENOVO/tb336fu") == ("Lenovo/TB336FU", "TB336FU"), f"the only model code there is is taken, and a key found in any case {model('LENOVO/tb336fu')}")
        check(model("samsung/a16x") == ("samsung/a16x", None) and model("samsung/a16x/SM-A166B")[1] == "SM-A166B",
              f"of several model codes none is taken unless it is chosen ({model('samsung/a16x')})")
        check(model("xiaomi/ginkgo") == ("xiaomi/ginkgo", "Redmi Note 8") and shown["xiaomi/ginkgo"]["models"] == ["Redmi Note 8", "GINKGO"],
              f"a device's own brand goes before its maker's other one ({shown['xiaomi/ginkgo']['models']})")
        fold = {k: shown["samsung/q7q" + k] for k in ("", "/SM-F966B", "/SM-F966U")}
        check([d["runnable"] for d in fold.values()] == [True, True, False] and "SM-F966B" in fold["/SM-F966U"]["reason"]
              and value(fold["/SM-F966U"], "ro.product.model")["value"] == "SM-F966U" and value(fold[""], "ro.product.model")["value"] == "SM-F966B",
              f"a folding device is its preset's model, and another model of it is refused ({fold['/SM-F966U']['reason']})")
        makers = {k: value(shown[k], "ro.product.manufacturer")["value"] for k in ("google/angler", "Redmi/sweet", "samsung/a16x")}
        check(list(makers.values()) == ["Huawei", "Xiaomi", "samsung"], f"the maker is the one that made it, as its Build says it {makers}")
        got = {k: (shown[k]["screen"]["width"], shown[k]["screen"]["height"], shown[k]["screen"]["dpi"]) for k in SCREENS}
        check(got == SCREENS, f"of several screens a launch takes one the device has with its density {got}")
        only = shown["made up/nobodys_one"]
        check(only["key"] == "Made Up/nobodys_one" and not only["runnable"] and only["reason"] and not only["fields"],
              "a device that only Google's list has is shown, with why it cannot run")
        prints = {k: value(d, "ro.build.fingerprint") for k, d in shown.items()}
        check(prints["google/grizzly"]["value"].startswith("google/grizzly/grizzly:17/") and prints["google/grizzly"] == prints["GRIZZLY"]
              and not any(prints[k]["value"] for k in shown if k.lower() not in ("google/grizzly", "grizzly", "galaxy-a56", "google/raven")),
              "only a device measured on Android 17 has a fingerprint")
        check(shown["samsung/a16x"]["android17"] == "reported" and shown["xiaomi/ginkgo"]["android17"] == "assumed",
              "a device never seen on Android 17 is said to be assumed there")
        check(shown["qti/kalama"]["name"] is None and shown["qti/kalama"]["soc"] is None and value(shown["qti/kalama"], "ro.soc.model")["value"] is None,
              "what a record does not say stays empty")
        figure = lambda k: [(value(shown[k], f)["value"], value(shown[k], f).get("basis")) for f in ("hw.battery.mah", "hw.refresh.hz", "hw.inches")]
        got = {k: figure(k) for k in ("Xiaomi/fuxi", "google/shiba", "samsung/a16x", "galaxy-a56")}
        check(got["Xiaomi/fuxi"][:2] == [("4500", "configured"), ("120", "configured")] and got["Xiaomi/fuxi"][2][1] == "assumed"
              and got["google/shiba"][2] == ("6.17", "published") and got["samsung/a16x"][:2] == [("4000", "assumed"), ("60", "assumed")]
              and all(b == "published" for _, b in got["galaxy-a56"]), f"a battery, rate and panel size nobody gives is said to be assumed {got}")
        text = {k: [l for l in f.result()[1].splitlines() if "not a figure of this device" in l] for k, f in plain.items()}
        check([len(t) for t in text.values()] == [1, 3], f"and says so on its line {text}")
        sources = {k: {f["source"] for f in d["fields"]} - {s["key"] if isinstance(s, dict) else s for s in d["sources"]} for k, d in shown.items()}
        check(not any(sources.values()) and all(f["basis"] for d in shown.values() for f in d["fields"]), f"every value has a basis and a source {sources}")

        got = {k: f.result() for k, f in bad.items()}
        check(all(g[0] == 1 and not g[1] and g[2] for g in got.values()) and "Redmi/sweet" in got["sweet"][2] and "ZTE/sweet" in got["sweet"][2]
              and "Redmi/sweet/SAME-1" in got["SAME-1"][2], f"a code of several devices lists them, and an unknown one says so {got}")
        check("several" not in bare_show.result()[1] and bare_show.result()[0] == 0, "a device is shown without Google's list too")
        got = {k: f.result() for k, f in wrong.items()}
        check(all(g[0] == 2 and g[2] for g in got.values()), f"an option it cannot take is refused {[g[2] for g in got.values()]}")


def launches(apk, names):
    spec = importlib.util.spec_from_file_location("check_device_identity", ROOT / "scripts/check-device-identity.py")
    identity = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(identity)

    def launch(name):
        p = subprocess.run([identity.LAUNCHER, "devices", "show", name, "--json"], capture_output=True, text=True, timeout=120)
        if p.returncode:
            return [p.stderr.strip()]
        shown = json.loads(p.stdout)
        if not shown["runnable"]:
            return [shown["reason"]]
        lines = {f["key"]: (f["value"] or "", f["basis"], f["source"]) for f in shown["fields"]}
        lines["screen"] = (f"{shown['screen']['width']}x{shown['screen']['height']}", "", "")
        return identity.check_device(apk, name, lines)

    with concurrent.futures.ThreadPoolExecutor(3) as pool:
        for name, wrong in zip(names, pool.map(launch, names)):
            check(not wrong, f"{name}: Build, SystemProperties, native code, getprop and the figures agree with apksim devices show")
            for w in wrong:
                print("       " + w)


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--apk", help="also launch devices of the catalogue with this APK, the test app")
    a.add_argument("device", nargs="*", help=f"the ones to launch (default: {' '.join(LAUNCHED)})")
    o = a.parse_args()
    if o.device and not o.apk:
        a.error("a device is launched with --apk")
    files()
    with tempfile.TemporaryDirectory(prefix="apksim-devices-") as work:
        command(pathlib.Path(work))
        if o.apk and not o.device:
            # No cache of the app's is made in the background: the folder is gone when this ends.
            mine = {"APKSIM_HOME": os.path.join(work, "home"), "APKSIM_APK_AOT_AUTO": "0"}
            before = {k: os.environ.get(k) for k in mine}
            os.environ.update(mine)
            launches(o.apk, [OTHER_MODEL])
            for k, v in before.items():
                os.environ.pop(k) if v is None else os.environ.update({k: v})
    if o.apk:
        launches(o.apk, o.device or LAUNCHED)
    sys.exit(1 if FAILED else 0)


if __name__ == "__main__":
    main()
