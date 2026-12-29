#!/usr/bin/env python3
"""Exercise signed ART instrumentation installs. Uses disposable keys and an isolated local adb server."""
import argparse
import os
from pathlib import Path
import re
import socket
import subprocess
import sys
import tempfile
import time

import art_jdk


def run(*cmd, timeout=35, ok=True):
    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout, text=True)
    if ok and proc.returncode:
        raise RuntimeError(f"{cmd[0]} failed ({proc.returncode}) {proc.stdout[-800:]}")
    return proc.stdout


def fixtures(folder, signer):
    source = Path("testapks/manifest-fixture")
    app = source / "manifest-fixture.apk"
    test = source / "manifest-fixture-test.apk"
    for key in ("one", "two"):
        store = folder / (key + ".jks")
        run(art_jdk.tool("keytool"), "-genkeypair", "-alias", "test", "-keystore", store, "-storepass", "fixture",
            "-keypass", "fixture", "-keyalg", "RSA", "-validity", "3", "-dname", "CN=fixture")
        for apk in ([app, test] if key == "one" else [test]):
            run(art_jdk.tool("java"), "-jar", signer, "sign", "--ks", store, "--ks-pass", "pass:fixture",
                "--out", folder / (key + apk.name), apk)
    return folder / ("one" + app.name), folder / ("one" + test.name), folder / ("two" + test.name), test


def passed_environment(adb, apks, folder):
    """What --env passes reaches a test run over adb too, which has an engine of its own."""
    app = apks / "debug/app-debug.apk"
    test = apks / "androidTest/debug/app-debug-androidTest.apk"
    with socket.socket() as reserved:
        reserved.bind(("127.0.0.1", 0))
        port = reserved.getsockname()[1]
    server = (adb, "-P", str(port))
    log = folder / "env.log"
    command = ["./apksim", "--engine", "art", "--headless", "--no-network", "--adb", "auto", "--timeout", "110",
               "--env", "CHECK_TYPED=passed = CHECK_TYPED", app]
    with log.open("wb") as stream:
        sim = subprocess.Popen(command, stdout=stream, stderr=subprocess.STDOUT,
                               env=os.environ | {"CHECK_CANARY": "kept in the shell", "APKSIM_NO_DEFAULTS": "1"})
    try:
        deadline = time.monotonic() + 40
        while True:
            messages = log.read_text(errors="replace")
            device = re.search(r"adb device on localhost:(\d+)", messages)
            if device and "first-frame" in messages:
                break
            if sim.poll() is not None or time.monotonic() > deadline:
                raise RuntimeError(messages[-1200:])
            time.sleep(0.05)
        target = "127.0.0.1:" + device[1]
        run(*server, "connect", target)
        client = (*server, "-s", target)
        shell = (*client, "shell")
        reply = run(*client, "install", "-t", test, timeout=90)
        if "Success" not in reply:
            raise AssertionError(reply)
        component = re.search(r"instrumentation:(\S+)", run(*shell, "pm", "list", "instrumentation"))[1]
        method = "dev.apksim.composeapp.OsEnvTest#whatTheLaunchPassesReachesTheAppAndNothingElse"
        output = run(*shell, "am", "instrument", "-w", "-r", "-e", "class", method, "-e", "envPassed", "CHECK_TYPED",
                     "-e", "envCanary", "CHECK_CANARY", component, timeout=100)
        # A skipped test also says OK (1 test): status -3 or -4 means it checked nothing.
        if "OK (1 test)" not in output or re.search(r"INSTRUMENTATION_STATUS_CODE: -[34]", output):
            raise AssertionError(output[-1500:])
        run(*shell, "apksim", "quit")
        if sim.wait(10) != 0:
            raise AssertionError(log.read_text(errors="replace")[-500:])
        print("--env reached an instrumentation run over adb")
    finally:
        if sim.poll() is None:
            sim.kill()
            sim.wait(5)
        run(*server, "kill-server", ok=False)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, help="run this jar without the launcher and its Mac sandbox")
    parser.add_argument("--compose-apks", type=Path,
                        help="the sample's outputs/apk folder: also check that --env reaches a test run over adb")
    args = parser.parse_args()
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk or not Path(sdk).is_absolute():
        parser.error("set ANDROID_HOME to the SDK's absolute path")
    sdk = Path(sdk)
    signer = sorted(sdk.glob("build-tools/*/lib/apksigner.jar"))[-1]
    adb = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    with tempfile.TemporaryDirectory(dir="work", prefix="adb tests ") as tmp:
        folder = Path(tmp)
        app, tests, other, unsigned = fixtures(folder, signer)
        log = folder / "log"
        with socket.socket() as reserved:
            reserved.bind(("127.0.0.1", 0))
            port = reserved.getsockname()[1]
        os.environ["ADB_MDNS"] = "0"
        server = (adb, "-P", str(port))
        # On a Mac through the launcher: the installed package, the verifier and the test JVM must work in its sandbox.
        launcher = (["./apksim", "--no-defaults", "--engine", "art"] if sys.platform == "darwin" and not args.jar else
                    [art_jdk.tool("java"), "@art/jvm.options", "-jar", args.jar or "work/art.jar"])
        command = [*launcher, "--headless", "--no-network",
                   "--adb", "auto", "--timeout", "110", "--activity", ".LowLauncher", app]
        with log.open("wb") as stream:
            sim = subprocess.Popen(command, stdout=stream, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 25
            while True:
                messages = log.read_text(errors="replace")
                device = re.search(r"adb device on localhost:(\d+)", messages)
                if device and "first-frame" in messages:
                    break
                if sim.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError(messages[-1200:])
                time.sleep(0.05)
            target = "127.0.0.1:" + device[1]
            run(*server, "connect", target)
            client = (*server, "-s", target)
            shell = (*client, "shell")
            component = "dev.apksim.manifestfixture.test/androidx.test.runner.AndroidJUnitRunner"
            for bad in [unsigned, other, app]:
                reply = run(*client, "install", "-t", bad, ok=False)
                if "Success" in reply or run(*shell, "pm", "list", "instrumentation").strip():
                    raise AssertionError(reply)
            reply = run(*client, "install", "-t", tests)
            if "Success" not in reply or component not in run(*shell, "pm", "list", "instrumentation"):
                raise AssertionError(reply)
            # Failed replacements must leave the original test package and runner intact.
            for bad in [other, app]:
                reply = run(*client, "install", "-r", "-t", bad, ok=False)
                if "Success" in reply or component not in run(*shell, "pm", "list", "instrumentation"):
                    raise AssertionError(reply)
            for command in [("am", "instrument", "-w", "wrong/Runner"),
                            ("am", "instrument", "-w", "--bad", component),
                            ("pm", "install", "-g", "/sdcard/not-installed.apk")]:
                if "error:" not in run(*shell, *command, ok=False):
                    raise AssertionError(command)
            method = "dev.apksim.manifestfixture.InstallFactsTest#theApplicationNamesItsProcess"
            output = run(*shell, "am", "instrument", "-w", "-r", "-e", "class", method, component)
            if "OK (1 test)" not in output or "INSTRUMENTATION_CODE: -1" not in output or "INSTRUMENTATION_STATUS_CODE: 0" not in output:
                raise AssertionError(output[-1200:])
            broken = run(*shell, "am", "instrument", "-w", "-r", "-e", "class", method,
                         "-e", "listener", "no.such.Listener", component, ok=False)
            if ("OK (" in broken or "INSTRUMENTATION_CODE: -1" in broken or "INSTRUMENTATION_CODE: 0" not in broken
                    or "runner or listener failure" not in broken or "error:" not in broken):
                raise AssertionError(broken[-1200:])
            if "LowLauncher" not in run(*shell, "apksim", "activity"):
                raise AssertionError("live app changed")
            run(*shell, "pm", "uninstall", component.split("/")[0])
            if run(*shell, "pm", "list", "instrumentation").strip():
                raise AssertionError("uninstall failed")
            run(*shell, "apksim", "quit")
            if sim.wait(10) != 0:
                raise AssertionError(log.read_text(errors="replace")[-500:])
            print("Signed adb install, three refusals, isolated instrumentation, live activity and uninstall passed")
        finally:
            if sim.poll() is None:
                sim.kill()
                sim.wait(5)
            run(*server, "kill-server", ok=False)
        if args.compose_apks:
            passed_environment(adb, args.compose_apks, folder)


if __name__ == "__main__":
    main()
