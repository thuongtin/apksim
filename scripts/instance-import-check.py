#!/usr/bin/env python3
"""By hand on a Mac: an app's data is brought into an instance, backed up and restored, with a real app and launcher.

  instance-import-check.py [DIR]    DIR: what testapks/data-fixture/build.sh made; built when not given

The app keeps a word in SharedPreferences, SQLite and behind an AndroidKeyStore key. It runs in a state folder of its own
as a plain launch does, then `apksim instance import` copies that into a second state folder, where the instance has to
read the same words on the same phone. All folders are temporary and nothing is read from ~/Library/Application Support.
"""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "dev.apksim.datafixture"
FAILED = []


def check(what, good, more=""):
    print(("ok   " if good else "FAIL ") + what + ("" if good else f": {more}"), flush=True)
    if not good:
        FAILED.append(what)


def report(slot, since):
    """What the app said in the start that began at `since`."""
    file = slot / "files/report.json"
    for _ in range(600):
        if file.exists() and file.stat().st_mtime >= since:
            return json.loads(file.read_text())
        time.sleep(0.1)
    return {"error": "the app said nothing for a minute"}


def every(top):
    return {str(p.relative_to(top)): (s.st_ino, s.st_mode, s.st_size, s.st_mtime_ns, s.st_ctime_ns) for p in top.rglob("*") for s in [p.lstat()]}


def main():
    with tempfile.TemporaryDirectory(prefix="import-check-", dir=os.environ.get("APKSIM_CHECK_DIR")) as tmp:
        tmp = Path(os.path.realpath(tmp))
        built = Path(sys.argv[1]) if len(sys.argv) > 1 else tmp / "built"
        if len(sys.argv) < 2:
            built.mkdir()
            subprocess.run([ROOT / "testapks/data-fixture/build.sh", built], check=True, stdout=subprocess.DEVNULL)
        apk = str(built / "data-fixture.apk")
        clean = {k: v for k, v in os.environ.items() if not k.startswith("APKSIM_")}
        clean.update(APKSIM_STANDBY="0", APKSIM_NO_DEFAULTS="1", APKSIM_DEVICE_PROFILE="")
        source, state = tmp / "alone", tmp / "saved"
        source.mkdir()
        state.mkdir()
        alone, saved = {**clean, "APKSIM_HOME": str(source)}, {**clean, "APKSIM_HOME": str(state)}

        def instance(*args, code=0):
            r = subprocess.run([ROOT / "apksim", "instance", *args], env=saved, capture_output=True, text=True, timeout=300)
            if code is not None and r.returncode != code:
                raise SystemExit(f"apksim instance {args[0]} answered {r.returncode}: {r.stderr}")
            return r

        def plain():
            """One plain launch in the source folder, as from a terminal: its report."""
            since = time.time()
            with open(tmp / "alone.log", "a") as log:
                p = subprocess.Popen([ROOT / "apksim", "--headless", "--control", "0", apk], env=alone, stdout=log, stderr=log)
            try:
                said = report(source / f"cache/data/{PACKAGE}/default", since)
                busy = instance("import", str(source), "--apk", apk, code=None)
                check("import refuses while the app is open", busy.returncode == 1 and "is open there" in busy.stderr, busy.stderr)
            finally:
                p.terminate()
                p.wait(timeout=60)
            return said

        first = plain()
        again = plain()
        words = [again.get(k) for k in ("prefs", "sqlite", "keystore")]
        check("the app reads its word in all three places", first.get("first") is True and again.get("first") is False
              and len(set(words)) == 1 and words[0] == first["prefs"], (first, again))
        before = every(source)
        r = instance("import", str(source), "--apk", apk, "--name", "brought", "--json")
        row = json.loads(r.stdout)
        iid, slot = row["id"], Path(row["data"])
        print("     " + r.stderr.strip())
        check("the source is as it was", every(source) == before)

        def opened(iid):
            since = time.time()
            instance("start", iid, "--headless")
            said = report(slot, since)
            instance("stop", iid)
            return said

        mine = opened(iid)
        check("the instance reads the same words on the same phone", mine == again, {k: (again.get(k), mine.get(k)) for k in {**again, **mine} if again.get(k) != mine.get(k)})
        instance("backup", iid)
        for lost in ("shared_prefs/session.xml", "databases/session.db"):
            (slot / lost).unlink()
        check("without its files it does not", opened(iid) != again)
        instance("restore", iid, "--yes")
        mine = opened(iid)
        check("after a restore it does again", mine == again, mine)
        other = tmp / "same" / "copy.apk"
        other.parent.mkdir()
        other.write_bytes(Path(apk).read_bytes())
        instance("set", iid, "--apk", str(other))
        mine = opened(iid)
        check("and with its APK given again", mine == again, mine)
        instance("delete", iid, "--yes")
        check("and the source is still as it was", every(source) == before)
    print(f"{len(FAILED)} failed" if FAILED else "instance import: ok")
    return bool(FAILED)


if __name__ == "__main__":
    sys.exit(main())
