#!/usr/bin/env python3
"""Makes and checks scripts/device-figures.tsv: battery, refresh rate and panel size of the catalogue's devices.

  scripts/device-figures.py fetch DIR    download the sources into DIR (LineageOS device trees, Google's SDK definitions)
  scripts/device-figures.py make DIR     write the list from what is in DIR
  scripts/device-figures.py check [N]    download every file the list cites (or N of them) at its commit, and compare

import-device-catalog.py puts the list into the catalogue. A line is brand, device, key, value, source, repository, commit,
the file the value is in, and the file with the Apache-2.0 notice it is under (the same one, or one beside it: a build
file of the overlay or of the tree). A value whose tree carries no such notice is not taken. What is taken from where,
and which sources were turned down for their licence: docs/internals/device-catalogue.md.
"""
import concurrent.futures
import io
import json
import pathlib
import re
import subprocess
import sys
import tarfile
import urllib.request
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
CATALOG = ROOT / "runtime/src/main/resources/dev/apksim/catalog"
LIST = ROOT / "scripts/device-figures.tsv"
SDK_REPO = "platform/tools/base"
SDK_COMMIT = "cccf1d3ddfff6799912de45ad2e4c54cfffe210c"
SDK_FILE = "sdklib/src/main/resources/com/android/sdklib/devices/nexus.xml"
SDK_NOTICE = "sdklib/NOTICE"
WANTED = re.compile(r"(^|/)(power_profile[^/]*\.xml|config[^/]*\.xml|integers\.xml|[^/]*\.mk|lineage\.dependencies|Android\.bp|"
                    r"AndroidManifest\.xml|NOTICE[^/]*|LICENSE[^/]*)$", re.I)
APACHE = re.compile(rb"Apache License,? Version 2\.0|SPDX-License-Identifier: Apache-2\.0", re.I)
# LineageOS's name for a maker, to the brands Play has its devices under.
BRANDS = {"xiaomi": {"xiaomi", "redmi", "poco"}, "motorola": {"motorola", "lenovo"}, "lge": {"lge", "lg", "google"},
          "asus": {"asus", "google"}, "htc": {"htc", "google"}, "huawei": {"huawei", "honor", "google"},
          "samsung": {"samsung", "google"}, "moto": {"motorola", "google"}, "bq": {"bq"}, "zuk": {"zuk", "lenovo"},
          "10or": {"10or"}, "realme": {"realme", "oppo"}, "oneplus": {"oneplus"}, "wileyfox": {"wileyfox"}}
# Left out by hand: LineageOS's own page of the device gives a battery more than 6% away from its power_profile.xml, which may
# be a file copied from another device. Which of the two is right is not known.
DISPUTED = {"R5", "equuleus", "tulip", "deb", "flo", "caymanslm", "flashlmdd", "mh2lm", "bronco", "messi", "a7xelte", "a7y17lte",
            "mondrianwifi", "mondrianwifiue", "q5q", "b3", "SGP712", "SGP771", "ms013g"}
# Sold with 144 Hz, where the tree sets a lower default.
SLOWER = {"berlna", "NX651J", "NX651J-EEA", "NX659J", "NX659J-EEA"}
RATES = (90, 120, 144, 165)
REFRESH = "config_defaultPeakRefreshRate"
CAPACITY = "battery.capacity"


def fail(message):
    sys.exit("device-figures: " + message)


def get(url, tries=3):
    for n in range(tries):
        try:
            with urllib.request.urlopen(url, timeout=60) as r:
                return r.read()
        except OSError as e:
            error = e
    raise OSError(f"{url}: {error}")


def sdk(path):
    import base64
    return base64.b64decode(get(f"https://android.googlesource.com/{SDK_REPO}/+/{SDK_COMMIT}/{path}?format=TEXT"))


def fetch(folder):
    folder.mkdir(parents=True, exist_ok=True)
    query = """query($after:String){organization(login:"LineageOS"){repositories(first:100,after:$after){
      pageInfo{hasNextPage endCursor} nodes{name defaultBranchRef{target{oid}}}}}}"""
    repos, after = [], None
    while True:
        args = ["gh", "api", "graphql", "-f", "query=" + query] + (["-f", "after=" + after] if after else [])
        page = json.loads(subprocess.run(args, check=True, capture_output=True, text=True).stdout)["data"]["organization"]["repositories"]
        repos += [(r["name"], r["defaultBranchRef"]["target"]["oid"]) for r in page["nodes"]
                  if r["name"].startswith("android_device_") and r["defaultBranchRef"]]
        if not page["pageInfo"]["hasNextPage"]:
            break
        after = page["pageInfo"]["endCursor"]

    def one(repo):
        name, commit = repo
        out = folder / "trees" / name
        if (out / ".done").exists():
            return
        with tarfile.open(fileobj=io.BytesIO(get(f"https://codeload.github.com/LineageOS/{name}/tar.gz/{commit}")), mode="r:gz") as t:
            for m in t:
                path = m.name.partition("/")[2]
                if m.isfile() and m.size < 2_000_000 and WANTED.search(path) and ".." not in path.split("/") and path[0] != "/":
                    (out / path).parent.mkdir(parents=True, exist_ok=True)
                    (out / path).write_bytes(t.extractfile(m).read())
        out.mkdir(parents=True, exist_ok=True)
        (out / ".done").write_text(commit)

    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        list(pool.map(one, repos))
    (folder / "sdklib").mkdir(exist_ok=True)
    (folder / "sdklib/nexus.xml").write_bytes(sdk(SDK_FILE))
    print(f"device-figures: {len(repos)} trees in {folder}")


def battery(data):
    """The capacity a power_profile.xml gives, or None: AOSP's template has 1000, which says nothing."""
    m = re.search(rb'name="battery\.capacity"[^>]*>\s*([0-9.]+)\s*<', re.sub(rb"<!--.*?-->", b"", data, flags=re.S))
    mah = round(float(m.group(1))) if m else 0
    return mah if 1000 < mah <= 20000 else None


def refresh(data):
    """
    The rate a config.xml has the display go up to by default, or None. 60 is a setting a faster panel can have too, and a
    rate no phone has (121, 240) is there to mean "the panel's own": neither says what the panel does.
    """
    m = re.search(rb'name="' + REFRESH.encode() + rb'"[^>]*>\s*([0-9]+)\s*<', re.sub(rb"<!--.*?-->", b"", data, flags=re.S))
    hz = int(m.group(1)) if m else 0
    return hz if hz in RATES else None


def notice(tree, file):
    """The file with the Apache-2.0 notice [file] is under: itself, or the nearest build or resource file, or None."""
    if APACHE.search(file.read_bytes()):
        return file
    folder = file.parent
    while True:
        near = sorted(p for p in folder.rglob("*") if p.is_file() and p.suffix in (".xml", ".bp", ".mk")) \
            if folder != tree else sorted(p for p in folder.iterdir() if p.suffix in (".bp", ".mk"))
        for p in near:
            if APACHE.search(p.read_bytes()):
                return p
        if folder == tree:
            return None
        folder = folder.parent


def value_of(tree, pattern, read):
    """The one value a tree's files give, with its file; None when they give none or disagree (one overlay a version)."""
    found = {}
    for f in sorted(tree.rglob(pattern)):
        v = read(f.read_bytes())
        if v is not None:
            found.setdefault(v, f)
    return next(iter(found.items())) if len(found) == 1 else None


def codes(tree):
    """The code names a tree's build is for, in lower case, as its own files list them."""
    out = set()
    for f in tree.glob("*.mk"):
        for names in re.findall(r"^\s*TARGET_OTA_ASSERT_DEVICE\s*[:?+]?=\s*(\S+)", f.read_text(errors="replace"), re.M):
            out |= {n.lower() for n in names.split(",") if re.fullmatch(r"[A-Za-z0-9_-]+", n)}
    return out


def common(trees, tree):
    """The device trees a tree builds on, nearest first."""
    out, todo = [], [tree]
    while todo:
        f = todo.pop(0) / "lineage.dependencies"
        try:
            names = [d.get("repository", "") for d in json.loads(f.read_text())] if f.is_file() else []
        except ValueError:
            names = []
        for n in names:
            t = trees / n
            if n.startswith("android_device_") and t.is_dir() and t not in out and t != tree:
                out.append(t)
                todo.append(t)
    return out


def catalogue():
    """Play's phones and tablets: (code in lower case) to [(brand, device, manufacturer, name)]."""
    out = {}
    for shard in sorted(CATALOG.glob("[0-9][0-9].tsv")):
        for line in shard.read_text().splitlines():
            f = line.split("\t")
            if f[4] in ("phone", "tablet"):  # apksim runs no other (DeviceCatalog.unusable)
                out.setdefault(f[0].lower(), []).append((f[1], f[0], f[2], f[3]))
    return out


def lineage(folder, play):
    trees = folder / "trees"
    for tree in sorted(trees.glob("android_device_*")):
        maker, _, code = tree.name[len("android_device_"):].partition("_")
        of = [r for c in sorted(codes(tree) | {code.lower()}) for r in play.get(c, [])
              if r[0].lower() in BRANDS.get(maker, {maker}) or r[2].lower() in BRANDS.get(maker, {maker})]
        if not of or not (tree / ".done").exists():
            continue
        # A battery is the one device's: what a family's common tree says is a default. The rate is what Android on the
        # device runs at, which a common tree's overlay sets for each that does not say otherwise.
        for key, pattern, read, where in (("hw.battery.mah", "power_profile*.xml", battery, [tree]),
                                          ("hw.refresh.hz", "*.xml", refresh, [tree] + common(trees, tree))):
            for t in where:
                if key == "hw.refresh.hz" and not any(REFRESH.encode() in f.read_bytes() for f in t.rglob("*.xml")):
                    continue
                found = value_of(t, pattern, read)
                under = found and notice(t, found[1])
                if under:
                    for brand, device, _, _ in of:
                        if device in (DISPUTED if key == "hw.battery.mah" else SLOWER):
                            continue
                        yield (brand, device, key, str(found[0]), "lineageos", "LineageOS/" + t.name, (t / ".done").read_text(),
                               str(found[1].relative_to(t)), str(under.relative_to(t)))
                break  # the nearest tree that says something is the one that counts


def definitions(data, play):
    """Google's own devices as Android Studio's SDK defines them (its nexus.xml), by the name Play has for them too."""
    names = {}
    for rows in play.values():
        for r in rows:
            if r[0] == "google" or r[2].lower() in ("google", "lge", "samsung", "asus", "htc", "motorola", "huawei"):
                names.setdefault(re.sub(r"\W+", " ", r[3]).strip().lower(), []).append(r)
    root = ET.fromstring(data)
    ns = "{" + re.match(r"\{(.*?)\}", root.tag).group(1) + "}"
    for d in root.iter(ns + "device"):
        name = re.sub(r"\W+", " ", re.sub(r"\((\d+)\)", r"\1", d.findtext(ns + "name", ""))).strip().lower()
        inches = d.findtext(f".//{ns}diagonal-length", "")
        # Two displays need Fold.Spec's two sizes: a folding device is run as its preset.
        if "fold" in name or not re.fullmatch(r"\d+(\.\d+)?", inches):
            continue
        of = names.get(name, [])
        if len(of) != 1:
            print(f"device-figures: Google's {d.findtext(ns + 'name')}: {len(of)} in the catalogue", file=sys.stderr)
            continue
        yield (of[0][0], of[0][1], "hw.inches", inches, "androidsdk", SDK_REPO, SDK_COMMIT, SDK_FILE, SDK_NOTICE)


def make(folder):
    play = catalogue()
    rows = sorted(set(lineage(folder, play)) | set(definitions((folder / "sdklib/nexus.xml").read_bytes(), play)))
    keys = [r[:3] for r in rows]
    twice = {k for k in keys if keys.count(k) > 1}
    rows = [r for r in rows if r[:3] not in twice]
    for k in sorted(twice):
        print(f"device-figures: two trees for {k}: left out", file=sys.stderr)
    LIST.write_text("".join("\t".join(r) + "\n" for r in rows))
    for key in sorted({r[2] for r in rows}):
        print(key, sum(r[2] == key for r in rows))


def check(limit):
    rows = [l.split("\t") for l in LIST.read_text().splitlines()]
    if limit:
        rows = rows[::max(1, len(rows) // limit)]
    files = sorted({(r[5], r[6], p) for r in rows for p in r[7:9]})

    def download(f):
        repo, commit, path = f
        return sdk(path) if repo == SDK_REPO else get(f"https://raw.githubusercontent.com/{repo}/{commit}/{urllib.request.quote(path)}")

    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        text = dict(zip(files, pool.map(download, files)))
    wrong = []
    panels = {(d[0], d[1]): d[3] for f in files if f[2] == SDK_FILE for d in definitions(text[f], catalogue())}
    for brand, device, key, value, _, repo, commit, path, under in rows:
        data = text[repo, commit, path]
        got = panels.get((brand, device)) if key == "hw.inches" else {"hw.battery.mah": battery, "hw.refresh.hz": refresh}[key](data)
        if str(got) != value:
            wrong.append(f"{brand}/{device} {key}: {path} of {repo} has {got}, not {value}")
        if not APACHE.search(text[repo, commit, under]):
            wrong.append(f"{brand}/{device} {key}: no Apache-2.0 notice in {under} of {repo}")
    if wrong:
        fail("\n  ".join(["not what the sources say:"] + wrong))
    print(f"device-figures: {len(rows)} values are what {len(files)} files at their commits say, each under an Apache-2.0 notice")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] in ("fetch", "make"):
        {"fetch": fetch, "make": make}[sys.argv[1]](pathlib.Path(sys.argv[2]))
    elif sys.argv[1:2] == ["check"] and len(sys.argv) <= 3:
        check(int(sys.argv[2]) if len(sys.argv) == 3 else 0)
    else:
        print(__doc__, file=sys.stderr)
        sys.exit(2)
