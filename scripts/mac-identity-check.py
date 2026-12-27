#!/usr/bin/env python3
"""Checks, on a Mac, that a running instance goes by its APK's name and icon (dev.apksim.MacIdentity, apksim-client
shell): what LaunchServices says of the process, and the bundle it was given.

Usage: mac-identity-check.py [--checkout DIR] [--port N]

Builds manifest-only APKs with the Android SDK's aapt2 and launches them with --window canvas (the menu bar only, so
nothing comes over the screen), each in a state folder of its own. --checkout runs another build, to see it fail.
"""
import argparse, glob, os, plistlib, re, shutil, socket, subprocess, sys, tempfile, time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ODD = "Café 🚀 <&\"'> a/b:c ‮ " + "dài " * 40
failures = []


def check(what, ok, detail=""):
    print(("ok   " if ok else "FAIL ") + what + ("" if ok else f": {detail}"), flush=True)
    if not ok:
        failures.append(what)


def sdk_tool():
    home = os.environ.get("ANDROID_HOME") or os.path.expanduser("~/Library/Android/sdk")
    aapt = sorted(glob.glob(home + "/build-tools/*/aapt2"))
    jar = sorted(glob.glob(home + "/platforms/android-*/android.jar"))
    if not aapt or not jar:
        sys.exit("mac-identity-check: needs the Android SDK's aapt2 and a platform (ANDROID_HOME)")
    return aapt[-1], jar[-1]


def build(tmp, out, package, label):
    aapt, jar = sdk_tool()
    d = tempfile.mkdtemp(dir=tmp)  # temp: inside tmp, which main() removes
    os.makedirs(d + "/res/values")
    xml = label.replace("&", "&amp;").replace("<", "&lt;").replace("\\", "\\\\").replace('"', '\\"').replace("'", "\\'")
    with open(d + "/res/values/strings.xml", "w") as f:
        f.write(f'<resources><string name="app_name">{xml}</string></resources>')
    with open(d + "/AndroidManifest.xml", "w") as f:
        f.write(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
  <application android:label="@string/app_name" android:hasCode="false">
    <activity android:name="android.app.Activity" android:exported="true"><intent-filter>
      <action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/>
    </intent-filter></activity></application></manifest>""")
    subprocess.run([aapt, "compile", "--dir", d + "/res", "-o", d + "/res.zip"], check=True)
    subprocess.run([aapt, "link", "-I", jar, "--manifest", d + "/AndroidManifest.xml", "-o", out, d + "/res.zip"],
                   check=True)


def ls_info(pid):
    """LaunchServices' name and bundle path of a process."""
    asn = subprocess.run(["lsappinfo", "find", f"pid={pid}"], capture_output=True, text=True).stdout.strip()
    if not asn:
        return None, None
    out = subprocess.run(["lsappinfo", "info", asn.split()[0]], capture_output=True, text=True).stdout
    name, path = re.search(r'^"(.*)" ASN:', out, re.M), re.search(r'bundle path="(.*)"$', out, re.M)
    return name.group(1) if name else "", path.group(1) if path else ""


class Instance:
    def __init__(self, checkout, home, apk, port, *options, **env):
        self.port, self.home = port, home
        self.log = open(os.path.join(home, f"log-{port}"), "w+")
        self.proc = subprocess.Popen(
            [checkout + "/apksim", "--window", "canvas", "--control", str(port), *options, apk], stdout=self.log,
            stderr=subprocess.STDOUT, env={**os.environ, "APKSIM_HOME": home, "APKSIM_OWNER": "", "APKSIM_STANDBY": "0", **env})
        self.pid = None

    def wait(self):
        """True once the app drew, and then had a while to draw its icon."""
        end = time.time() + 120
        while time.time() < end and self.proc.poll() is None:
            if "first-frame" in self.text():
                time.sleep(3)
                self.pid = self.proc.pid
                return True
            time.sleep(0.5)
        return False

    def text(self):
        self.log.seek(0)
        return self.log.read()

    def quit(self):
        try:
            with socket.create_connection(("127.0.0.1", self.port), 5) as s:
                s.sendall(b"quit\n")
                s.recv(100)
        except OSError:
            pass
        try:
            self.proc.wait(20)
        except subprocess.TimeoutExpired:
            self.proc.kill()


def bundle(instance):
    name, path = ls_info(instance.pid)
    try:
        with open(path + "/Contents/Info.plist", "rb") as f:
            return name, path, plistlib.load(f)
    except (OSError, TypeError, plistlib.InvalidFileException):
        return name, path, {}


def icon_ok(path, plist):
    icns = f"{path}/Contents/Resources/{plist.get('CFBundleIconFile')}"
    return os.path.isfile(icns) and open(icns, "rb").read(4) == b"icns"


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--checkout", default=ROOT)
    p.add_argument("--port", type=int, default=7490)
    args = p.parse_args()
    if sys.platform != "darwin":
        print("mac-identity-check: macOS only")
        return
    checkout = os.path.abspath(args.checkout)
    tmp = tempfile.mkdtemp(prefix="apksim-identity-")
    running = []
    try:
        home = tmp + "/home"
        os.makedirs(home)
        one, two = tmp + "/one.apk", tmp + "/two.apk"
        build(tmp, one, "dev.apksim.identity.one", "Same name")
        build(tmp, two, "dev.apksim.identity.two", "Same name")

        def start(apk, *options, **env):
            i = Instance(checkout, home, apk, args.port + len(running), *options, **env)
            running.append(i)
            if not i.wait():
                sys.exit("mac-identity-check: the app did not start:\n" + i.text()[-3000:])
            return i

        a, b = start(one), start(two)
        (an, ap, ai), (bn, bp, bi) = bundle(a), bundle(b)
        check("LaunchServices names the process by the APK's label", an == "Same name" and bn == an, (an, bn))
        check("each has a bundle of its own", ap != bp and ap.endswith(".app") and bp.endswith(".app"), (ap, bp))
        check("same label, different bundle IDs",
              ai.get("CFBundleIdentifier") == "dev.apksim.app.dev.apksim.identity.one"
              and bi.get("CFBundleIdentifier") == "dev.apksim.app.dev.apksim.identity.two", (ai, bi))
        check("permission descriptions", all(ai.get(k) for k in
                                             ("NSMicrophoneUsageDescription", "NSCameraUsageDescription")), ai)
        check("an icon for an APK without one", icon_ok(ap, ai), ai)
        check("the process keeps the launcher's PID", a.proc.poll() is None and a.pid == a.proc.pid)
        check("shells are ready for launches inside the sandbox",
              all(os.path.isfile(f"{home}/shells/{n}.app/Contents/MacOS/java") for n in range(16)))
        a.quit()
        b.quit()

        options = tmp + "/options.txt"
        with open(options, "w") as f:
            f.write("-Dapksim.check=1\n")
        e = start(two, "--jvm", "@" + options)
        check("--jvm @file still starts, with one line", e.text().count("macOS shows this app as java") == 1,
              e.text()[-1000:])
        e.quit()

        f = start(two, "--no-network")
        check("--no-network keeps the name", bundle(f)[0] == "Same name", bundle(f)[0])
        f.quit()

        # The same file, replaced: the new name, and a second instance of it under its own.
        build(tmp, one, "dev.apksim.identity.one", ODD)
        c = start(one, APKSIM_INSTANCE_ID="i0123456789", APKSIM_OWNER="Máy thử")
        cn, cp, ci = bundle(c)
        shown = ci.get("CFBundleName", "")
        check("an updated APK's new label", cn.startswith("Café 🚀 <&") and cn == shown, (cn, shown))
        check("a long label is cut, control characters are gone, the instance's name stays",
              len(shown) <= 100 and "‮" not in shown and shown.endswith(" · Máy thử"), shown)
        check("an instance's own bundle ID", ci.get("CFBundleIdentifier", "").endswith(".one.i0123456789")
              and ci.get("ApksimInstance") == "i0123456789", ci)
        check("the odd label is not in the path", cp.startswith(os.path.realpath(home) + "/shells/")
              or cp.startswith(home + "/shells/"), cp)
        c.quit()

        # No shell to be had: the app starts as before, and says so.
        shutil.rmtree(home + "/shells", ignore_errors=True)
        open(home + "/shells", "w").close()
        d = start(one)
        check("without a shell the app still starts, with one line saying why",
              d.text().count("macOS shows this app as java") == 1, d.text()[-1000:])
        d.quit()
    finally:
        for i in running:
            if i.proc.poll() is None:
                i.quit()
        shutil.rmtree(tmp, ignore_errors=True)
    print(f"mac-identity-check: {len(failures)} failed" if failures else "mac-identity-check: all passed")
    sys.exit(bool(failures))


if __name__ == "__main__":
    main()
