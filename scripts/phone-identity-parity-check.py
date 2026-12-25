#!/usr/bin/env python3
"""Checks that PhoneProfile.java and scripts/phone_profile.py agree on values for many seeds (CI quick check).

The runtime's PhoneProfile.java is compiled on its own with tiny stubs for the two runtime classes it names, then
given a batch of seeds and explicit options. Each line of output is compared with scripts/phone_profile.py: both sides
must accept the same inputs, produce the same profile fields, validate generated profiles, and give generated ICCIDs a
valid Luhn digit and the carrier country's E.164 calling code.
"""
import base64
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import phone_profile

FIELDS = phone_profile.KEYS

HARNESS = r'''package dev.apksim;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;

public final class PhoneIdentityParity {
  private static final String[] FIELDS = {"sim", "imei", "imeiSv", "meid", "phoneType", "iccid", "imsi",
      "simOperator", "simOperatorName", "simCountryIso", "networkOperator", "networkOperatorName",
      "networkCountryIso", "phoneNumber", "networkType"};

  private static String enc(String s) {
    return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
  }

  private static String dec(String s) {
    if (s.isEmpty()) return "";
    return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
  }

  private static String value(PhoneProfile p, String field) {
    switch (field) {
      case "sim": return Boolean.toString(p.sim);
      case "imei": return p.imei;
      case "imeiSv": return p.imeiSv;
      case "meid": return p.meid;
      case "phoneType": return p.phoneType;
      case "iccid": return p.iccid;
      case "imsi": return p.imsi;
      case "simOperator": return p.simOperator;
      case "simOperatorName": return p.simOperatorName;
      case "simCountryIso": return p.simCountryIso;
      case "networkOperator": return p.networkOperator;
      case "networkOperatorName": return p.networkOperatorName;
      case "networkCountryIso": return p.networkCountryIso;
      case "phoneNumber": return p.phoneNumber;
      case "networkType": return p.networkType;
      default: throw new IllegalArgumentException(field);
    }
  }

  public static void main(String[] args) throws Exception {
    BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    PrintWriter out = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
    String line;
    while ((line = in.readLine()) != null) {
      String[] parts = line.split("\t", -1);
      String seed = dec(parts[0]);
      Map<String, String> opts = new TreeMap<>();
      for (int i = 1; i < parts.length; i++) {
        if (parts[i].isEmpty()) continue;
        int at = parts[i].indexOf(':');
        opts.put(dec(parts[i].substring(0, at)), dec(parts[i].substring(at + 1)));
      }
      try {
        PhoneProfile p = PhoneProfile.forSeedAndOptions(seed, opts);
        StringBuilder row = new StringBuilder("OK");
        for (String field : FIELDS) row.append('\t').append(enc(value(p, field)));
        out.println(row);
      } catch (IllegalArgumentException e) {
        out.println("ERR\t" + enc(String.valueOf(e.getMessage())));
      } catch (Throwable e) {
        out.println("ERR\t" + enc(e.getClass().getName() + ": " + e.getMessage()));
      }
    }
  }
}
'''

STORAGE = '''package dev.apksim;
final class Storage {
  static String heldSlot() { return null; }
}
'''

DEVICE_IDENTITY = '''package dev.apksim;
final class DeviceIdentity {
  static void applyPhoneProperties() {}
}
'''


def jdk():
    env = {**os.environ, "ROOT": str(ROOT)}
    r = subprocess.run(["bash", "-c", "source scripts/jdk.sh >/dev/null 2>&1; printf %s \"$JDK\""],
                       cwd=ROOT, env=env, capture_output=True, text=True)
    if r.returncode == 0 and r.stdout and (Path(r.stdout) / "bin/javac").is_file():
        return Path(r.stdout)
    raise SystemExit("phone-identity-parity-check: no JDK 24 found (run scripts/setup.sh)")


def enc(value):
    return base64.b64encode(value.encode()).decode()


def luhn_valid(digits):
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


def main():
    jdk_home = jdk()
    seeds = [f"seed-{i}" for i in range(200)] + ["default", "", "i0123456789", "Zwei ä", "🚀seed"]
    cases = [(seed, {}) for seed in seeds]
    explicit = [
        {"imei": "353885102021794", "imeiSv": "42", "meid": "a1aabbccddeeff", "phoneType": "cdma",
         "iccid": "8944000000000000001", "imsi": "310990151854784", "simOperator": "310990",
         "simOperatorName": "Test Mobile", "simCountryIso": "US", "networkOperator": "310990",
         "networkOperatorName": "Test Mobile", "networkCountryIso": "us", "phoneNumber": "202-555-0199",
         "networkType": "5g"},
        {"sim": "false", "imei": "353885102021794", "phoneType": "gsm", "networkType": "nr"},
        {"sim": "false", "iccid": "8944000000000000001"},
        {"simOperator": "23499"},
        {"simOperator": "310990", "simCountryIso": "fr"},
        {"simCountryIso": "gb"},
        {"simOperatorName": "😀" * 40},
        {"simOperatorName": "😀" * 32},
        {"simOperatorName": "😀" * 33},
        {"simOperatorName": "Name\u0085"},
        {"simOperatorName": "\u009fName"},
        {"simOperatorName": "Name\u007f"},
        {"simOperatorName": "\u00a0Name"},
        {"simOperatorName": " Name\t"},
        {"simOperatorName": "x" * 64},
        {"simOperatorName": "x" * 65},
        {"simOperatorName": "é" * 32},
        {"simOperatorName": "é" * 64},
        {"simOperatorName": "x" * 63 + "😀"},
        {"simOperatorName": "Test\u0080"},
        {"imsi": "310990151854784"},
        {"imsi": "23499151854784"},
        {"imsi": "310990151854784", "simOperator": "23499"},
        {"iccid": "123"},
        {"iccid": "8944000000000000001"},
        {"phoneNumber": "12345"},
        {"phoneNumber": " 12345 "},
        {"phoneNumber": "1234"},
        {"phoneNumber": "12345\u0080"},
        {"phoneType": " cdma "},
        {"networkType": " 5g "},
        {"networkType": "wifi"},
        {"sim": "no"},
        {"bogus": "1"},
        {"simOperator": "12345"},
        {"simOperator": "310"},
        {"simCountryIso": "USA"},
    ]
    for opts in explicit:
        for seed in ("seed-0", "other-seed"):
            cases.append((seed, opts))

    def input_line(seed, opts):
        parts = [enc(seed)]
        for key, value in opts.items():
            parts.append(enc(key) + ":" + enc(value))
        return "\t".join(parts)

    with tempfile.TemporaryDirectory(prefix="apksim-phone-parity-") as td:
        work = Path(td)
        src = work / "src/dev/apksim"
        classes = work / "classes"
        src.mkdir(parents=True)
        classes.mkdir()
        (src / "PhoneIdentityParity.java").write_text(HARNESS)
        (src / "Storage.java").write_text(STORAGE)
        (src / "DeviceIdentity.java").write_text(DEVICE_IDENTITY)
        javac = subprocess.run([
            str(jdk_home / "bin/javac"), "-nowarn", "--release", "22", "-d", str(classes),
            str(ROOT / "runtime/src/main/java/dev/apksim/PhoneProfile.java"),
            str(src / "PhoneIdentityParity.java"), str(src / "Storage.java"), str(src / "DeviceIdentity.java"),
        ], capture_output=True, text=True)
        if javac.returncode:
            raise SystemExit("phone-identity-parity-check: javac failed:\n" + javac.stdout + javac.stderr)
        batch = "\n".join(input_line(seed, opts) for seed, opts in cases) + "\n"
        run = subprocess.run([str(jdk_home / "bin/java"), "-cp", str(classes), "dev.apksim.PhoneIdentityParity"],
                             input=batch, capture_output=True, text=True)
        if run.returncode:
            raise SystemExit("phone-identity-parity-check: java failed:\n" + run.stdout + run.stderr)
        lines = run.stdout.splitlines()
        if len(lines) != len(cases):
            raise SystemExit(f"phone-identity-parity-check: {len(lines)} Java results for {len(cases)} cases")

        bad = []
        value_cases = 0
        for (seed, opts), line in zip(cases, lines):
            parts = line.split("\t")
            status = parts[0]
            py_ok, py_value, py_error = True, None, None
            try:
                py_value = phone_profile.make(seed, opts)
            except phone_profile.Invalid as e:
                py_ok, py_error = False, str(e)
            if status == "ERR":
                if py_ok:
                    bad.append(f"{seed!r} {opts!r}: Java rejected, Python accepted")
                continue
            if status != "OK" or not py_ok:
                bad.append(f"{seed!r} {opts!r}: Java {status}, Python {'accepted' if py_ok else 'rejected: ' + str(py_error)}")
                continue
            if len(parts) != 1 + len(FIELDS):
                bad.append(f"{seed!r} {opts!r}: Java returned {len(parts) - 1} fields for {len(FIELDS)}")
                continue
            java_value = {field: base64.b64decode(parts[i + 1]).decode() for i, field in enumerate(FIELDS)}
            java_value["sim"] = java_value["sim"] == "true"
            if java_value != py_value:
                diff = {k: (java_value.get(k), py_value.get(k)) for k in FIELDS if java_value.get(k) != py_value.get(k)}
                bad.append(f"{seed!r} {opts!r}: values differ: {diff}")
                continue
            if py_value["sim"] and "iccid" not in opts:
                iccid = py_value["iccid"]
                prefix = phone_profile.iccid_prefix(py_value["simCountryIso"])
                if not iccid.startswith(prefix) or not luhn_valid(iccid):
                    bad.append(f"{seed!r} {opts!r}: generated ICCID {iccid} is not {prefix}... with a Luhn digit")
                    continue
            try:
                checked = phone_profile.validate_saved(py_value)
            except phone_profile.Invalid as e:
                bad.append(f"{seed!r} {opts!r}: validate_saved rejected a matching profile: {e}")
                continue
            if checked != py_value:
                bad.append(f"{seed!r} {opts!r}: validate_saved changed the profile")
                continue
            value_cases += 1

        good = phone_profile.make("seed-0", {})
        for field in ("simOperatorName", "networkOperatorName"):
            for bad_name in ("😀" * 40, "Name\u0085", "\u009fName", "x" * 65):
                candidate = dict(good)
                candidate[field] = bad_name
                try:
                    phone_profile.validate_saved(candidate)
                except phone_profile.Invalid:
                    pass
                else:
                    bad.append(f"validate_saved accepted {field}={bad_name!r}")
        try:
            phone_profile.validate_saved(good)
        except phone_profile.Invalid as e:
            bad.append(f"validate_saved rejected a valid profile: {e}")

        if bad:
            for problem in bad[:30]:
                print("FAIL " + problem)
            if len(bad) > 30:
                print(f"... and {len(bad) - 30} more")
            sys.exit(1)
        print(f"ok: {len(seeds)} seeds, {len(cases)} cases ({value_cases} accepted values) match between Java and Python")


main()
