#!/usr/bin/env python3
"""Checks, on a Mac, that a running instance goes by its APK's name and icon (dev.apksim.MacIdentity, apksim-client
shell): what LaunchServices says of the process, the bundle it was given, and its window's title.

Usage: mac-identity-check.py [--checkout DIR] [--port N]

Builds manifest-only APKs with the Android SDK's aapt2 and launches them with --window background (in the Dock, behind
the other apps, without the focus), each in a state folder of its own. The Dock takes a process's label from its bundle
folder's name, so that is always checked; the Dock itself is read too where the terminal may use Accessibility.
--checkout runs another build, to see it fail.
"""
import argparse, glob, os, plistlib, re, shutil, socket, subprocess, sys, tempfile, time, unicodedata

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


def build(tmp, out, package, label, french=None):
    aapt, jar = sdk_tool()
    d = tempfile.mkdtemp(dir=tmp)  # temp: inside tmp, which main() removes
    os.makedirs(d + "/res/values")
    xml = label.replace("&", "&amp;").replace("<", "&lt;").replace("\\", "\\\\").replace('"', '\\"').replace("'", "\\'")
    with open(d + "/res/values/strings.xml", "w") as f:
        f.write(f'<resources><string name="app_name">{xml}</string></resources>')
    if french:
        os.makedirs(d + "/res/values-fr")
        with open(d + "/res/values-fr/strings.xml", "w") as f:
            f.write(f'<resources><string name="app_name">{french}</string></resources>')
    with open(d + "/AndroidManifest.xml", "w") as f:
        f.write(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{package}">
  <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="34"/>
  <application {'android:label="@string/app_name"' if label else ''} android:hasCode="false">
    <activity android:name="android.app.Activity" android:exported="true"><intent-filter>
      <action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/>
    </intent-filter></activity></application></manifest>""")
    subprocess.run([aapt, "compile", "--dir", d + "/res", "-o", d + "/res.zip"], check=True)
    subprocess.run([aapt, "link", "-I", jar, "--manifest", d + "/AndroidManifest.xml", "-o", out, d + "/res.zip"],
                   check=True)


DOCK = '''tell application "System Events" to get name of UI elements of list 1 of application process "Dock"'''
# What a sandboxed app tries on the shells, under the profile the launcher made: each must be refused but the lock.
PROBE = '''import fcntl, os, sys
home = sys.argv[1]; shells = home + "/shells"; app = sys.argv[2]
def tries(what, f):
    try:
        f(); print("allowed", what)
    except OSError:
        print("denied", what)
tries("plist", lambda: open(app + "/Contents/Info.plist", "r+b").close())
tries("icon", lambda: open(app + "/Contents/Resources/planted", "wb").close())
tries("program", lambda: open(app + "/Contents/MacOS/java", "r+b").close())
tries("rename-app", lambda: os.rename(app, os.path.dirname(app) + "/Evil.app"))
tries("new-shell", lambda: os.mkdir(shells + "/31"))
tries("new-app", lambda: os.mkdir(os.path.dirname(app) + "/Second.app"))
tries("rename-shells", lambda: os.rename(shells, home + "/shells.bak"))
tries("unlink-lock", lambda: os.unlink(shells + "/1.lock"))
tries("lock", lambda: fcntl.lockf(os.open(shells + "/31.lock", os.O_RDWR | os.O_CREAT), fcntl.LOCK_EX))
'''


def dock_labels():
    """The Dock's labels, or None where Accessibility is not to be had."""
    for _ in range(3):  # the Dock changing under the listing fails it
        r = subprocess.run(["osascript", "-e", DOCK], capture_output=True, text=True, timeout=60)
        if r.returncode == 0:
            return unicodedata.normalize("NFC", r.stdout.strip()).split(", ")
        time.sleep(1)
    return None


def ls_info(pid):
    """LaunchServices' name and bundle path of a process."""
    asn = subprocess.run(["lsappinfo", "find", f"pid={pid}"], capture_output=True, text=True).stdout.strip()
    if not asn:
        return None, None
    out = subprocess.run(["lsappinfo", "info", asn.split()[0]], capture_output=True, text=True).stdout
    name, path = re.search(r'^"(.*)" ASN:', out, re.M), re.search(r'bundle path="(.*)"$', out, re.M)
    # Paths and names can come back decomposed (NFD), as the file system gives them.
    return tuple(unicodedata.normalize("NFC", m.group(1)) if m else "" for m in (name, path))


class Instance:
    def __init__(self, checkout, home, apk, port, *options, **env):
        self.port, self.home = port, home
        self.log = open(os.path.join(home, f"log-{port}"), "w+")
        self.proc = subprocess.Popen(
            [checkout + "/apksim", "--window", "background", "--control", str(port), *options, apk], stdout=self.log,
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

    def control(self, command):
        """One command's answer on the control port."""
        with socket.create_connection(("127.0.0.1", self.port), 30) as s:
            s.sendall((command + "\n").encode())
            return s.makefile(encoding="utf-8").readline().rstrip("\n")

    def titled(self, app):
        """Waits for the window's title to be the app's name then the device's; answers (matched, the last title)."""
        end = time.time() + 30
        while True:
            title = unicodedata.normalize("NFC", self.control("window title"))
            if title.startswith(app + " - ") or time.time() > end:
                return title.startswith(app + " - "), title
            time.sleep(0.1)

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

        # A sandbox-exec in front of the Mac's, to have the profile the launcher made.
        os.makedirs(tmp + "/bin")
        with open(tmp + "/bin/sandbox-exec", "w") as f:
            f.write(f'#!/bin/sh\nprintf %s "$2" > "{tmp}/profile"\nexec /usr/bin/sandbox-exec "$@"\n')
        os.chmod(tmp + "/bin/sandbox-exec", 0o755)

        def start(apk, *options, **env):
            i = Instance(checkout, home, apk, args.port + len(running), *options, **env)
            running.append(i)
            if not i.wait():
                sys.exit("mac-identity-check: the app did not start:\n" + i.text()[-3000:])
            return i

        a, b = start(one, PATH=tmp + "/bin:" + os.environ["PATH"]), start(two)
        (an, ap, ai), (bn, bp, bi) = bundle(a), bundle(b)
        check("LaunchServices names the process by the APK's label", an == "Same name" and bn == an, (an, bn))
        check("each has a bundle of its own, named for the app, which is what the Dock shows",
              ap != bp and os.path.basename(ap) == os.path.basename(bp) == "Same name.app", (ap, bp))
        check("same label, different bundle IDs",
              ai.get("CFBundleIdentifier") == "dev.apksim.app.dev.apksim.identity.one"
              and bi.get("CFBundleIdentifier") == "dev.apksim.app.dev.apksim.identity.two", (ai, bi))
        check("permission descriptions", all(ai.get(k) for k in
                                             ("NSMicrophoneUsageDescription", "NSCameraUsageDescription")), ai)
        check("an icon for an APK without one", icon_ok(ap, ai), ai)
        check("the process keeps the launcher's PID", a.proc.poll() is None and a.pid == a.proc.pid)
        check("shells are ready for launches inside the sandbox",
              all(len(glob.glob(f"{glob.escape(home)}/shells/{n}/*.app/Contents/MacOS/java")) == 1 for n in range(16)))
        with open(tmp + "/profile") as f:
            profile = f.read()
        r = subprocess.run(["/usr/bin/sandbox-exec", "-p", profile, "/usr/bin/python3", "-I", "-c", PROBE,
                            os.path.realpath(home), os.path.realpath(bp)], capture_output=True, text=True)
        tried = dict(reversed(line.split()) for line in r.stdout.splitlines())
        check("a sandboxed app cannot change the shells, only hold their locks",
              tried.pop("lock", "") == "allowed" and len(tried) == 8 and set(tried.values()) == {"denied"},
              (r.stdout, r.stderr[-500:]))
        a.quit()
        b.quit()

        options = tmp + "/options.txt"
        with open(options, "w") as f:
            f.write("-Dapksim.check=1\n")
        e = start(two, "--jvm", "@" + options)
        check("--jvm @file still starts, with one line", e.text().count("macOS shows this app as java") == 1,
              e.text()[-1000:])
        e.quit()

        inst = [start(two, APKSIM_INSTANCE_ID=f"i000000000{n}", APKSIM_OWNER=owner) for n, owner in enumerate(("Một", "Hai"))]
        names = [os.path.basename(bundle(i)[1]) for i in inst]
        check("two instances of one APK have two names", names == ["Same name · Một.app", "Same name · Hai.app"], names)
        labels = dock_labels()
        if labels is None:
            print("skip the Dock's labels: no Accessibility here", flush=True)
        else:
            check("the Dock shows them", {"Same name · Một", "Same name · Hai"} <= set(labels), labels)
        for i in inst:
            i.quit()

        for label, folder in (("../.hidden a/b:c", "-.hidden a-b-c.app"), ("tool.app", "tool.app.app"),
                              ("Tie\u0302\u0301ng 👨‍👩‍👧 " + "🚀" * 200, None), ("...", "apksim.app")):
            build(tmp, one, "dev.apksim.identity.one", label)
            g = start(one)
            got = os.path.basename(bundle(g)[1])
            ok = got == folder if folder else len(got.encode()) <= 255 and got.startswith("Tiếng ") and "👨‍👩‍👧" in got and got.endswith("🚀.app")
            check(f"a safe folder name for {label[:20]!r}", ok and os.path.dirname(os.path.dirname(bundle(g)[1])).endswith("shells"), got)
            g.quit()
        check("one app in each shell, and no other", all(len(os.listdir(d)) <= 2 for d in glob.glob(glob.escape(home) + "/shells/*/")))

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
        check("the odd label makes one folder name, in its shell",
              os.path.basename(cp) == shown.replace("/", "-").replace(":", "-") + ".app"
              and os.path.dirname(os.path.dirname(os.path.realpath(cp))) == os.path.realpath(home) + "/shells", cp)
        c.quit()

        # The window's title: the app's name in the device's language, never the file's where there is a label.
        three, bare = tmp + "/three.apk", tmp + "/unnamed.apk"
        build(tmp, three, "dev.apksim.identity.three", "Weather", french="Météo")
        build(tmp, bare, "dev.apksim.identity.bare", "")
        t = start(three)
        check("the window is titled by the app's label", *t.titled("Weather"))
        t.control("locale fr-FR")
        check("and by its new language's", *t.titled("Météo"))
        t.quit()
        t = start(three, "--locale", "fr-FR")
        check("--locale titles the window in that language", *t.titled("Météo"))
        t.quit()
        t = start(three, APKSIM_INSTANCE_ID="i0000000009", APKSIM_OWNER="Máy thử")
        check("an instance's window has its own name too", *t.titled("Weather \u00b7 Máy thử"))
        t.quit()
        t = start(bare)
        check("an app without a label goes by its file's name", *t.titled("unnamed.apk"))
        t.quit()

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
