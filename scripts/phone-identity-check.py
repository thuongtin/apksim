#!/usr/bin/env python3
"""Checks the simulated phone identity end to end on a Mac with a state folder of its own.

Runs PhoneIdentityTest (with READ_PHONE_STATE on/off and no SIM), then creates real apksim instances and reads their
phone through PhoneProbeActivity over adb: default profiles of two instances differ, reopening and restoring the
instance folder keep the same profile, an older instance.json without a phone field derives the same values from its
id, explicit --phone values are honoured, --no-sim answers as a phone without a SIM, and bad options exit 2 before an
app starts. Nothing in the user's ~/Library/Application Support/apksim or existing instances is touched; its own
temporary APKSIM_HOME is removed at the end.

Usage: scripts/phone-identity-check.py [--apk APK] [--test-apk TEST.apk] [--keep]
"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import phone_profile

LAUNCHER = str(ROOT / "apksim")
PACKAGE = "dev.apksim.composeapp"
FAILED = []


def check(what, good, more=""):
    print(("ok   " if good else "FAIL ") + what + ("" if good or more == "" else f": {more}"), flush=True)
    if not good:
        FAILED.append(what)


def until(what, seconds=60.0, interval=0.05):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        got = what()
        if got:
            return got
        time.sleep(interval)
    return what()


def packet(cmd, a0, a1, data=b""):
    c = struct.unpack("<I", cmd)[0]
    return struct.pack("<IIIIII", c, a0, a1, len(data), sum(data) & 0xFFFFFFFF, c ^ 0xFFFFFFFF) + data


def adb_shell(port, command, timeout=20):
    """One shell command over the adb protocol straight to the instance, without the machine's adb server."""
    with socket.create_connection(("127.0.0.1", port), timeout=timeout) as s:
        stream = s.makefile("rb")

        def read():
            cmd, a0, a1, size, _, _ = struct.unpack("<IIIIII", stream.read(24))
            return struct.pack("<I", cmd), a0, a1, stream.read(size)

        s.sendall(packet(b"CNXN", 0x01000001, 256 * 1024, b"host::\0"))
        banner = read()[3].decode(errors="replace")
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


def adb_port(row):
    serial = row.get("adbSerial")
    if not serial:
        return None
    if serial.startswith("emulator-"):
        return int(serial.split("-", 1)[1]) + 1
    if serial.startswith("localhost:"):
        return int(serial.split(":", 1)[1])
    return None


def parse_probe(line):
    out = {}
    for part in line.strip().split(";"):
        if "=" in part:
            k, v = part.split("=", 1)
            out[k] = v
    return out


def main():
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--apk", default=str(ROOT / "testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk"))
    a.add_argument("--test-apk", default=str(ROOT / "testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"))
    a.add_argument("--keep", action="store_true", help="keep the temporary state folder")
    o = a.parse_args()
    apk = os.path.abspath(o.apk)
    test_apk = os.path.abspath(o.test_apk)
    for path in (apk, test_apk):
        if not os.path.isfile(path):
            a.error(f"missing APK {path} (build with testapks/composeapp/gradlew :app:assembleDebug :app:assembleDebugAndroidTest)")
    if sys.platform != "darwin" and not os.environ.get("APKSIM_PHONE_CHECK_FORCE"):
        a.error("phone-identity-check launches real Mac app instances; set APKSIM_PHONE_CHECK_FORCE=1 on another system to try")

    work = Path(tempfile.mkdtemp(prefix="apksim-phone-check-"))
    home = work / "home"
    home.mkdir()
    env = {k: v for k, v in os.environ.items() if not k.startswith("APKSIM_")}
    env.update(APKSIM_HOME=str(home), APKSIM_DEVICE_PROFILE="", APKSIM_NO_DEFAULTS="1",
               APKSIM_STANDBY="0", APKSIM_CANVAS_PREVIEW="0")
    test_env = {**env, "APKSIM_HOME": str(work / "test-home")}
    opened = []

    def inst(*args, data=None, timeout=180):
        return subprocess.run([sys.executable, "-B", str(ROOT / "scripts/instance.py"), "--apksim", LAUNCHER, *args],
                              env=env, cwd=str(ROOT), input=data, capture_output=True, text=True, timeout=timeout)

    def launch(args, run_env=None, timeout=300):
        return subprocess.run([LAUNCHER, *args], env=run_env or env, cwd=str(ROOT), capture_output=True, text=True, timeout=timeout)

    def row(iid):
        r = inst("list", "--json", iid)
        if r.returncode:
            return None
        rows = json.loads(r.stdout)
        return rows[0] if rows else None

    def start(iid):
        r = inst("start", iid, "--headless")
        if r.returncode:
            return None, r.stderr
        opened.append(iid)
        got = until(lambda: (lambda x: x if x and x["state"] == "running" and x["adbSerial"] else None)(row(iid)), 90)
        if not got:
            return None, r.stderr + "\n" + json.dumps(row(iid))
        port = adb_port(got)
        # Wait until adb's shell answers (the framework is up after the first frame).
        for _ in range(120):
            try:
                adb_shell(port, "echo ready", timeout=5)
                return got, ""
            except OSError:
                time.sleep(0.1)
        return None, "adb did not answer"

    def stop(iid):
        r = inst("stop", iid, "--wait", "10")
        if iid in opened:
            opened.remove(iid)
        return r

    def new_instance(name, *extra):
        r = inst("create", apk, "--name", name, *extra)
        if r.returncode:
            raise AssertionError(f"create {name}: {r.stderr}")
        iid = r.stdout.strip().splitlines()[-1]
        return iid

    def get_probe(port):
        adb_shell(port, "logcat -c")
        adb_shell(port, f"am start -n {PACKAGE}/.PhoneProbeActivity")
        text = ""
        for _ in range(100):
            text, _ = adb_shell(port, "logcat -d -s PhoneProbe")
            m = re.search(r"PhoneProbe:\s*(.+)$", text, re.M)
            if m:
                return parse_probe(m.group(1))
            time.sleep(0.05)
        raise AssertionError(f"PhoneProbeActivity did not log: {text[-1000:]}")

    def grant(port, permission):
        adb_shell(port, f"pm grant {PACKAGE} {permission}")

    def revoke(port, permission):
        adb_shell(port, f"pm revoke {PACKAGE} {permission}")

    def check_sim_probe(fields, profile, where):
        def luhn(digits):
            total, dbl = 0, False
            for ch in reversed(digits):
                d = ord(ch) - 48
                if dbl:
                    d *= 2
                    if d > 9:
                        d -= 9
                total += d
                dbl = not dbl
            return total % 10 == 0

        check(f"{where}: IMEI/IMEI SV/MEID and device IDs agree", fields["imei"] == profile["imei"]
              and fields["imeiSlot0"] == profile["imei"] and fields["primaryImei"] == profile["imei"]
              and fields["deviceSoftwareVersion"] == profile["imeiSv"]
              and fields["deviceId"] == (profile["meid"] if profile["phoneType"] == "cdma" else profile["imei"])
              and fields["meid"] == (profile["meid"] if profile["phoneType"] == "cdma" else "null"), fields)
        check(f"{where}: subscriber, SIM serial and phone number agree", fields["subscriberId"] == profile["imsi"]
              and fields["simSerialNumber"] == profile["iccid"] and fields["line1Number"] == profile["phoneNumber"]
              and luhn(profile["iccid"]) and profile["iccid"].startswith(phone_profile.iccid_prefix(profile["simCountryIso"])), fields)
        check(f"{where}: SIM and network carrier fields agree", fields["simOperator"] == profile["simOperator"]
              and fields["simOperatorName"] == profile["simOperatorName"] and fields["simCountryIso"] == profile["simCountryIso"]
              and fields["networkOperator"] == profile["networkOperator"]
              and fields["networkOperatorName"] == profile["networkOperatorName"]
              and fields["networkCountryIso"] == profile["networkCountryIso"], fields)
        nt = "20" if profile["networkType"] == "nr" else "13"
        check(f"{where}: SIM state, phone type/count and network type agree", fields["simState"] == "5"
              and fields["phoneType"] == ("2" if profile["phoneType"] == "cdma" else "1")
              and fields["phoneCount"] == "1" and fields["hasIccCard"] == "true"
              and fields["isNetworkRoaming"] == "false" and fields["networkType"] == nt
              and fields["dataNetworkType"] == nt and fields["voiceNetworkType"] == nt, fields)
        check(f"{where}: service state names the same home network", "state=0,voice=0,data=0,roaming=false" in fields["serviceState"]
              and f"operator={profile['networkOperatorName']},{profile['networkOperatorName']},{profile['networkOperator']}" in fields["serviceState"]
              and f"network={nt},{nt}" in fields["serviceState"], fields["serviceState"])
        check(f"{where}: signal and cell info agree", re.search(r"level=\d+,strong=-?\d+,count=1", fields["signal"]) is not None
              and f"count=1,type={'nr' if profile['networkType'] == 'nr' else 'lte'}" in fields["cellInfo"]
              and f"id={profile['simOperator'][:3]},{profile['simOperator'][3:]},{profile['networkOperatorName']}" in fields["cellInfo"]
              and "registered=true" in fields["cellInfo"], (fields["signal"], fields["cellInfo"]))
        check(f"{where}: SubscriptionManager answers one matching subscription", "list=1,max=1,id=1,slot=0" in fields["subscription"]
              and f"iccid={profile['iccid']}" in fields["subscription"]
              and f"carrier={profile['simOperatorName']}" in fields["subscription"]
              and f"display={profile['simOperatorName']}" in fields["subscription"]
              and f"number={profile['phoneNumber']}" in fields["subscription"]
              and f"operator={profile['simOperator'][:3]}-{profile['simOperator'][3:]}" in fields["subscription"]
              and f"iso={profile['simCountryIso']}" in fields["subscription"]
              and fields["subscriptionCount"] == "1" and fields["defaultSub"] == "1" and fields["defaultData"] == "1"
              and fields["defaultSms"] == "1" and fields["defaultVoice"] == "1" and fields["activeData"] == "1"
              and fields["slotOf1"] == "0" and fields["subOfSlot0"] == "1", (fields["subscription"], fields["defaultSub"]))
        check(f"{where}: sticky SIM_STATE_CHANGED and getprop agree", fields["stickySim"] ==
              f"ss=READY,slot=0,sub=1,state=READY,icc=null,phone={profile['simOperatorName']}"
              and fields["prop.gsm.sim.state"] == "READY"
              and fields["prop.gsm.sim.operator.numeric"] == profile["simOperator"]
              and fields["prop.gsm.sim.operator.alpha"] == profile["simOperatorName"]
              and fields["prop.gsm.sim.operator.iso-country"] == profile["simCountryIso"]
              and fields["prop.gsm.operator.numeric"] == profile["networkOperator"]
              and fields["prop.gsm.operator.alpha"] == profile["networkOperatorName"]
              and fields["prop.gsm.operator.iso-country"] == profile["networkCountryIso"]
              and fields["prop.gsm.operator.isroaming"] == "false"
              and fields["prop.gsm.network.type"] == ("NR" if profile["networkType"] == "nr" else "LTE")
              and fields["prop.gsm.current.phone-type"] == ("2" if profile["phoneType"] == "cdma" else "1")
              and fields["prop.persist.radio.multisim.config"] == "none", fields)

    def check_no_permission(fields, profile, where):
        for key in ("imei", "deviceId", "deviceSoftwareVersion", "primaryImei", "subscriberId", "simSerialNumber",
                    "line1Number", "serviceState", "cellInfo", "networkType", "dataNetworkType", "voiceNetworkType",
                    "subscriptionCount"):
            check(f"{where}: {key} refuses without its permission", fields[key] == "EX:SecurityException", fields[key])
        check(f"{where}: unguarded getters still answer", fields["meid"] == "null"
              and fields["simOperator"] == profile["simOperator"]
              and fields["simOperatorName"] == profile["simOperatorName"]
              and fields["simCountryIso"] == profile["simCountryIso"]
              and fields["networkOperator"] == profile["networkOperator"]
              and fields["networkOperatorName"] == profile["networkOperatorName"]
              and fields["networkCountryIso"] == profile["networkCountryIso"]
              and fields["simState"] == "5" and fields["hasIccCard"] == "true"
              and fields["isNetworkRoaming"] == "false", fields)
        check(f"{where}: signal and sticky/getprop work without READ_PHONE_STATE",
              fields["signal"].startswith("level=") and fields["stickySim"].startswith("ss=READY,slot=0,sub=1")
              and fields["prop.gsm.sim.operator.numeric"] == profile["simOperator"]
              and fields["prop.gsm.sim.state"] == "READY", fields)
        check(f"{where}: the subscription list is empty without READ_PHONE_STATE", fields["subscription"] == "list=0", fields["subscription"])

    def check_no_sim_probe(fields, profile, where):
        check(f"{where}: no SIM answers empty/absent and unknown network", fields["simState"] == "1"
              and fields["hasIccCard"] == "false" and fields["simOperator"] == "" and fields["simOperatorName"] == ""
              and fields["simCountryIso"] == "" and fields["networkOperator"] == "" and fields["networkOperatorName"] == ""
              and fields["networkCountryIso"] == "" and fields["subscriberId"] == "null"
              and fields["simSerialNumber"] == "null" and fields["line1Number"] == "null" and fields["meid"] == "null"
              and fields["imei"] == profile["imei"] and fields["deviceId"] == profile["imei"]
              and fields["networkType"] == "0" and fields["dataNetworkType"] == "0" and fields["voiceNetworkType"] == "0",
              fields)
        check(f"{where}: service state is out of service and there is no cell", fields["serviceState"].startswith("state=1,voice=1,data=1,roaming=false")
              and fields["cellInfo"] == "empty" and fields["subscription"] == "list=0"
              and fields["subscriptionCount"] == "0" and fields["defaultSub"] == "-1"
              and fields["defaultData"] == "-1" and fields["defaultSms"] == "-1" and fields["defaultVoice"] == "-1"
              and fields["activeData"] == "-1" and fields["slotOf1"] == "-1" and fields["subOfSlot0"] == "-1",
              fields)
        check(f"{where}: sticky SIM_STATE_CHANGED and getprop say ABSENT", fields["stickySim"] ==
              "ss=ABSENT,slot=0,sub=-1,state=ABSENT,icc=null,phone=Phone"
              and fields["prop.gsm.sim.state"] == "ABSENT" and fields["prop.gsm.sim.operator.numeric"] == ""
              and fields["prop.gsm.operator.numeric"] == "" and fields["prop.gsm.network.type"] == ""
              and fields["prop.gsm.current.phone-type"] == "1" and fields["prop.persist.radio.multisim.config"] == "none",
              fields)

    try:
        # 1. The sample app's instrumentation tests, with a state folder of their own.
        r = launch(["--headless", "--instrument", test_apk, "-e", "class", "dev.apksim.composeapp.PhoneIdentityTest", apk], test_env)
        check("PhoneIdentityTest passes with the default SIM profile", r.returncode == 0 and "OK (" in r.stdout
              and "INSTRUMENTATION_CODE: -1" in r.stdout, r.stdout[-2000:] + r.stderr[-2000:])
        r = launch(["--headless", "--no-sim", "--instrument", test_apk,
                    "-e", "class", "dev.apksim.composeapp.PhoneIdentityTest#noSimLaunchAnswersAsAPhoneWithoutSim",
                    "-e", "noSim", "true", apk], test_env)
        check("PhoneIdentityTest's no-SIM case passes with --no-sim", r.returncode == 0 and "OK (" in r.stdout
              and "INSTRUMENTATION_CODE: -1" in r.stdout, r.stdout[-2000:] + r.stderr[-2000:])

        explicit_explicit = {
            "imei": "353885102021794", "imeiSv": "42", "meid": "A1AABBCCDDEEFF", "phoneType": "gsm",
            "iccid": phone_profile.generate_iccid("phone-check-explicit", "us"), "imsi": "310990151854784", "simOperator": "310990",
            "simOperatorName": "Test Mobile", "simCountryIso": "us", "networkOperator": "310990",
            "networkOperatorName": "Test Mobile", "networkCountryIso": "us", "phoneNumber": "202-555-0199",
            "networkType": "nr",
        }
        explicit = phone_profile.make("ignored-seed", explicit_explicit)
        explicit_args = phone_profile.args(explicit)
        r = launch(["--headless", "--instrument", test_apk,
                    "-e", "class", "dev.apksim.composeapp.PhoneIdentityTest#explicitValuesGivenAtLaunchAreRead",
                    "-e", "expectedImei", explicit["imei"], "-e", "expectedSubscriberId", explicit["imsi"],
                    "-e", "expectedSimOperator", explicit["simOperator"], "-e", "expectedSimOperatorName", explicit["simOperatorName"],
                    "-e", "expectedSimCountryIso", explicit["simCountryIso"], "-e", "expectedPhoneNumber", explicit["phoneNumber"],
                    "-e", "expectedNetworkType", explicit["networkType"], *explicit_args, apk], test_env)
        check("PhoneIdentityTest's explicit --phone case passes", r.returncode == 0 and "OK (" in r.stdout
              and "INSTRUMENTATION_CODE: -1" in r.stdout, r.stdout[-2500:] + r.stderr[-2000:])

        # 2. Bad launch options stop before any app starts.
        for opts, reason in ((["--phone", "imei=123"], "imei must be 15 digits"),
                             (["--phone", "imei=352321127878224"], "valid Luhn check digit"),
                             (["--phone", "bogus=1"], "unknown field 'bogus'"),
                             (["--no-sim", "--phone", "iccid=8944000000000000001"], "cannot be set with no SIM")):
            r = launch(["--headless", *opts, apk], test_env, timeout=60)
            check(f"a bad launch {opts[1]} exits 2 before the app starts", r.returncode == 2
                  and "--phone" in r.stderr and reason in r.stderr, (r.returncode, r.stderr[-500:]))

        # 3. Real instances: generated profiles, permission states, reopen, backup/restore, old instance, explicit, no SIM.
        a = new_instance("phone-a")
        pa = json.loads((home / "instances" / a / "instance.json").read_text())["phone"]
        check("instance A stores a valid complete generated phone profile", phone_profile.validate_saved(pa) == pa and pa["sim"] is True, pa)
        got, err = start(a)
        check("instance A starts headless with adb", got is not None, err)
        if got:
            port = adb_port(got)
            fields = get_probe(port)
            check_no_permission(fields, pa, "instance A without permissions")
            grant(port, "android.permission.READ_PHONE_STATE")
            fields = get_probe(port)
            check("instance A with READ_PHONE_STATE alone refuses line1Number and cell info and redacts the subscription number", fields["imei"] == pa["imei"]
                  and fields["subscriberId"] == pa["imsi"] and fields["line1Number"] == "EX:SecurityException"
                  and fields["cellInfo"] == "EX:SecurityException"
                  and fields["subscriptionCount"] == "1" and "list=1,max=1,id=1,slot=0" in fields["subscription"]
                  and f"iccid={pa['iccid']}" in fields["subscription"] and "number=,operator=" in fields["subscription"], fields)
            grant(port, "android.permission.READ_PHONE_NUMBERS")
            grant(port, "android.permission.ACCESS_FINE_LOCATION")
            full = get_probe(port)
            check_sim_probe(full, pa, "instance A with permissions")
            adb_shell(port, "apksim network offline")
            offline = get_probe(port)
            check("instance A in airplane mode has no service, network type or cell",
                  "state=3,voice=3,data=3" in offline["serviceState"]
                  and offline["networkType"] == "0" and offline["dataNetworkType"] == "0"
                  and offline["voiceNetworkType"] == "0" and offline["cellInfo"] == "empty"
                  and "count=0" in offline["signal"], offline)
            adb_shell(port, "apksim network online")
            check("instance A online again matches before airplane mode", get_probe(port) == full)
            stop(a)
            got, err = start(a)
            check("instance A reopens", got is not None, err)
            if got:
                port = adb_port(got)
                grant(port, "android.permission.READ_PHONE_STATE")
                grant(port, "android.permission.READ_PHONE_NUMBERS")
                grant(port, "android.permission.ACCESS_FINE_LOCATION")
                again = get_probe(port)
                check("reopening an instance keeps every phone answer", again == full, (again, full))
                stop(a)

        # Backup/restore the instance folder around a changed profile.
        backup = work / "backup-a"
        shutil.copytree(home / "instances" / a, backup)
        r = inst("set", a, "--phone", "imei=352321127878225", "--phone", "networkType=lte")
        changed = json.loads((home / "instances" / a / "instance.json").read_text())["phone"]
        check("instance set --phone changes the stored profile", r.returncode == 0 and changed["imei"] == "352321127878225"
              and changed["imsi"] == pa["imsi"], (r.stderr, changed))
        shutil.rmtree(home / "instances" / a)
        shutil.copytree(backup, home / "instances" / a)
        got, err = start(a)
        check("instance A starts after restoring its folder", got is not None, err)
        if got:
            port = adb_port(got)
            grant(port, "android.permission.READ_PHONE_STATE")
            grant(port, "android.permission.READ_PHONE_NUMBERS")
            grant(port, "android.permission.ACCESS_FINE_LOCATION")
            restored = get_probe(port)
            check("restoring the instance folder restores the phone profile", restored == full, restored)
            stop(a)

        b = new_instance("phone-b")
        pb = json.loads((home / "instances" / b / "instance.json").read_text())["phone"]
        check("instance B's generated phone differs from A's", pb["imei"] != pa["imei"] and pb["imsi"] != pa["imsi"]
              and pb["iccid"] != pa["iccid"] and pb["meid"] != pa["meid"], (pa, pb))
        got, err = start(b)
        check("instance B starts", got is not None, err)
        if got:
            port = adb_port(got)
            grant(port, "android.permission.READ_PHONE_STATE")
            fields = get_probe(port)
            check("instance B reads its own IMEI/IMSI and not A's", fields["imei"] == pb["imei"] and fields["imei"] != pa["imei"]
                  and fields["subscriberId"] == pb["imsi"] and fields["subscriberId"] != pa["imsi"], fields)
            stop(b)

        c = new_instance("phone-old")
        expected_c = phone_profile.generate(c)
        path_c = home / "instances" / c / "instance.json"
        m = json.loads(path_c.read_text())
        m.pop("phone")
        path_c.write_text(json.dumps(m, indent=2, sort_keys=True) + "\n")
        before_c = path_c.read_bytes()
        marker = home / "cache/data" / PACKAGE / c
        marker.mkdir(parents=True, exist_ok=True)
        (marker / "kept.txt").write_text("kept")
        got, err = start(c)
        check("an older instance without a phone field starts", got is not None, err)
        if got:
            port = adb_port(got)
            grant(port, "android.permission.READ_PHONE_STATE")
            grant(port, "android.permission.READ_PHONE_NUMBERS")
            fields = get_probe(port)
            check("an older instance derives the same deterministic profile from its id", fields["imei"] == expected_c["imei"]
                  and fields["subscriberId"] == expected_c["imsi"] and fields["simSerialNumber"] == expected_c["iccid"]
                  and fields["simOperator"] == expected_c["simOperator"]
                  and fields["line1Number"] == expected_c["phoneNumber"], (fields, expected_c))
            check("the older instance keeps its data and file unchanged", (marker / "kept.txt").read_text() == "kept"
                  and path_c.read_bytes() == before_c and "phone" not in json.loads(path_c.read_text()), path_c.read_text())
            stop(c)

        d = new_instance("phone-explicit", *explicit_args)
        pd = json.loads((home / "instances" / d / "instance.json").read_text())["phone"]
        check("explicit --phone values are stored as given", pd == explicit, (pd, explicit))
        got, err = start(d)
        check("explicit profile instance starts", got is not None, err)
        if got:
            port = adb_port(got)
            grant(port, "android.permission.READ_PHONE_STATE")
            grant(port, "android.permission.READ_PHONE_NUMBERS")
            grant(port, "android.permission.ACCESS_FINE_LOCATION")
            fields = get_probe(port)
            check_sim_probe(fields, explicit, "explicit profile with 5G NR")
            check("explicit profile uses NR and its given fields", fields["networkType"] == "20"
                  and "type=nr" in fields["cellInfo"] and fields["prop.gsm.network.type"] == "NR"
                  and fields["simOperatorName"] == "Test Mobile" and fields["line1Number"] == "202-555-0199", fields)
            stop(d)

        e = new_instance("phone-nosim", "--no-sim")
        pe = json.loads((home / "instances" / e / "instance.json").read_text())["phone"]
        got, err = start(e)
        check("no-SIM profile instance starts", got is not None and pe["sim"] is False, err)
        if got:
            port = adb_port(got)
            grant(port, "android.permission.READ_PHONE_STATE")
            grant(port, "android.permission.READ_PHONE_NUMBERS")
            grant(port, "android.permission.ACCESS_FINE_LOCATION")
            fields = get_probe(port)
            check_no_sim_probe(fields, pe, "no-SIM instance")
            stop(e)
    finally:
        for iid in list(opened):
            try:
                inst("stop", iid, "--wait", "2", "--force")
            except Exception:
                pass
        if not o.keep:
            shutil.rmtree(work, ignore_errors=True)
    if FAILED:
        print(f"{len(FAILED)} failed", file=sys.stderr)
        sys.exit(1)
    print("ok   simulated phone identity checks passed")


if __name__ == "__main__":
    main()
