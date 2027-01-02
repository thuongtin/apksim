#!/usr/bin/env python3
"""Interrupt a slot's settings write. The file-size limit is the child's alone, never a full host disk."""
from pathlib import Path
import resource
import signal
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]


def limit():
    signal.signal(signal.SIGXFSZ, signal.SIG_IGN)
    resource.setrlimit(resource.RLIMIT_FSIZE, (256 * 1024, 256 * 1024))


def check(root):
    jdk = Path(subprocess.check_output(["bash", "-ec", 'ROOT="$PWD"; source scripts/jdk.sh; echo "$JDK"'],
                                      cwd=ROOT, text=True).strip()) / "bin"
    jar = ROOT / "work/apksim.jar"
    subprocess.run([jdk / "javac", "-cp", jar, "-d", root, ROOT / "scripts/SlotWriteCheck.java"], check=True)
    slot = root / "probe"
    device = root / "probe.device"
    settings = device / "settings.properties"
    cmd = [jdk / "java", "-cp", f"{root}:{jar}:{ROOT}/work/runtime/lib/*", "dev.apksim.SlotWriteCheck", slot]

    def temps():
        return list(device.glob("settings.properties.*.tmp"))

    subprocess.run([*cmd, "3"], check=True)
    old = settings.read_bytes()
    r = subprocess.run([*cmd, "2000000"], preexec_fn=limit, restore_signals=False, capture_output=True, text=True)
    assert r.returncode == 1 and "File too large" in r.stderr, (r.returncode, r.stderr)
    assert settings.read_bytes() == old
    left = temps()
    keep = device / "settings.properties.mine.tmp"
    keep.write_bytes(b"keep")
    with subprocess.Popen([*cmd, "16000000"]) as writer:
        try:
            until = time.monotonic() + 20
            while not any(p not in left and p != keep and p.stat().st_size for p in temps()):
                assert writer.poll() is None and time.monotonic() < until, "missed the write"
                time.sleep(0.001)
            writer.kill()
            assert writer.wait() == -signal.SIGKILL
        finally:
            if writer.poll() is None:
                writer.kill()
    assert settings.read_bytes() == old
    subprocess.run([*cmd, "5"], check=True)
    assert "key=aaaaa" in settings.read_text() and keep.read_bytes() == b"keep"
    assert not left and temps() == [keep], (left, temps())
    subprocess.run([*cmd, "permissions"], check=True)
    identity = [device / (name + ".123-abcd.tmp") for name in ("android-id.properties", "boot.properties", "component-states")]
    for p in identity:
        p.write_bytes(b"partial")
    subprocess.run([*cmd, "lock"], check=True)
    assert not [p for p in identity if p.exists()], identity
    subprocess.run([*cmd, "sync"], check=True)
    for mode in ("child", "child-blocked"):
        subprocess.run([*cmd, mode], check=True)
    # A slot must not sweep the target of a link, even if it looks like interrupted metadata.
    outside = root / "outside"
    outside.mkdir()
    marker = outside / "settings.properties.123-abcd.tmp"
    marker.write_text("keep")
    (root / "linked.device").symlink_to(outside, target_is_directory=True)
    subprocess.run([*cmd[:-1], root / "linked", "lock"], check=True)
    assert marker.read_text() == "keep"
    print("slot write failure, kill and retry: ok")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        check(Path(tmp))
