#!/usr/bin/env python3
"""Interrupt real instance writes at publication. No app, emulator or SDK needed."""
import json
import os
from pathlib import Path
import runpy
import signal
import subprocess
import sys
import tempfile
import zipfile
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))


def interrupt(action, value):
    import instance

    def before(event, args):
        if event == "os.rename" and Path(args[1]).name == "instance.json":
            os.kill(os.getpid(), signal.SIGKILL)

    sys.addaudithook(before)
    if action == "create":
        instance.create([{"apk": value}], "apksim")
    else:
        instance.edit(value, {"name": "not published"})
    raise AssertionError("did not reach publication")


def check(home):
    os.environ["APKSIM_HOME"] = str(home)
    import instance

    apk = home / "test.apk"
    with zipfile.ZipFile(apk, "w") as z:
        z.writestr("AndroidManifest.xml", runpy.run_path(str(HERE / "instance-check.py"))["manifest"]("p.app"))
    spec = {"apk": str(apk), "name": "before"}
    iid, = instance.create([spec], "apksim")
    folder = instance.folder(iid)
    saved = (folder / "instance.json").read_bytes()
    # Interrupt a batch with a recoverable error, after the first instance reached the listing.
    rename = os.rename
    published = []

    def fail_second(src, dest, *args, **kwargs):
        if Path(dest).parent == instance.root() and Path(src).is_dir():
            if published:
                assert published[0].is_dir()
                raise OSError("second publication failed")
            published.append(Path(dest))
        return rename(src, dest, *args, **kwargs)

    with patch("os.rename", fail_second):
        try:
            instance.create([spec, spec], "apksim")
        except instance.Refused as error:
            assert str(error).startswith("cannot save: second publication failed"), error
        else:
            raise AssertionError("second rename did not fail")
    assert len(published) == 1 and not published[0].exists()
    assert instance.ids() == [iid] and (folder / "instance.json").read_bytes() == saved
    problems = []
    for action, value in [("create", str(apk)), ("edit", iid)]:
        p = subprocess.run([sys.executable, "-B", __file__, action, value], timeout=30)
        assert p.returncode == -signal.SIGKILL, p.returncode
        assert (folder / "instance.json").read_bytes() == saved
        if action == "create" and instance.ids() != [iid]:
            problems.append("interrupted create exposed an incomplete instance")
        if action == "edit":
            instance.edit(iid, {"name": "after"})
            assert instance.load(iid)["name"] == "after"
            if list(folder.glob(".instance.json.*")):
                problems.append("interrupted edit left a temporary file after retry")
    instance.create([spec], "apksim")
    assert not list(instance.root().rglob(".new-*"))
    assert json.loads(saved)["identity"] == instance.load(iid)["identity"]
    if problems:
        sys.exit("; ".join(problems))
    print("instance publication and retry: ok")


if __name__ == "__main__":
    if len(sys.argv) == 3:
        interrupt(*sys.argv[1:])
    else:
        with tempfile.TemporaryDirectory() as tmp:
            check(Path(tmp).resolve())
