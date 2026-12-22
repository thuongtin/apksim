#!/usr/bin/env python3
"""Makes the device catalogue (runtime/src/main/resources/dev/apksim/catalog) from its two published sources and a list.

  scripts/import-device-catalog.py [--from DIR] [--check]

Both are pinned by commit and by the SHA-256 of what is read, so a run gives the same files each time. Without --from
they are downloaded (about 12 MB, plus a clone of execubench); DIR holds checkouts named playcatalog and execubench.
--check compares with the files in the repository and writes nothing. The list is scripts/device-figures.tsv, batteries,
refresh rates and panel sizes, each with the file it is from: device-figures.py makes and checks it.

What each file and column is, and which value a launch takes: docs/internals/device-catalogue.md.
Only the properties in PROPERTIES are read from a probe: serial numbers, SIM and boot digests are one phone's own.
"""
import argparse
import collections
import hashlib
import json
import pathlib
import re
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "runtime/src/main/resources/dev/apksim/catalog"
SHARDS = 16
FIGURES = ROOT / "scripts/device-figures.tsv"

PLAY_REPO = "hossain-khan/android-device-catalog-parser"
PLAY_COMMIT = "96a2912f564bd6fbfc8b62a2c94e82b5b101989a"
PLAY_FILE = "catalog-data/android-devices-catalog-unfiltered.min.json"
PLAY_SHA = "c98f0ede37cd178dfe0ef16fe896a0374d088fdbaa16658d4f63137d4e351b13"
PLAY_DATE = "2026-12-12"
PROBE_REPO = "ExperimentalMachines/execubench"
PROBE_COMMIT = "fffa8ee723ff95c053ed0cd41dcad29288c1af5e"
PROBE_DATE = "2026-10-04"
PROBE_SHA = "717fdb8138d5e517effea273b01f9c1232fcab38ea5dd789c1e833a382ae121a"  # over the names and bytes of the probe files read

FORMS = {"Phone": "phone", "Tablet": "tablet", "TV": "tv", "Wearable": "watch", "Android Automotive": "car",
         "Desktop": "desktop", "Google Play Games on PC": "pc", "Unknown": "unknown"}

# What a probe says of the model, whichever Android it ran.
PROPERTIES = ["ro.product.brand", "ro.product.manufacturer", "ro.product.model", "ro.product.name", "ro.product.device",
              "ro.product.board", "ro.hardware", "ro.board.platform", "ro.soc.manufacturer", "ro.soc.model",
              "ro.product.first_api_level", "ro.build.type", "ro.build.tags", "dalvik.vm.heapstartsize",
              "dalvik.vm.heapgrowthlimit", "dalvik.vm.heapsize", "dalvik.vm.heapmaxfree"]
# What it says of the build: only of a device that ran the Android version apksim runs, whose build this then is.
BUILD = ["ro.build.id", "ro.build.display.id", "ro.build.version.incremental", "ro.build.version.security_patch",
         "ro.build.fingerprint", "ro.build.date.utc", "ro.build.user", "ro.build.host", "ro.bootloader"]
RELEASE = "17"
PROBE_FILES = ["getprop.txt", "cpuinfo.txt", "cpufreq_policies.txt", "meminfo.txt", "uname.txt"]


def fail(message):
    sys.exit("import-device-catalog: " + message)


def source(args, work, name, repo, commit):
    if args.source:
        path = pathlib.Path(args.source) / name
        if not path.is_dir():
            fail(f"no {path}")
        return path
    path = work / name
    subprocess.run(["git", "init", "-q", str(path)], check=True)
    git = ["git", "-C", str(path)]
    subprocess.run(git + ["fetch", "-q", "--depth", "1", f"https://github.com/{repo}", commit], check=True)
    subprocess.run(git + ["checkout", "-q", "FETCH_HEAD"], check=True)
    return path


def catalogue(path):
    data = (path / PLAY_FILE).read_bytes()
    if hashlib.sha256(data).hexdigest() != PLAY_SHA:
        fail(f"{PLAY_FILE} is not the pinned one")
    return json.loads(data)


def probe(folder):
    """One probe's facts, or None when one of its files is missing or empty."""
    text = {f: (folder / f).read_text(errors="replace") if (folder / f).is_file() else "" for f in PROBE_FILES}
    props = dict(re.findall(r"^\[([^\]]+)\]: \[([^\]]*)\]", text["getprop.txt"], re.M))
    memory = re.search(r"^MemTotal:\s+(\d+) kB", text["meminfo.txt"], re.M)
    if not props.get("ro.product.brand") or not props.get("ro.product.device") or not memory:
        return None
    facts = {k: props[k] for k in PROPERTIES if props.get(k)}
    facts["hw.android"] = props.get("ro.build.version.release", "")
    if facts["hw.android"] == RELEASE:
        facts.update({k: props[k] for k in BUILD if props.get(k)})
        kernel = re.match(r"Linux \S+ (\S+) ", text["uname.txt"])
        if kernel:
            facts["hw.kernel"] = kernel.group(1)
    facts["hw.mem.kb"] = memory.group(1)
    if props.get("ro.sf.lcd_density", "").isdigit():
        facts["hw.dpi"] = props["ro.sf.lcd_density"]
    cpus = processors(text["cpuinfo.txt"], text["cpufreq_policies.txt"])
    if cpus:
        facts["hw.cpus"] = cpus
    for k, v in facts.items():
        if re.search(r"[|\t\n]", v):
            fail(f"{folder}: {k} has a separator in it: {v!r}")
    return facts


def processors(cpuinfo, policies):
    """DeviceProfile's hw.cpus, count:implementer:part:variant:revision:minKHz:maxKHz per run of processors alike."""
    clock = {}
    for block in re.split(r"^== ", policies, flags=re.M)[1:]:
        of = dict(re.findall(r"^(\w+)=(.*)$", block, re.M))
        for n in of.get("affected_cpus", "").split():
            clock[int(n)] = (of.get("cpuinfo_min_freq", ""), of.get("cpuinfo_max_freq", ""))
    out = []
    for block in re.split(r"\n\s*\n", cpuinfo):
        of = dict(re.findall(r"^([^\t:]+?)\s*: ?(.*)$", block, re.M))
        if "processor" not in of or "CPU part" not in of:
            continue
        low, high = clock.get(int(of["processor"]), ("", ""))
        what = ":".join([of["CPU implementer"], of["CPU part"], of["CPU variant"], of["CPU revision"],
                         low if low.isdigit() else "0", high if high.isdigit() else "0"])
        if out and out[-1][1] == what:
            out[-1][0] += 1
        else:
            out.append([1, what])
    return ",".join(f"{n}:{what}" for n, what in out)


def probes(path):
    """The newest whole probe of each brand and device."""
    digest = hashlib.sha256()
    found = {}
    base = path / "data/devices/probe"
    folders = sorted(p.parent for p in base.glob("*/*/artifacts/probe/getprop.txt"))
    for folder in folders:
        for f in PROBE_FILES:
            if (folder / f).is_file():
                digest.update(f"{(folder / f).relative_to(base)}\n".encode())
                digest.update((folder / f).read_bytes())
        facts = probe(folder)
        if facts is None:
            continue
        key = (facts["ro.product.brand"], facts["ro.product.device"])
        before = found.get(key)
        # A device probed on Android 17 and on another version is the Android 17 one; else the later run.
        if before is None or facts["hw.android"] == RELEASE or before["hw.android"] != RELEASE:
            found[key] = facts
    if digest.hexdigest() != PROBE_SHA:
        fail(f"the probe files are not the pinned ones: {digest.hexdigest()}")
    return found, len(folders)


def known(v):
    v = " ".join(str(v or "").split())
    return "" if v in ("Unknown", "unknown") else v


def groups(records, measured):
    """What measured devices agree on, for the ones that are like them and were not measured."""
    lines = []

    def agree(kind, name, members, key, least):
        values = {m.get(key, "") for m in members}
        if len(members) >= least and len(values) == 1 and "" not in values:
            lines.append((kind, name, key, values.pop(), str(len(members))))

    of_soc, of_brand = collections.defaultdict(list), collections.defaultdict(list)
    for key, facts in measured.items():
        soc = known(records[key]["processorName"])
        if soc:
            of_soc[soc].append(facts)
        of_brand[key[0]].append(facts)
    for soc, members in sorted(of_soc.items()):
        # The catalogue gives some processors a wrong name ("Google Tensor G4" for the Pixel 11's): the name says
        # nothing when devices that have it do not have the same chip.
        if len({m.get("ro.soc.model", "") for m in members}) != 1:
            continue
        for key in ("ro.soc.manufacturer", "ro.soc.model", "hw.cpus"):
            agree("soc", soc, members, key, 1)
        for key in ("ro.hardware", "ro.board.platform"):  # may be the device's own name: two must share it
            agree("soc", soc, members, key, 2)
    for brand, members in sorted(of_brand.items()):
        agree("brand", brand, members, "ro.product.manufacturer", 1)
        for key in ("dalvik.vm.heapstartsize", "dalvik.vm.heapgrowthlimit", "dalvik.vm.heapsize", "dalvik.vm.heapmaxfree"):
            agree("brand", brand, members, key, 2)
    for key in ("ro.build.type", "ro.build.tags"):
        agree("all", "", list(measured.values()), key, 50)
    return lines


def figures(records):
    """The list's values by device, KEY=VALUE@SOURCE, and what about.tsv says of the list."""
    out = collections.defaultdict(list)
    lines = [line.split("\t") for line in FIGURES.read_text().splitlines()]
    for brand, device, key, value, source, *_ in lines:
        if (brand, device) not in records:
            fail(f"{FIGURES.name} has {brand}/{device}, which the catalogue does not")
        out[brand, device].append(f"{key}={value}@{source}")
    count = collections.Counter(f[2] for f in lines)
    return out, [("figures.lineageos", "https://github.com/LineageOS (android_device_*, the commit of each value in scripts/device-figures.tsv)"),
                 ("figures.androidsdk", "https://android.googlesource.com/platform/tools/base (sdklib)"), ("figures.licence", "Apache-2.0"),
                 ("figures.battery", count["hw.battery.mah"]), ("figures.refresh", count["hw.refresh.hz"]), ("figures.inches", count["hw.inches"])]


def build(play, bench):
    records = {}
    for r in catalogue(play):
        key = (r["brand"], r["device"])
        if key in records:
            fail(f"two records of {key}")
        if not all(re.fullmatch(r"[A-Za-z0-9_-]+", k) for k in key):
            fail(f"a key with another character: {key}")
        records[key] = r
    measured, count = probes(bench)
    for key in measured:
        if key not in records:
            fail(f"a probe of {key}, which the catalogue does not have")
    listed, about = figures(records)
    shards = [[] for _ in range(SHARDS)]
    for (brand, device), r in records.items():
        facts = measured.get((brand, device), {})
        ram = re.fullmatch(r"(\d+)(?:-(\d+))?MB", r["ram"] or "")
        row = [device, brand, known(r["manufacturer"]), known(r["modelName"]), FORMS[r["formFactor"]],
               "-".join(x for x in ram.groups() if x) if ram else "", known(r["processorName"]), known(r["gpu"]),
               ",".join(r["screenSizes"]), ",".join(map(str, r["screenDensities"])), ",".join(r["abis"]),
               ",".join(map(str, r["sdkVersions"])), ",".join(r["openGlEsVersions"]),
               "|".join(f"{k}={v}" for k, v in sorted(facts.items())), "|".join(sorted(listed[brand, device]))]
        if any("\t" in c or "\n" in c for c in row):
            fail(f"a separator in {row}")
        # The same sum in DeviceCatalog.shard.
        shards[sum(device.lower().encode()) % SHARDS].append(row)
    files = {}
    for i, rows in enumerate(shards):
        rows.sort(key=lambda r: (r[0].lower().encode(), r[1].lower().encode(), r[0], r[1]))
        files[f"{i:02d}.tsv"] = "".join("\t".join(r) + "\n" for r in rows)
    files["groups.tsv"] = "".join("\t".join(g) + "\n" for g in groups(records, measured))
    files["about.tsv"] = "".join(f"{k}\t{v}\n" for k, v in [
        ("catalogue.date", PLAY_DATE), ("catalogue.source", f"https://github.com/{PLAY_REPO}"),
        ("catalogue.commit", PLAY_COMMIT), ("catalogue.sha256", PLAY_SHA), ("catalogue.licence", "Apache-2.0"),
        ("catalogue.records", len(records)),
        ("measured.date", PROBE_DATE), ("measured.source", f"https://github.com/{PROBE_REPO}"),
        ("measured.commit", PROBE_COMMIT), ("measured.sha256", PROBE_SHA), ("measured.licence", "Apache-2.0"),
        ("measured.probes", count), ("measured.devices", len(measured)),
        ("measured.android17", sum(f["hw.android"] == RELEASE for f in measured.values()))] + about)
    return files


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--from", dest="source", metavar="DIR", help="checkouts of both sources, instead of downloading them")
    p.add_argument("--check", action="store_true", help="compare with the files in the repository, write nothing")
    args = p.parse_args()
    with tempfile.TemporaryDirectory() as work:
        work = pathlib.Path(work)
        files = build(source(args, work, "playcatalog", PLAY_REPO, PLAY_COMMIT),
                      source(args, work, "execubench", PROBE_REPO, PROBE_COMMIT))
    if args.check:
        differ = [n for n, text in files.items() if not (OUT / n).is_file() or (OUT / n).read_text() != text]
        extra = sorted({f.name for f in OUT.glob("*")} - set(files))
        if differ or extra:
            fail(f"not what the sources give: {', '.join(differ + extra)}")
        print(f"import-device-catalog: {len(files)} files are what the sources give")
        return
    OUT.mkdir(parents=True, exist_ok=True)
    for name, text in files.items():
        (OUT / name).write_text(text)
    print(files["about.tsv"], end="")


if __name__ == "__main__":
    main()
