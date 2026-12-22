#!/usr/bin/env python3
"""--google-sign-in (docs/google-sign-in.md), for real: testapks/google-signin-fixture, which holds Google's own unmodified
client libraries, against a local OpenID provider with made-up people. Nothing here reaches Google.

  scripts/google-sign-in-check.py [--keep DIR]    # DIR keeps the logs and the state folder

Up to five instances at once, about 20 s: two of one app with an account each, one whose server takes another client's
tokens, one with Google Maps, one in a named slot, and one without the option. Needs the Android SDK the first time (the fixture's APK), and `apksim browser install` for the
one sign-in through the instance's own browser, which is skipped without it.
"""
import concurrent.futures
import json
import os
import re
import shutil
import socket
import stat
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FIXTURE = ROOT / "testapks/google-signin-fixture"
APK = FIXTURE / "build/outputs/apk/debug/google-signin-fixture-debug.apk"
MAPS_APK = FIXTURE / "build/outputs/apk/maps/google-signin-fixture-maps.apk"
DESKTOP = "100000000001-apksimfixture.apps.googleusercontent.com"
WEB = "100000000001-apksimweb.apps.googleusercontent.com"
OTHER = "200000000002-someoneelse.apps.googleusercontent.com"


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def get(url):
    with urllib.request.urlopen(url, timeout=10) as r:
        return r.read().decode()


def java():
    jdk = ROOT / "work/jdk-24/Contents/Home"
    return str(jdk / "bin/java") if jdk.exists() else "java"


class Idp:
    def __init__(self, tmp, name, client, *redirects, **config):
        self.proc = subprocess.Popen([java(), str(FIXTURE / "idp/TestIdp.java"), client, *redirects], stdout=subprocess.PIPE, text=True)
        self.base = "http://127.0.0.1:" + self.proc.stdout.readline().split()[1]
        self.config = tmp / f"{name}.json"
        self.config.write_text(json.dumps({"client_id": client, "issuer": self.base, **config}))
        self.config.chmod(0o600)

    def test(self, what, **q):
        return get(f"{self.base}/test/{what}?" + urllib.parse.urlencode(q))


class Instance:
    all = []

    def __init__(self, tmp, name, slots, *args, apk=APK, option="--data-slots"):
        Instance.all.append(self)
        self.name, self.at, self.checks = name, 0, 0
        self.log = tmp / f"{name}.log"
        self.proc = subprocess.Popen([str(ROOT / "apksim"), "--headless", "--control", "auto", "--timeout", "170", option, slots, *args, str(apk)],
                                     stdout=self.log.open("w"), stderr=subprocess.STDOUT,
                                     env={**os.environ, "APKSIM_HOME": str(tmp / "state"), "APKSIM_CONFIG_DIR": str(tmp), "APKSIM_STANDBY": "0"})
        self.port = int(self.wait(r"control port (\d+)", 90)[1])
        self.wait(r"first-frame", 90)
        self.send("logcat on")

    def wait(self, pattern, seconds=10):
        """The next line that matches, after the last one waited for."""
        end = time.monotonic() + seconds
        while True:
            text = self.log.read_text(errors="replace")
            m = re.compile(pattern).search(text, self.at)
            if m:
                self.at = m.end()
                return m
            if time.monotonic() > end or self.proc.poll() is not None:
                raise AssertionError(f"{self.name}: no {pattern!r} after:\n" + text[self.at:][-2500:])
            time.sleep(0.05)

    def send(self, cmd):
        with socket.create_connection(("127.0.0.1", self.port), timeout=10) as s, s.makefile("rw") as f:
            print(cmd, file=f, flush=True)
            return f.readline().strip()

    def configure(self, **q):
        self.send("open gsifixture://config?" + urllib.parse.urlencode(q))
        self.wait(r"CONFIG#\d+ OK")

    def press(self, label):
        answer = self.send("tap-text " + label)
        assert answer.startswith("tapped"), f"{self.name}: {label}: {answer}"
        return self.wait(label + r"#(\d+) START")[1]

    def result(self, label, n, want, seconds=10):
        got = self.wait(rf"{label}#{n} ((?:OK|ERR) .*)", seconds)[1]
        assert re.search(want, got), f"{self.name}: {label}: {got}\n  expected {want}"
        self.checks += 1
        return got

    def expect(self, label, want, seconds=10):
        """Presses a button whose answer needs nobody."""
        return self.result(label, self.press(label), want, seconds)

    def until(self, state):
        end = time.monotonic() + 10
        while state not in self.send("google-account status"):
            assert time.monotonic() < end, f"{self.name}: not {state}: {self.send('google-account status')}"
            time.sleep(0.05)

    def tap(self, *texts):
        """Taps the one of TEXTS there is, once its dialog is laid out."""
        end = time.monotonic() + 5
        while not any(self.send("tap-text " + t).startswith("tapped") for t in texts):
            assert time.monotonic() < end, f"{self.name}: no {texts}: {self.send('nodes')}"
            time.sleep(0.05)

    def wait_shown(self, text):
        end = time.monotonic() + 5
        while text not in self.send("nodes"):
            assert time.monotonic() < end, f"{self.name}: no {text!r}: {self.send('nodes')}"
            time.sleep(0.05)

    def another(self):
        self.tap("Add an account", "Add another account")

    def choose(self, who):
        self.tap(f"{who}@example.com")

    def cancel(self, label, want):
        """Cancel, on the account chooser."""
        n = self.press(label)
        self.until("choosing")
        self.tap("Cancel")
        return self.result(label, n, want)

    def browse(self, who):
        """A browser's part: follows the sign-in's address as WHO, back to the address apksim listens on."""
        self.until("waiting for the browser")
        url = self.send("google-account url")
        return get(url + "&as=" + who)

    def add(self, label, who, want):
        n = self.press(label)
        self.until("choosing")
        self.another()
        self.browse(who)
        return self.result(label, n, want)

    def pick(self, label, who, want):
        n = self.press(label)
        self.until("choosing")
        self.choose(who)
        return self.result(label, n, want)

    def known_only(self, label, who, want):
        """An app that asks for the accounts here before gets those alone: no way to add one."""
        n = self.press(label)
        self.until("choosing")
        self.wait_shown(f"{who}@example.com")
        shown = self.send("nodes")
        assert "Add an" not in shown, f"{self.name}: {label}: {shown}"
        answer = self.send("google-account add")
        assert answer.startswith("error: "), f"{self.name}: {label}: {answer}"
        self.choose(who)
        return self.result(label, n, want)

    def slot(self):
        return Path(re.search(r"data slot (.*) pid", self.log.read_text(errors="replace"))[1])

    def accounts_file(self):
        slot = self.slot()
        return slot.with_name(slot.name + ".device") / "apksim-google-accounts.json"

    def quit(self):
        self.send("quit")
        assert self.proc.wait(timeout=20) == 0, f"{self.name} ended with {self.proc.returncode}"


CANCEL = "type=android.credentials.GetCredentialException.TYPE_USER_CANCELED"
NONE = "NoCredentialException"


def token(person, nonce="-"):
    return rf"^OK .*email={person}@example\.com aud=server nonce={nonce} backend=ok:{person}@example\.com"


def person(tmp, idp, who, other):
    """One of the two instances of one app: WHO signs in here, OTHER there, at the same time."""
    i = Instance(tmp, who, who, "--google-sign-in", str(idp.config))
    i.configure(server=DESKTOP, backend=idp.base)
    i.expect("AVAILABLE", r"^OK avail=0$")
    # Nobody yet.
    i.expect("SILENT", r"ApiException\(4\)")
    i.expect("LAST", r"^OK none")
    i.expect("ONETAPKNOWN", r"ApiException\(16\)")
    i.expect("CREDMANKNOWN", NONE)
    i.cancel("LEGACY", r"ApiException\(12501\)")
    n = i.press("LEGACY")
    i.until("choosing")
    i.another()
    i.browse("deny")  # "no" on the provider's page
    i.result("LEGACY", n, r"ApiException\(12501\)")
    i.expect("FIREBASE", "sign in first")
    # The older client.
    i.add("LEGACY", who, rf"^OK email={who}@example\.com .*idToken=true code=false")
    i.wait("LEGACY#\\d+T " + token(who)[1:])
    assert i.send("google-account list") == f"{who}@example.com"
    i.expect("SILENT", rf"^OK email={who}@example\.com .*idToken=true")
    i.expect("LAST", rf"^OK {who}@example\.com")
    i.expect("FIREBASE", rf"^OK firebase user {who}@example\.com")
    i.expect("LEGACYCODE", r"ApiException\(10\)")
    i.expect("LEGACYDRIVE", r"ApiException\(10\)")
    # Identity and Credential Manager, from the same account.
    i.pick("ONETAP", who, token(who))
    i.pick("GSIINTENT", who, token(who))
    i.pick("CREDMAN", who, token(who))
    i.known_only("CREDMANKNOWN", who, token(who))
    i.known_only("ONETAPKNOWN", who, token(who))
    i.pick("CREDMANBUTTON", who, token(who))
    i.cancel("ONETAP", r"ApiException\(16\)")
    i.cancel("GSIINTENT", r"ApiException\(16\)")
    i.cancel("CREDMAN", CANCEL)
    i.expect("CREDMANPASSWORD", NONE)
    n = i.press("CREDMANABORT")
    i.until("choosing")
    i.result("CREDMANABORT", n, "^OK asked to cancel")
    i.until("idle")
    # Everything else of Play services answers, and none of it with success.
    i.expect("AUTHORIZE", r"ApiException\(17\)")
    i.expect("GETTOKEN", "^ERR IOException")
    i.expect("LOCATION", r"ApiException\(17\)")
    i.expect("INTEGRITY", "^ERR IntegrityServiceException")
    i.expect("PUSH", "^ERR")
    # On disk: for this Mac's user alone, in this slot, with this account only.
    f = i.accounts_file()
    assert stat.S_IMODE(f.stat().st_mode) == 0o600, oct(f.stat().st_mode)
    text = f.read_text()
    assert f"{who}@" in text and f"{other}@" not in text and "eyJ" not in text and "test-access" not in text
    return i


def after(tmp, idp, i, who, other):
    """Once both have an account: apart, and what a new start remembers."""
    i.configure(file=str(tmp / f"state/cache/data/dev.apksim.gsi/{other}-0.device/apksim-google-accounts.json"))
    i.expect("READ", "^ERR FileNotFoundException.*not permitted")
    assert i.send("google-account list") == f"{who}@example.com"
    i.quit()
    i = Instance(tmp, who + "-again", who, "--google-sign-in", str(idp.config))
    i.configure(server=DESKTOP, backend=idp.base)
    i.expect("SILENT", rf"^OK email={who}@example\.com .*idToken=true")
    before = int(idp.test("refreshes"))  # the app's library kept its own copy of the last token; this one is new
    i.pick("CREDMAN", who, token(who))
    assert int(idp.test("refreshes")) > before
    # A nonce: only a new visit to the provider can put it in a token.
    i.configure(nonce="n-" + who)
    n = i.press("CREDMAN")
    i.until("choosing")
    i.choose(who)
    i.browse(who)
    i.result("CREDMAN", n, token(who, "n-" + who))
    # Chosen here, and then somebody new on the provider's page: not whom an app that wants known accounts asked for.
    n = i.press("CREDMANKNOWN")
    i.until("choosing")
    i.choose(who)
    i.browse("mallory")
    i.result("CREDMANKNOWN", n, NONE)
    assert i.send("google-account list") == f"{who}@example.com"
    if who == "alice":
        i.expect("SIGNOUT", "^OK")
        i.expect("SILENT", r"ApiException\(4\)")
        i.pick("LEGACY", who, rf"^OK email={who}")  # signed out, still an account of this phone
        i.expect("REVOKE", "^OK")
        assert i.send("google-account list") == "none"
    else:
        i.expect("CREDMANCLEAR", "^OK")
        assert "signed in: none" in i.send("google-account status")
    return i


def failures(tmp, idp):
    """A Web client with a registered address and a secret; an app whose server takes somebody else's tokens; bad answers."""
    i = Instance(tmp, "web", "web", "--google-sign-in", str(idp.config))
    i.configure(server=OTHER, backend=idp.base)
    for label, want in {"LEGACY": r"ApiException\(10\)", "SILENT": r"ApiException\(10\)", "ONETAP": r"ApiException\(10\)",
                        "GSIINTENT": r"ApiException\(10\)", "CREDMAN": NONE, "CREDMANBUTTON": NONE}.items():
        i.expect(label, want)
    assert f"the app's server checks for tokens made for {OTHER}" in i.log.read_text()
    i.add("LEGACYEMAIL", "carol", r"^OK email=carol@example\.com name=Carol Test .*idToken=false")  # asks for no token
    i.expect("SIGNOUT", "^OK")
    i.configure(server=WEB)
    # Automatic only while the app has the account signed in; after either way out, a person chooses again.
    i.pick("CREDMANAUTO", "carol", token("carol"))
    i.expect("CREDMANAUTO", token("carol"))
    i.expect("SIGNOUT", "^OK")
    i.pick("CREDMANAUTO", "carol", token("carol"))
    i.expect("CREDMANCLEAR", "^OK")
    i.pick("CREDMANAUTO", "carol", token("carol"))
    for mode, want in (("badsig", r"ApiException\(12500\)"), ("wrongaud", r"ApiException\(12500\)")):
        idp.test("mode", m=mode)
        i.add("LEGACY", "dave", want)
    n = i.press("LEGACY")
    i.until("choosing")
    i.another()
    i.until("waiting for the browser")
    idp.test("mode", m="ok")
    url = i.send("google-account url")
    q = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))
    try:  # somebody else's answer, with a state of their own
        get(q["redirect_uri"] + "?state=forged&code=x")
        raise AssertionError("a forged answer was taken")
    except urllib.error.HTTPError as e:
        assert e.code == 404
    assert "waiting for the browser" in i.send("google-account status")
    i.send("google-account cancel")
    i.result("LEGACY", n, r"ApiException\(12501\)")
    assert i.send("google-account list") == "carol@example.com"  # nobody a check refused was kept
    # A refresh the provider no longer takes: the browser again.
    i.quit()
    i = Instance(tmp, "web-again", "web", "--google-sign-in", str(idp.config))
    i.configure(server=WEB, backend=idp.base)
    idp.test("forget")
    i.expect("SILENT", r"ApiException\(4\)")
    n = i.press("CREDMAN")
    i.until("choosing")
    i.choose("carol")
    i.browse("carol")
    i.result("CREDMAN", n, token("carol"))
    # Revoked only when the provider says so, or no longer knows the token: else the account stays, to try again with.
    for mode, want in (("busy", r"ApiException\(7\)"), ("refused", r"ApiException\(12500\)")):
        idp.test("mode", m=mode)
        i.expect("REVOKE", want)
        assert i.send("google-account list") == "carol@example.com"
    idp.test("mode", m="ok")
    idp.test("forget")
    i.expect("REVOKE", "^OK")
    assert i.send("google-account list") == "none"
    i.add("CREDMAN", "carol", token("carol"))
    if subprocess.run([str(ROOT / "work/runtime/apksim-browser"), "status"], capture_output=True, text=True).stdout.strip() == "installed":
        idp.test("as", who="erin")  # the provider's page answers by itself: no click
        n = i.press("CREDMAN")
        i.until("choosing")
        i.another()
        i.result("CREDMAN", n, token("erin"), 30)
    else:
        print("SKIP the instance's own browser: apksim browser install")
    # A flight recording's checkpoint copies the slot, without them.
    answer = i.send("rec checkpoint")
    copies = list((tmp / "state/tmp").glob("*/rec/cp-*/slot.device"))
    assert copies and not [f for c in copies for f in c.glob("apksim-google-accounts*")], f"{answer}: {copies}"
    i.quit()
    # Nor does a slot packed for another machine (serve's kept slots, beam's moved sessions) hold them.
    device = i.accounts_file().parent
    pack = tmp / "Pack.java"
    pack.write_text("""void main(String[] a) throws Exception {
      try (var out = java.nio.file.Files.newOutputStream(java.nio.file.Path.of(a[2])))
        { dev.apksim.serve.SlotPack.pack(java.nio.file.Path.of(a[0]), java.nio.file.Path.of(a[1]), "a.b", out); }
    }""")
    subprocess.run([java(), "--enable-preview", "--source", "24", "-cp", str(ROOT / "work/apksim.jar"), str(pack), str(tmp / "state"),
                    str(device.with_suffix("")), str(tmp / "slot.zip")], check=True, capture_output=True)
    packed = zipfile.ZipFile(tmp / "slot.zip").namelist()
    assert "device/settings.properties" in packed and not [n for n in packed if "google-accounts" in n], packed
    # --fresh forgets them in a launch without the option too, which may not touch their file: it leaves a mark, and the
    # next launch with the option deletes them, with what a launch that was killed as it wrote left.
    kept = i.accounts_file()
    assert "carol@" in kept.read_text()
    (kept.parent / (kept.name + "1.tmp")).write_text("cut short")
    mark = kept.with_name("apksim-google-accounts.cleared")
    for name in ("web-fresh", "web-fresh-again"):
        i = Instance(tmp, name, "web", "--fresh")
        assert i.accounts_file() == kept and "carol@" in kept.read_text() and mark.exists(), kept
        i.expect("CREDMAN", NONE)
        i.quit()
    i = Instance(tmp, "web-last", "web", "--google-sign-in", str(idp.config))
    assert i.send("google-account list") == "none"
    assert not list(kept.parent.glob("apksim-google-accounts*")), list(kept.parent.iterdir())
    return i


def named(tmp, idp):
    """One named slot, as a saved instance has (--data-slot): its sandbox lets it keep its own accounts."""
    for name in ("named", "named-again"):
        i = Instance(tmp, name, "work", "--google-sign-in", str(idp.config), option="--data-slot")
        i.configure(server=DESKTOP, backend=idp.base)
        if name == "named":
            i.add("LEGACY", "dave", r"^OK email=dave@example\.com .*idToken=true")
            i.quit()
    assert i.slot().name == "work" and "dave@" in i.accounts_file().read_text(), i.slot()
    i.expect("SILENT", r"^OK email=dave@example\.com .*idToken=true")
    return i


def without(tmp, idp):
    """No option: the fixture gets a phone without Play services, and cannot read what the others keep."""
    i = Instance(tmp, "without", "without")
    i.expect("AVAILABLE", r"^OK avail=9$")
    i.expect("LEGACY", r"ApiException\(12500\)")
    i.expect("ONETAP", r"ApiException\(17\)")
    i.expect("CREDMAN", NONE)
    i.expect("CREDMANBUTTON", NONE)
    assert i.send("google-account status").startswith("error: needs a launch with --google-sign-in")
    return i


def maps(tmp, idp):
    """The same app with Google Maps in it: Maps must not look for its code in a Play services that has none."""
    i = Instance(tmp, "maps", "maps", "--google-sign-in", str(idp.config), apk=MAPS_APK)
    i.configure(server=DESKTOP, backend=idp.base)
    i.expect("MAPS", r"^OK maps=2$")
    i.expect("AVAILABLE", r"^OK avail=0$")
    n = i.press("ONETAP")  # as on a phone whose Play services are too old: a dialog, and an error once it is closed
    i.wait_shown("Update Google Play services")
    i.send("back")
    i.result("ONETAP", n, r"ApiException\(17\)")
    i.add("LEGACY", "alice", r"^OK email=alice@example\.com .*idToken=true")
    i.pick("CREDMAN", "alice", token("alice"))
    return i


def main():
    keep = sys.argv[2] if sys.argv[1:2] == ["--keep"] else None
    if not (APK.exists() and MAPS_APK.exists()):
        subprocess.run([str(ROOT / "testapks/composeapp/gradlew"), "-p", str(FIXTURE), "assembleDebug", "assembleMaps", "--no-daemon", "--console=plain", "-q"], check=True)
    tmp = Path(keep or tempfile.mkdtemp(prefix="apksim-gsi-check.")).resolve()
    tmp.mkdir(parents=True, exist_ok=True)
    shutil.rmtree(tmp / "state", ignore_errors=True)
    (tmp / "state").mkdir()
    redirect = f"http://localhost:{free_port()}/apksim"
    idp = Idp(tmp, "desktop", DESKTOP)
    web = Idp(tmp, "web", WEB, redirect, client_secret="test-secret", redirect_uris=[redirect])
    try:
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            first = without(tmp, idp)  # translates the app's classes once, for all of them
            jobs = [pool.submit(person, tmp, idp, "alice", "bob"), pool.submit(person, tmp, idp, "bob", "alice"), pool.submit(failures, tmp, web),
                    pool.submit(maps, tmp, idp), pool.submit(named, tmp, idp)]
            alice, bob, last, mapped, saved = [j.result() for j in jobs]
            f = alice.accounts_file()
            first.configure(file=str(f))
            first.expect("READ", "^ERR FileNotFoundException.*not permitted")
            again = [pool.submit(after, tmp, idp, alice, "alice", "bob"), pool.submit(after, tmp, idp, bob, "bob", "alice")]
            for i in [first, last, mapped, saved] + [j.result() for j in again]:
                i.quit()
        secret = re.compile(r"eyJ[\w-]{10}|test-(refresh|access|secret|firebase)|code_challenge|[?&](code|state)=")
        for i in Instance.all:
            for line in i.log.read_text(errors="replace").splitlines():
                assert not secret.search(line), f"{i.name}: a secret in the log: {line[:60]}..."
        print(f"google-sign-in-check: {sum(i.checks for i in Instance.all)} answers as expected, no secret in {len(Instance.all)} logs")
    finally:
        for i in Instance.all:
            if i.proc.poll() is None:
                i.proc.terminate()
        for p in (idp, web):
            p.proc.terminate()
        if not keep:
            shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    main()
