#!/usr/bin/env python3
"""The driving half of browser-check.sh: a local site (with a sign-in), a proxy, and the instances."""
import base64
import hashlib
import http.server
import json
import os
import re
import secrets
import select
import signal
import socket
import subprocess
import sys
import threading
import time
import urllib.parse
from pathlib import Path

APKSIM, APK, TMP = sys.argv[1], sys.argv[2], Path(sys.argv[3])
MARK = "X-Through-Check-Proxy"


class Site(http.server.BaseHTTPRequestHandler):
    """/visit gives each browser an identity in a cookie; /authorize signs it in at once; /token checks PKCE."""
    protocol_version = "HTTP/1.1"
    hits = []  # (path, cookies, through the proxy)
    codes = {}

    def log_message(self, *a):
        pass

    def answer(self, code, body=b"", **headers):
        self.send_response(code)
        for k, v in headers.items():
            for one in v if isinstance(v, list) else [v]:
                self.send_header(k.replace("_", "-"), one)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        u = urllib.parse.urlsplit(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        cookies = dict(c.strip().split("=", 1) for c in (self.headers.get("Cookie") or "").split(";") if "=" in c)
        if u.path != "/favicon.ico":
            Site.hits.append((u.path, q.get("t"), cookies, MARK in self.headers))
        who = cookies.get("who") or "browser-" + secrets.token_hex(4)
        # One that lasts and one of the browser's session, which a phone's Chrome keeps too when it is ended behind the app.
        kept = [f"who={who}; Max-Age=86400; Path=/", f"session={who}; Path=/"]
        if u.path == "/visit":
            self.answer(200, f"<title>Visit</title><h1>{who}</h1>".encode(), Content_Type="text/html", Set_Cookie=kept)
        elif u.path == "/authorize":
            code = secrets.token_hex(8)
            Site.codes[code] = (q["code_challenge"], who)
            to = q["redirect_uri"] + "?" + urllib.parse.urlencode({"code": code, "state": q["state"]})
            if "hold" in q:
                time.sleep(2.5)  # longer than an app with no activity left stays for nothing
            self.answer(302, Location=to + "#part", Set_Cookie=kept)
        elif u.path == "/go":  # a page that goes on by itself
            self.answer(200, f"<title>Go</title><script>location = {json.dumps(q['to'])}</script>".encode(), Content_Type="text/html")
        elif u.path == "/download":
            self.answer(200, b"x", Content_Type="application/octet-stream", Content_Disposition=f'attachment; filename="{q["name"]}"')
        elif u.path in ("/app/one", "/app/two"):
            to = "/app/two?" + u.query
            self.answer(200, ("<title>App</title>" + (f"<script>location = {json.dumps(to)}</script>" if u.path == "/app/one" else "")).encode(), Content_Type="text/html")
        elif u.path == "/token":
            challenge, who = Site.codes.pop(q["code"], (None, None))
            proof = base64.urlsafe_b64encode(hashlib.sha256(q["verifier"].encode()).digest()).rstrip(b"=").decode()
            self.answer(200, (who if proof == challenge else "bad-proof").encode())
        else:
            self.answer(404)


class Proxy:
    """An HTTP proxy that marks what it forwards and answers names itself: fixture.test is the site."""

    def __init__(self, site, host="127.0.0.1"):
        self.site, self.targets, self.up, self.open = site, [], True, set()
        self.host = host
        self.sock = socket.create_server((host, 0), family=socket.AF_INET6 if ":" in host else socket.AF_INET)
        self.port = self.sock.getsockname()[1]
        self.thread = threading.Thread(target=self.serve, daemon=True)
        self.thread.start()

    def serve(self):
        while True:
            c, _ = self.sock.accept()
            if not self.up:
                return c.close()
            threading.Thread(target=self.one, args=(c,), daemon=True).start()

    def one(self, c):
        self.open.add(c)
        try:
            head = b""
            while b"\r\n\r\n" not in head:
                got = c.recv(65536)
                if not got:
                    return
                head += got
            line, rest = head.split(b"\r\n", 1)
            method, target, version = line.decode().split(" ")
            u = urllib.parse.urlsplit(target if method != "CONNECT" else "//" + target)
            self.targets.append(f"{u.hostname}:{u.port or 80}")
            if method == "CONNECT" or u.hostname not in ("fixture.test", "127.0.0.1"):
                c.sendall(b"HTTP/1.1 502 Not here\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                return
            time.sleep(0.5)  # long enough for the connection to be seen (proxied)
            s = socket.create_connection(("127.0.0.1", self.site))
            path = u.path + ("?" + u.query if u.query else "")
            rest = re.sub(rb"(?i)(proxy-)?connection: [^\r]*\r\n", b"", rest)
            s.sendall(f"{method} {path} {version}\r\n{MARK}: 1\r\nConnection: close\r\n".encode() + rest)
            while True:
                got = s.recv(65536)
                if not got:
                    return
                c.sendall(got)
        except OSError:
            pass
        finally:
            self.open.discard(c)
            c.close()

    def stop(self):
        self.up = False
        socket.create_connection((self.host, self.port)).close()  # ends the accept it is in, which outlives a close
        self.thread.join()
        self.sock.close()
        for c in list(self.open):  # and what the browser has open ahead of its next request
            try:
                c.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass


class Instance:
    all = []

    def __init__(self, name, *args, headless=True, **env):
        Instance.all.append(self)
        self.log = TMP / f"{name}.log"
        self.name = name
        self.at = 0
        self.proc = subprocess.Popen([APKSIM, *(["--headless"] if headless else ["--window", "background"]), "--control", "auto", "--timeout", "170", *args, APK],
                                     stdout=self.log.open("w"), stderr=subprocess.STDOUT, env={**os.environ, **env})
        port = self.wait(r"control port (\d+)", 60)
        self.port = int(port[1])
        self.wait(r"FIX resume", 60)

    def text(self):
        return self.log.read_text(errors="replace")

    def wait(self, pattern, seconds=15):
        """The next line that matches, after the last one waited for."""
        end = time.monotonic() + seconds
        while True:
            m = re.compile(pattern).search(self.text(), self.at)
            if m:
                self.at = m.end()
                return m
            if time.monotonic() > end or self.proc.poll() is not None:
                raise AssertionError(f"{self.name}: no {pattern!r} after:\n" + self.text()[self.at:][-3000:])
            time.sleep(0.05)

    def send(self, cmd):
        with socket.create_connection(("127.0.0.1", self.port), timeout=10) as s, s.makefile("rw") as f:
            print(cmd, file=f, flush=True)
            return f.readline().strip()

    def do(self, what, **q):
        # Not the address: `open` is this check's own.
        answer = self.send(f"open fixture-do://{what}?" + urllib.parse.urlencode(q))
        assert answer.startswith("opening"), answer

    def browser_pids(self):
        """This instance's browser: the helper is the JVM's child."""
        rows = [l.split(None, 2) for l in subprocess.run(["ps", "-axo", "pid=,ppid=,command="], capture_output=True, text=True).stdout.splitlines()]
        found, todo = [], [str(self.proc.pid)]
        while todo:
            p = todo.pop()
            for pid, parent, cmd in rows:
                if parent == p:
                    todo.append(pid)
                    if ".apksim-browsers/" in cmd:
                        found.append(pid)
        return found

    def quit(self):
        browser = self.browser_pids()
        self.send("quit")
        assert self.proc.wait(timeout=20) == 0, self.name
        end = time.monotonic() + 10  # the browser writes its cookies and goes
        while any(subprocess.run(["ps", "-p", p], capture_output=True).returncode == 0 for p in browser):
            assert time.monotonic() < end, "the browser outlived its instance"
            time.sleep(0.1)


class Ended:
    """The process of a launch that is not this check's child, as subprocess.Popen has it: how it ended is not known."""

    def __init__(self, pid):
        self.pid = pid

    def poll(self):
        return None if subprocess.run(["ps", "-p", str(self.pid)], capture_output=True).returncode == 0 else 0

    def wait(self, timeout):
        until(lambda: self.poll() is not None, timeout)
        return 0

    def kill(self):
        os.kill(self.pid, signal.SIGKILL)


def instance(env, *args, given=""):
    """`apksim instance ARGS` with these variables."""
    return subprocess.run([APKSIM, "instance", *args], env={**os.environ, **env}, input=given, capture_output=True, text=True, timeout=40)


class Saved(Instance):
    """An instance of `apksim instance`, opened with `start` from a shell that has these variables."""

    def __init__(self, name, iid, **env):
        self.name, self.id, self.env, self.at = name, iid, env, 0
        self.log = Path(env["APKSIM_HOME"]) / "instances" / iid / "log"
        out = instance(env, "start", iid, "--headless")
        assert out.returncode == 0, out.stderr
        until(lambda: self.row()["state"] == "running", 60)
        row = self.row()
        self.port, self.serial, self.proc = row["port"], row["adbSerial"], Ended(row["pid"])
        Instance.all.append(self)
        self.wait(r"FIX resume", 60)

    @staticmethod
    def made(home, **spec):
        out = instance({"APKSIM_HOME": home}, "create", "--json", given=json.dumps({"apk": APK, **spec}))
        assert out.returncode == 0, out.stdout + out.stderr
        made = json.loads(out.stdout)
        return (made[0] if isinstance(made, list) else made)["id"]

    def row(self):
        return json.loads(instance(self.env, "list", "--json", self.id).stdout)[0]


def hits(path, tag=None):
    return [h for h in Site.hits if h[0] == path and (tag is None or h[1] == tag)]


def until(what, seconds=15):
    end = time.monotonic() + seconds
    while not what():
        assert time.monotonic() < end, "timed out"
        time.sleep(0.05)


def visit(i, tag, base):
    i.do("visit", u=f"{base}/visit?t={tag}")
    i.wait(r"opened in this instance's browser")
    until(lambda: hits("/visit", tag))
    i.wait(r"FIX stop")  # behind its page
    assert "hidden=browser" in i.send("sysbars"), i.send("sysbars")
    time.sleep(0.3)  # the answer's cookies
    i.send("back")
    i.wait(r"page was closed")
    i.wait(r"FIX resume")
    return hits("/visit", tag)[-1]


def signin(i, base, back, **q):
    i.do("signin", idp=base, back=back, **q)
    i.wait(r"FIX back " + back.split(":")[0] + " part\n")  # its fragment too
    m = i.wait(r"FIX (resume.*)\n")
    assert m[1] == "resume redirected", f"{i.name}: {m[1]} (the app saw a cancel before its redirect)"
    return i.wait(r"FIX signin (.*)\n")[1]


def together(*jobs):
    out, bad = [None] * len(jobs), []

    def run(n, job):
        try:
            out[n] = job()
        except BaseException as e:
            bad.append(e)
    ts = [threading.Thread(target=run, args=(n, j), daemon=True) for n, j in enumerate(jobs)]
    [t.start() for t in ts]
    while not bad and any(t.is_alive() for t in ts):
        time.sleep(0.02)
    if bad:
        raise bad[0]
    return out


def two_instances(base):
    a = Instance("a1")
    b = Instance("b1")  # after a: it takes the next data slot
    first = together(lambda: visit(a, "a1", base), lambda: visit(b, "b1", base))
    assert first[0][2] == first[1][2] == {}, first
    who_a, who_b = together(lambda: signin(a, base, "test.browser.app:/cb"), lambda: signin(b, base, "https://app.example.test/signed-in"))
    assert who_a.startswith("browser-") and who_b.startswith("browser-") and who_a != who_b, (who_a, who_b)
    print("PASS sign-in: custom scheme and https App Link, state and PKCE checked, no cancel seen by the app")
    # The other redirect in each, and an address of the App Link's host that is not the app's: the page goes on.
    assert together(lambda: signin(a, base, "https://appwild.test/signed-in"), lambda: signin(b, base, "test.browser.app:/cb")) == [who_a, who_b]
    a.do("result", u=base + "/visit?t=res")
    until(lambda: hits("/visit", "res"))
    assert "hidden=browser" in a.send("sysbars")
    a.send("back")
    a.wait(r"FIX result 7 0")
    print("PASS a link opened for a result: cancelled when its page is closed")
    # An address of the app's own, written otherwise than the browser does: opened, not taken for the way back.
    a.do("chrome", u="https://App.Example.Test:443/signed-in")
    a.wait(r"opened in this instance's browser")
    time.sleep(2)
    assert "went back to the app" not in a.text()[a.at:]
    a.send("back")
    a.wait(r"page was closed")
    print("PASS an address the app's own filters take: shown")
    # `home` while a sign-in runs: its way back brings the app to the front again.
    a.do("signin", idp=base, back="test.browser.app:/cb", hold=1)
    a.wait(r"opened in this instance's browser")
    a.send("home")
    assert "hidden=home" in a.send("sysbars"), a.send("sysbars")
    a.wait(r"FIX back test.browser.app part\n")
    assert a.wait(r"FIX (resume.*)\n")[1] == "resume redirected"
    assert a.wait(r"FIX signin (.*)\n")[1] == who_a
    assert "hidden=none" in a.send("sysbars"), a.send("sysbars")
    print("PASS a sign-in that ends after `home`: the app is back in front")
    # A download: cancelled, not written to the user's Downloads.
    name = f"apksim-browser-check-{secrets.token_hex(4)}.bin"
    a.do("visit", u=f"{base}/go?to=/download?name={name}")
    until(lambda: hits("/download"))
    time.sleep(1.5)
    saved = list((Path.home() / "Downloads").glob(name + "*"))
    [f.unlink() for f in saved]
    assert not saved, "a page's download was written to Downloads"
    a.send("back")
    a.wait(r"page was closed")
    print("PASS a page's download: cancelled")
    together(a.quit, b.quit)
    a = Instance("a2")
    b = Instance("b2")
    again = together(lambda: visit(a, "a2", base), lambda: visit(b, "b2", base))
    assert again[0][2] == {"who": who_a, "session": who_a} and again[1][2] == {"who": who_b, "session": who_b}, again
    print("PASS two instances: cookies apart, and kept over a restart")
    together(a.quit, b.quit)
    a = Instance("a3", "--fresh")
    assert visit(a, "a3", base)[2] == {}
    print("PASS --fresh: a new, empty browser")
    # An app that finishes its last activity behind the page: still there for the way back, and gone after the page.
    assert signin(a, base, "test.browser.app:/cb", leave=1).startswith("browser-")
    assert "FIX newintent" not in a.text(), "the first activity had not finished"
    a.do("visit", u=base + "/visit?t=left", leave=1)
    until(lambda: hits("/visit", "left"))
    a.wait(r"FIX stop")
    time.sleep(2)
    assert a.proc.poll() is None, "ended behind its page:\n" + a.text()[-2000:]
    a.send("back")
    assert a.proc.wait(timeout=10) == 0
    print("PASS an app with no activity left: stays while its page is open, and no longer")
    for f in TMP.glob("[ab][123].log"):
        assert not re.search(r"code=|state=|code_challenge", f.read_text()), f"{f.name} has a sign-in's address"
    print("PASS no sign-in address in the logs")


def streamed(base):
    """A frame stream while a page is over the app: what is shown next reaches it, the watch's own face or the app."""
    i = Instance("w1", "--device", "watch", "--launcher", APKSIM_HOME=str(TMP / "state6"))  # its data slot is none of two_instances
    got = [0]
    with socket.create_connection(("127.0.0.1", i.port)) as s:
        s.sendall(b"stream\n")

        def drain():
            try:
                while data := s.recv(1 << 16):
                    got[0] += len(data)
            except OSError:
                pass
        threading.Thread(target=drain, daemon=True).start()

        def still():
            """Waits until nothing has come for a second, and says how much has."""
            seen, at, end = got[0], time.monotonic(), time.monotonic() + 15
            while time.monotonic() - at < 1:
                assert time.monotonic() < end, "the stream is never still"
                time.sleep(0.05)
                if got[0] != seen:
                    seen, at = got[0], time.monotonic()
            return seen
        i.do("visit", u=f"{base}/visit?t=w1")
        i.wait(r"FIX stop")
        assert "hidden=browser" in i.send("sysbars"), i.send("sysbars")
        before = still()
        i.send("home")
        assert i.send("launcher") == "face", i.send("launcher")
        until(lambda: got[0] > before + 1000)
        i.send("resume")
        i.wait(r"FIX resume")
        i.do("signin", idp=base, back="test.browser.app:/cb", hold=1)
        i.wait(r"opened in this instance's browser")
        until(lambda: "hidden=browser" in i.send("sysbars"))
        before = still()
        i.wait(r"FIX resume redirected\n")
        until(lambda: got[0] > before + 1000)
    i.quit()
    print("PASS a frame stream: the watch's face after a page, and the app after a sign-in")


def tab(base):
    """An instance started for a tab (apksim serve): a link from before the tab watches waits for it."""
    t = Instance("tab", "--jvm", "-Dapksim.linksToTab=true", APKSIM_HOME=str(TMP / "state3"))
    t.do("visit", u=base + "/visit?t=tab")
    time.sleep(1)
    with socket.create_connection(("127.0.0.1", t.port), timeout=10) as s, s.makefile("rw") as f:
        print("hostwatch", file=f, flush=True)
        assert [f.readline().strip(), f.readline().strip()] == ["ok hostwatch", f"o {base}/visit?t=tab"]
    assert "own browser" not in t.text() and not hits("/visit", "tab") and not t.browser_pids()
    t.quit()
    print("PASS an instance started for a tab: an early link waits for it, no browser")


def proxied(base, site_port):
    proxy = Proxy(site_port)
    home = {"APKSIM_HOME": str(TMP / "state2")}  # beside the other two
    p = Instance("proxy", **home, APKSIM_BROWSER_PROXY=f"http://127.0.0.1:{proxy.port}")
    seen, stop = set(), threading.Event()

    def watch():
        while not stop.is_set():
            pids = p.browser_pids()
            if pids:
                out = subprocess.run(["lsof", "-nP", "-a", "-i", "-p", ",".join(pids)], capture_output=True, text=True).stdout
                seen.update((l.split()[7], l.split("->")[1].split(" ")[0]) for l in out.splitlines() if "->" in l)  # (TCP or UDP, to)
    w = threading.Thread(target=watch, daemon=True)
    w.start()
    assert visit(p, "p1", "http://fixture.test")[3]  # a name only the proxy knows
    assert visit(p, "p2", base)[3]  # loopback too
    who = signin(p, base, "test.browser.app:/cb")
    assert who.startswith("browser-")
    assert all(h[3] for h in Site.hits if h[1] in ("p1", "p2")), "a request went around the proxy"
    # A site the app takes part of: the page goes there from elsewhere on it, and stays when it was there already.
    p.do("chrome", u="http://fixture.test/app/one?t=stays")
    p.wait(r"opened in this instance's browser")
    until(lambda: hits("/app/two", "stays"))
    time.sleep(1)
    assert "went back to the app" not in p.text()[p.at:]
    p.send("back")
    p.wait(r"page was closed")
    p.do("visit", u="http://fixture.test/go?to=/app/two%23part")
    p.wait(r"FIX back http part\n")
    print("PASS a site the app takes part of: back to the app from the rest of it, and no way back from its own part")
    proxy.stop()
    p.do("visit", u=base + "/visit?t=dead")
    p.wait(r"opened in this instance's browser")
    time.sleep(3)
    assert not hits("/visit", "dead"), f"fetched with the proxy down: {hits('/visit', 'dead')}"
    p.send("back")
    p.wait(r"page was closed")
    stop.set()
    w.join()
    # Chromium connects a UDP socket there to learn whether this Mac has IPv6, which sends nothing (browser.md).
    seen.discard(("UDP", "[2001:4860:4860::8888]:443"))
    assert seen == {("TCP", f"127.0.0.1:{proxy.port}")}, f"connections seen, not only to the proxy: {seen}"
    p.quit()
    print(f"PASS proxy: {len(proxy.targets)} requests through it, every connection seen was to it, none with it down")
    bad = Instance("badproxy", **home, APKSIM_BROWSER_PROXY="direct://")
    bad.do("visit", u=base + "/visit?t=bad")
    bad.wait(r"could not be opened.*proxy")
    assert not hits("/visit", "bad")
    bad.quit()
    print("PASS a proxy that is not one: refused")


def ipv6(base, site_port, name, written):
    """A proxy at an IPv6 address, however it is written: pages come through it, and none with it down."""
    proxy = Proxy(site_port, "::1")
    p = Instance(name, APKSIM_HOME=str(TMP / "state2"), APKSIM_BROWSER_PROXY=f"http://[{written}]:{proxy.port}")
    assert visit(p, name, "http://fixture.test")[3]  # a name only the proxy knows
    assert visit(p, name + "-own", base)[3], "a request went around the proxy"
    proxy.stop()
    p.do("visit", u=f"{base}/visit?t={name}-dead")
    p.wait(r"opened in this instance's browser")
    time.sleep(3)
    assert not hits("/visit", name + "-dead"), f"fetched with the proxy down: {hits('/visit', name + '-dead')}"
    p.quit()
    print(f"PASS a proxy at [{written}]: requests through it, none with it down")


def saved(base, site_port):
    """`apksim instance start` from a shell with a proxy: that launch's browser has it, and only that launch's."""
    proxy, home = Proxy(site_port), str(TMP / "state7")
    env = {"APKSIM_HOME": home, "APKSIM_BROWSER_PROXY": f"http://127.0.0.1:{proxy.port}"}
    iid = Saved.made(home, adb=False)
    one = Saved("saved1", iid, **env)
    assert visit(one, "i1", base)[3], "a request went around the proxy"
    proxy.stop()
    one.do("visit", u=base + "/visit?t=i-dead")
    one.wait(r"opened in this instance's browser")
    time.sleep(3)
    assert not hits("/visit", "i-dead"), f"fetched with the proxy down: {hits('/visit', 'i-dead')}"
    one.send("back")
    one.wait(r"page was closed")
    one.quit()
    out = instance({**env, "APKSIM_BROWSER_PROXY": "direct://"}, "start", iid, "--headless")
    assert out.returncode == 1 and "APKSIM_BROWSER_PROXY" in out.stderr and "direct:" not in out.stderr, out
    two = Saved("saved2", iid, APKSIM_HOME=home)
    assert not visit(two, "i2", base)[3], "the second launch has the first one's proxy"
    two.quit()
    print("PASS a saved instance: the browser keeps to the proxy of the shell that started it, for that launch, and a wrong one opens nothing")


def standby(base, site_port):
    """One launch's proxy is not the next one's, which a standby that the first started becomes."""
    proxy = Proxy(site_port)
    home = {"APKSIM_HOME": str(TMP / "state4"), "APKSIM_STANDBY": "1"}
    try:
        one = Instance("standby1", **home, APKSIM_BROWSER_PROXY=f"http://127.0.0.1:{proxy.port}")
        assert visit(one, "s1", base)[3]
        root = Path(APKSIM).parent
        sock = subprocess.run([root / "work/runtime/apksim-client", "sock", f"{root}:{home['APKSIM_HOME']}", ""], capture_output=True, text=True).stdout.strip()
        until(lambda: Path(sock).exists(), 60)
        one.quit()
        two = Instance("standby2", **home)
        assert "apksim-client" in subprocess.run(["ps", "-o", "command=", "-p", str(two.proc.pid)], capture_output=True, text=True).stdout, "not a warm launch"
        assert not visit(two, "s2", base)[3], "the second launch has the first one's proxy"
        two.quit()
        print("PASS a launch's proxy: not the next launch's")
    finally:
        proxy.stop()


def no_network(base):
    """--no-network: a browser, this instance's or the Mac's, would be the way around it. Nothing opens, and it says so."""
    home = {"APKSIM_HOME": str(TMP / "state5")}
    for i in together(lambda: Instance("nonet1", "--no-network", **home), lambda: Instance("nonet2", "--no-network", headless=False, **home)):
        for what, q in (("visit", {"u": base + "/visit?t=nonet"}), ("chrome", {"u": base + "/visit?t=nonet"}), ("result", {"u": base + "/visit?t=nonet"}),
                        ("signin", {"idp": base, "back": "test.browser.app:/cb"}), ("visit", {"u": "mailto:someone@example.test"})):
            i.do(what, **q)
            i.wait(r"FIX result 7 0" if what == "result" else r"link not opened: --no-network")
        time.sleep(1.5)
        assert not hits("/visit", "nonet") and not i.browser_pids()
        assert not re.search(r"opened (on the Mac|in this instance)|code_challenge", i.text())
        i.quit()
    print("PASS --no-network, with and without a window: no link, sign-in or mail address opens anything, and the log says why")


def boxed(kind):
    """An app that starts the engine's program itself, its sandbox off: --no-network's is around it all the same.

    The page asks for this check's server on loopback, at the Mac's own address on its network and by the Mac's .local
    name, and has WebRTC send to a STUN server. Outside the sandbox they arrive, so the check would see them inside.
    """
    row = [r.split("\t") for r in (Path(APKSIM).parent / "scripts/browser-engine.tsv").read_text().splitlines() if r.startswith(kind)][0]
    exe = Path.home() / ".apksim-browsers" / f"{kind}-{row[1]}" / row[6]
    got = []

    class Here(http.server.BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            got.append(self.path[1:])
            self.send_response(200)
            self.send_header("Content-Length", "0")
            self.end_headers()
    server = http.server.ThreadingHTTPServer(("", 0), Here)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    stun = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    stun.bind(("", 0))

    def packets():
        while True:
            stun.recvfrom(2048)
            got.append("udp")
    threading.Thread(target=packets, daemon=True).start()
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            s.connect(("192.0.2.1", 9))  # sends nothing: which address it would send from
            own = s.getsockname()[0]
        except OSError:
            own = "127.0.0.1"
    hosts = {"loopback": "127.0.0.1", "own": own, "name": socket.gethostname().split(".")[0] + ".local"}
    port = stun.getsockname()[1]
    state = TMP / f"state-{kind}"
    (state / "tmp").mkdir(parents=True, exist_ok=True)
    page = state / "tmp/page.html"
    page.write_text("<script>"
                    + "".join(f"fetch('http://{h}:{server.server_port}/{k}', {{mode: 'no-cors'}}).catch(() => 0);" for k, h in hosts.items())
                    + f"const p = new RTCPeerConnection({{iceServers: [{{urls: ['stun:127.0.0.1:{port}', 'stun:{own}:{port}']}}]}});"
                    + "p.createDataChannel('x'); p.createOffer().then(o => p.setLocalDescription(o)); console.log('the page ran');</script>")

    def run(way, enough, *command, **env):
        """What came, and whether the page ran: until ENOUGH came, else for 4 s after the page did what it does."""
        got.clear()
        cmd = (f"'{exe}' --headless --no-sandbox --use-mock-keychain --enable-logging=stderr --user-data-dir='{state}/tmp/{way}'"
               f" 'file://{page}'")
        log = TMP / f"engine-{kind}-{way}.log"
        p = subprocess.Popen([*command, *([] if env else [cmd])], env={**os.environ, "APKSIM_HOME": str(state), **{k: cmd for k in env}},
                             stdout=log.open("w"), stderr=subprocess.STDOUT, start_new_session=True)
        ran, end = None, time.monotonic() + 40
        while p.poll() is None and time.monotonic() < (ran + 4 if ran else end) and not enough <= set(got):
            if not ran and "the page ran" in log.read_text(errors="replace"):
                ran = time.monotonic()
            time.sleep(0.05)
        try:
            os.killpg(p.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        p.wait()
        return set(got), ran
    out, _ = run("outside", {"loopback", "udp"}, "/bin/bash", "-c")
    assert {"loopback", "udp"} <= out, f"the {kind} engine outside the sandbox: {out}"
    inside, ran = run("inside", {"all of it"}, APKSIM, "--no-network", APK, APKSIM_SANDBOX_TEST=True)
    assert not inside, f"the {kind} engine under --no-network reached: {inside}"
    print(f"PASS --no-network, the {kind} engine started by the app itself: {'its page ran and' if ran else 'it does not start;'} nothing came"
          f" ({', '.join(sorted(out))} outside it)")


def main():
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Site)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    port = server.server_port
    base = f"http://127.0.0.1:{port}"
    try:
        together(lambda: two_instances(base), lambda: proxied(base, port),
                 lambda: ipv6(base, port, "six", "::1"), lambda: ipv6(base, port, "six-long", "0:0:0:0:0:0:0:1"), lambda: saved(base, port), lambda: tab(base), lambda: streamed(base), lambda: standby(base, port), lambda: no_network(base), lambda: boxed("window"))
    finally:
        for p in Instance.all:
            if p.proc.poll() is None:
                p.proc.kill()
        subprocess.run([APKSIM, "--stop-standbys"], env={**os.environ, "APKSIM_HOME": str(TMP / "state4")}, capture_output=True)
    print("browser-check: all passed")


if __name__ == "__main__":
    main()
