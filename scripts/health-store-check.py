#!/usr/bin/env python3
"""python3 scripts/health-store-check.py TEST_APP.apk (Mac, as a user subject to file permissions).

Reopen a private slot across headless launches. A normal quit flushes pending Health Connect changes.
"""
import os
from pathlib import Path
import re
import shlex
import socket
import struct
import subprocess
import sys
import tempfile
import time
import unittest
from contextlib import contextmanager

from fleet import Instance, end

ROOT = Path(__file__).resolve().parents[1]
FIRST = '{"type":"weight","time":"2026-01-01T12:00:00Z","kg":70}'
SECOND = '{"type":"weight","time":"2026-01-02T12:00:00Z","kg":71}'
LIST = "health list weight"


@contextmanager
def launch(home, *options, apk=None):
    log = home / "launch.log"
    env = dict(os.environ, HOME=str(home), APKSIM_HOME=str(home), APKSIM_NO_PIN="1",
               APKSIM_STANDBY="0", APKSIM_APK_AOT="0", APKSIM_CANVAS_PREVIEW="0")
    with log.open("w") as out:
        proc = subprocess.Popen([ROOT / "apksim", "--headless", "--audio", "mute", "--no-defaults", "--no-network",
                                 "--no-autofill", "--control", "auto", *options, apk or APK],
                                env=env, stdout=out, stderr=subprocess.STDOUT)
        app = Instance(0, proc, log)
        try:
            if not app.connect(time.time() + 60):
                raise RuntimeError(log.read_text(errors="replace")[-2000:])
            app.send("settle")
            yield app.send
            error = app.stop()
            if error:
                raise RuntimeError(error)
        finally:
            if app.file:
                app.file.close()
            if app.sock:
                app.sock.close()
            if proc.poll() is None:
                end(proc)


class DeclaredProcess(unittest.TestCase):
    def test_stale_writer(self):
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp).resolve()
            # Only this launch's child commands go through the shim. The runtime and
            # the APK stay unmodified, and no control port is added to normal apps.
            launcher = home / "apksim"
            launcher.write_text("#!/bin/sh\nexec " + shlex.quote(str(ROOT / "apksim")) +
                                ' --audio mute --control auto "$@"\n')
            launcher.chmod(0o700)
            fixture = ROOT / "testapks/process-fixture/process-fixture.apk"
            with launch(home, "--processes", "declared", "--jvm", f"-Dapksim.root={home}", apk=fixture) as parent:
                def wait_for(read):
                    end_at = time.monotonic() + 30
                    while time.monotonic() < end_at:
                        value = read()
                        if value:
                            return value
                        time.sleep(0.05)
                    self.fail("timed out waiting for " + read.__name__)

                def remote_port():
                    text = (home / "launch.log").read_text(errors="replace")
                    match = re.search(r"^\[:remote\] \[apksim\] control port (\d+)", text, re.M)
                    return match and int(match[1])

                store = home / "cache/data/dev.apksim.processes/default.device/health.store"
                self.assertEqual(parent("health add " + FIRST), "ok (1 records)")
                wait_for(store.exists)
                first = store.read_bytes()
                with socket.create_connection(("127.0.0.1", wait_for(remote_port)), timeout=30) as sock, sock.makefile("rw") as stream:
                    def child(command):
                        stream.write(command + "\n")
                        stream.flush()
                        return stream.readline().strip()

                    self.assertEqual(child(LIST), parent(LIST))
                    self.assertTrue(child(LIST).startswith("1 records; "))
                    self.assertEqual(parent("health add " + SECOND), "ok (1 records)")
                    wait_for(lambda: store.read_bytes() != first)
                    saved = store.read_bytes()
                    self.assertTrue(parent(LIST).startswith("2 records; "))
                    self.assertTrue(child(LIST).startswith("1 records; "))
                    third = '{"type":"weight","time":"2026-01-03T12:00:00Z","kg":72}'
                    self.assertEqual(child("health add " + third), "ok (1 records)")
                    self.assertTrue(child(LIST).startswith("2 records; "))
                    # Allow the async writer to run before the parent stops the child.
                    time.sleep(1)
                    self.assertEqual(store.read_bytes(), saved, "secondary process replaced the parent store")
            self.assertEqual(store.read_bytes(), saved, "store changed on quit")


class HealthStore(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.home = Path(temp.name).resolve()
        with launch(cls.home) as send:
            if send("health add " + FIRST) != "ok (1 records)":
                raise AssertionError("could not add the first record")
            cls.first = send(LIST)
        cls.file, = cls.home.glob("cache/data/*/default.device/health.store")
        cls.original = cls.file.read_bytes()

    def setUp(self):
        self.file.write_bytes(self.original)
        self.inode = self.file.stat().st_ino
        self.assertTrue(self.first.startswith("1 records; "), self.first)
        self.check_history(1)

    def check_history(self, count):
        # Store.write: skip the version, framework name and parcels to reach the log.
        data = self.file.read_bytes()
        pos = 6 + struct.unpack_from(">H", data, 4)[0]
        seq, trimmed, records = struct.unpack_from(">qqi", data, pos)
        self.assertEqual((seq, trimmed, records), (count, 0, count))
        pos += 20
        for _ in range(records):
            pos += 9 + struct.unpack_from(">i", data, pos + 5)[0]
        changes, first_seq = struct.unpack_from(">iq", data, pos)
        self.assertEqual((changes, first_seq), (count, 1))
        self.assertIn(self.first.split()[-1].encode(), data[pos:])

    def unchanged(self):
        self.assertEqual(self.file.read_bytes(), self.original)
        self.assertEqual(self.file.stat().st_ino, self.inode)

    def test_empty(self):
        with launch(self.home) as send:
            self.assertEqual(send("health add []"), "ok (0 records)")
        self.unchanged()
        with launch(self.home) as send:
            self.assertEqual(send(LIST), self.first)
            self.assertEqual(send('health add {"records":[]}'), "ok (0 records)")
        self.unchanged()

    def failed_read(self, *options):
        # Deny the file read alone. Its directory still permits atomic replacement.
        self.file.chmod(0)
        try:
            self.assertFalse(os.access(self.file, os.R_OK), "run without elevated privileges")
            with launch(self.home, *options) as send:
                first = send(LIST)
                self.file.chmod(0o600)
                add = send("health add " + SECOND)
        finally:
            self.file.chmod(0o600)
        self.unchanged()
        self.assertIn("could not read health.store", first)
        self.assertIn("could not read health.store", add)
        with launch(self.home) as send:
            self.assertEqual(send(LIST), self.first)
            self.assertEqual(send("health add " + SECOND), "ok (1 records)")
        self.check_history(2)
        with launch(self.home) as send:
            both = send(LIST)
            self.assertIn(self.first.split("; ")[1], both)
            self.assertTrue(both.startswith("2 records; "), both)

    def test_failed_read_then_add(self):
        self.failed_read()

    def test_failed_read_with_seeds(self):
        self.failed_read("--health", SECOND)

    def test_short_log(self):
        # The record has already been decoded when the last change fails to load.
        self.file.write_bytes(self.original[:-1])
        with launch(self.home) as send:
            add = send("health add " + SECOND)
        self.assertEqual(self.file.read_bytes(), self.original[:-1])
        self.assertIn("could not read health.store", add)

    def test_seed_reconciliation(self):
        with launch(self.home, "--health", SECOND) as send:
            both = send(LIST)
            self.assertIn(self.first.split("; ")[1], both)
            self.assertTrue(both.startswith("2 records; ") and both.endswith(" seed"), both)
        self.check_history(2)
        with launch(self.home, "--health", "[]") as send:
            self.assertEqual(send(LIST), self.first)
        with launch(self.home) as send:
            self.assertEqual(send(LIST), self.first)

    def test_incompatible(self):
        # Store.write starts with a version and the framework jar name (writeUTF).
        for header in (struct.pack(">i", -1), self.original[:4] + b"\x00\x03old"):
            with self.subTest(header=header):
                self.file.write_bytes(header)
                with launch(self.home, "--health", SECOND) as send:
                    seeded = send(LIST)
                    self.assertTrue(seeded.startswith("1 records; ") and seeded.endswith(" seed"), seeded)
                with launch(self.home) as send:
                    self.assertEqual(send(LIST), seeded)


if __name__ == "__main__":
    APK = Path(sys.argv.pop(1)).resolve()
    unittest.main(verbosity=2)
