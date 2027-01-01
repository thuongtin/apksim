#!/usr/bin/env python3
"""The driving half of webview-engine-check.sh: a local site, a proxy, and the instances."""
import http.server
import importlib.util
import json
import os
import re
import secrets
import shutil
import signal
import socket
import ssl
import subprocess
import threading
import time
import urllib.parse
import zipfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("browser_check", Path(__file__).with_name("browser-check.py"))
bc = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bc)
APKSIM, APK, TMP, MARK = bc.APKSIM, bc.APK, bc.TMP, bc.MARK

HEAD = "<!doctype html><meta name=viewport content='width=device-width,initial-scale=1'>"
MEMORY = "Sec-CH-Device-Memory, Device-Memory"
CORES = ",".join(["8,8,Linux aarch64"] * 3)  # the default device's
PAGES = {
    "/": "<title>Root</title><a id=again href='/?x=1'>again</a>",
    "/left": "<title>Left</title><script>addEventListener('beforeunload', () => App.note('left ' + App.add(1, 2)))</script>",
    "/one": "<title>One</title><body style='margin:0;background:#102030'>",
    "/two": "<title>Two</title><a id=a href=/one>one</a>",
    "/links": "<title>Links</title><style>a{display:block;height:60px}</style><a id=taken href=/taken>a</a><a id=scheme href='other.app:/x?y=1'>b</a>"
              "<a id=moved href=/moved>c</a><a id=nobody href='nobody:/x'>e</a><a id=blank target=_blank href=/popup>d</a>",
    "/popup": "<title>Popup</title><script>App.note('popup ' + App.add(1, 1) + ' ' + !!window.opener); setTimeout(() => window.close(), 300)</script>",
    "/long": "<title>Long</title><body style='margin:0'><div style='height:900px;background:#ff0000'></div><div style='height:4000px;background:#0000ff'></div>",
    "/form": "<title>Form</title><input id=f><textarea id=t></textarea><input id=p type=password><br>"
             "<select id=s><option>red<option>green</select><br><input id=u type=file accept='.txt'><script>"
             "s.onchange = () => App.note('s=' + s.value); u.onchange = async () => App.note('u=' + u.files[0].name + ' ' + await u.files[0].text());"
             "t.addEventListener('input', () => App.slow(40));"  # keys come while the page waits for the app
             "for (const e of document.querySelectorAll('#f,#t,#p')) e.oninput = () => App.note(e.id + '=' + e.value);"
             "f.onkeydown = e => { if (e.key === 'Enter') App.note('enter ' + f.value); }</script>",
    "/bridge": """<title>Bridge</title><script>
        const r = [], t = f => { try { r.push(f()); } catch (e) { r.push('threw ' + e.message); } };
        t(() => App.add(2, 40)); t(() => App.echo('ti\\u1ebfng Vi\\u1ec7t \\ud83d\\ude00 "q" <b>')); t(() => App.echo('x'.repeat(200000)).length);
        t(() => App.echo(null)); t(() => App.join(['a', 'b'])); t(() => App.thread()); t(() => App.fail()); t(() => App.inner().name());
        t(() => typeof App.hidden); t(() => window.prompt('ask', 'me')); t(() => window.confirm('sure')); t(() => { alert('hello'); return 'alerted'; });
        App.note(JSON.stringify(r));</script>""",
    "/fetch": "<title>Fetch</title><script>fetch('/from-app').then(async r => App.note([r.status, r.headers.get('X-From'), await r.text()].join('|')))</script>",
    "/store": "<title>Store</title><script>const old = localStorage.getItem('k') || 'none'; if (old === 'none') localStorage.setItem('k', location.search);"
              "App.note('store ' + old + ' ' + document.cookie.split('; ').sort().join(' '))</script>",
    "/holder": "<title>Holder</title><script>onmessage = e => App.note('frame ' + e.data)</script>"
               "<body><script>document.body.append(Object.assign(document.createElement('iframe'), {src: decodeURIComponent(location.search.slice(1)) + '/inner'}))</script>",
    "/inner": "<script>const old = localStorage.getItem('k') || 'none'; localStorage.setItem('k', 'kept'); parent.postMessage(old, '*')</script>",
    "/field": "<style>*{margin:0;border:0;padding:0}input{display:block;width:100%;height:80px}</style><input id=f><script>"
              "f.value = 'in ' + location.search.slice(1); f.oninput = () => App.note('field=' + f.value)</script>",
    "/fields": "<title>Fields</title><style>iframe,#shade{display:block;width:300px;height:80px;border:0}</style>"
               "<iframe id=near src=/field?near></iframe><div id=shade></div><script>"
               "document.body.append(Object.assign(document.createElement('iframe'), {id: 'far', src: decodeURIComponent(location.search.slice(1)) + '/field?far'}));"
               "const i = document.createElement('input'); i.value = 'in shade'; i.style = 'width:300px;height:80px';"
               "i.oninput = () => App.note('field=' + i.value); shade.attachShadow({mode: 'open'}).append(i)</script>",
    "/shelf": "<title>Shelf</title><script>document.write(`<script src='/book${location.search}'><\\/script>`)</script>",
    # Every place where a script runs, and the two kinds of worker that other pages share.
    "/cores": "<title>Cores</title><script>(async () => { const n = navigator, got = [[n.hardwareConcurrency, n.deviceMemory, n.platform]], next = (on, f) => new Promise(k => { on.onmessage = e => k(e.data); f(); });"
              "const s = new SharedWorker('/worker'); got.push(await next(s.port, () => 0)); await navigator.serviceWorker.register('/worker');"
              "const r = await navigator.serviceWorker.ready; got.push(await next(navigator.serviceWorker, () => r.active.postMessage(0)));"
              "App.note('cores ' + got.join()) })()</script>",
    "/desktop": "<title>Desktop</title><meta name=viewport content='width=1200'>",
    "/jar": "<title>Jar</title><script>document.cookie = 'mine=1'; App.note('jar ' + document.cookie)</script>",
    "/leaky": "<title>Leaky</title><script>(async () => { const c = new RTCPeerConnection({iceServers: [{urls: 'stun:127.0.0.1:9'}]}), all = [];"
              "c.onicecandidate = e => { if (e.candidate) all.push(e.candidate.candidate); }; c.createDataChannel('x');"
              "await c.setLocalDescription(await c.createOffer()); setTimeout(() => App.note('ice ' + all.length), 1500); })()</script>",
}


class Site(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    hits, hops = [], []  # (path, query, headers)

    def log_message(self, *a):
        pass

    def answer(self, code, body="", **headers):
        body = body.encode()
        self.send_response(code)
        headers.setdefault("Content_Type", "text/html; charset=utf-8")
        for k, v in headers.items():
            for one in v if isinstance(v, list) else [v]:
                self.send_header(k.replace("_", "-"), one)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_OPTIONS(self):
        self.do_GET()

    def do_POST(self):
        self.do_GET(self.rfile.read(int(self.headers["Content-Length"])).decode())

    def do_GET(self, posted=None):
        u = urllib.parse.urlsplit(self.path)
        Site.hits.append((u.path, u.query, dict(self.headers)))
        if u.path == "/hop":  # /hop?NAME&A&B&C: on to A, which is sent on to B, and so on; each says who sent it
            name, *on = u.query.split("&")
            Site.hops.append((name, self.command, self.headers["Host"], self.headers.get("Referer")))
            cors = dict(Access_Control_Allow_Origin="*", Access_Control_Allow_Headers="*", Accept_CH=MEMORY)
            if on and self.command != "OPTIONS":
                return self.answer(307, Location=f"{urllib.parse.unquote(on[0])}/hop?" + "&".join([name, *on[1:]]), **cors)
            return self.answer(200, "", **cors)
        if u.path == "/moved":
            self.answer(302, Location="/taken-away" if "taken" in u.query else "/one?moved")
        elif u.path == "/leave":
            self.answer(302, Location=("nobody" if u.query else "other.app") + ":/back?code=1#part")
        elif u.path == "/visit":
            who = "id-" + secrets.token_hex(3)
            cookies = [] if "who=" in (self.headers.get("Cookie") or "") else [f"who={who}; Max-Age=86400; Path=/", "secret=1; HttpOnly; Path=/"]
            self.answer(200, HEAD + "<title>Visit</title>", Set_Cookie=cookies)
        elif u.path == "/embeds":
            self.answer(200, HEAD + f"<title>Embeds</title><img src='{urllib.parse.unquote(u.query)}/third'>")
        elif u.path == "/third":
            self.answer(200, "", Content_Type="image/png", Set_Cookie=["third=1; SameSite=None; Secure; Path=/", "apart=1; SameSite=None; Secure; Path=/; Partitioned"])
        elif u.path == "/book":
            self.answer(200, "App.note('book')", Content_Type="text/javascript", Cache_Control="max-age=600")
        elif u.path == "/worker":
            self.answer(200, "const n = navigator, say = [n.hardwareConcurrency, n.deviceMemory, n.platform];"  # the script's first line
                             "onconnect = e => e.ports[0].postMessage(say);"
                             "onmessage = e => e.source.postMessage(say)", Content_Type="text/javascript")
        elif u.path == "/cores":
            self.answer(200, HEAD + PAGES[u.path], Accept_CH=MEMORY)
        elif u.path == "/keep":
            self.answer(200, HEAD + "<title>Keep</title>", Cache_Control="max-age=600")
        elif u.path == "/post":
            self.answer(200, HEAD + f"<title>{self.command} {posted}</title>")
        elif u.path == "/file":
            self.answer(200, "data", Content_Type="application/x-thing", Content_Disposition="attachment; filename=thing.bin")
        elif u.path == "/auth":
            self.answer(200, "<title>In</title>") if self.headers.get("Authorization") else self.answer(401, WWW_Authenticate='Basic realm="r"')
        elif u.path in PAGES:
            self.answer(200, HEAD + PAGES[u.path])
        else:
            self.answer(404, "<title>No</title>")


def lines(text):
    return re.findall(r"^FIX (.*)$", text, re.M)


class App(bc.Instance):
    def __init__(self, name, *args, **env):
        self.home = env.get("APKSIM_HOME", os.environ["APKSIM_HOME"])
        super().__init__(name, *args, **env)

    def web(self, what, a=None, b=None):
        q = {k: v for k, v in (("a", a), ("b", b)) if v is not None}
        answer = self.send(f"open fixture-web://{what}?" + urllib.parse.urlencode(q, quote_via=urllib.parse.quote))
        assert answer.startswith("opening"), answer

    def load(self, url, b=None):
        """Loads it, and what the app heard until it was finished."""
        self.web("load", url, b)
        return self.finished()

    def finished(self):
        at = self.at
        self.wait(r"FIX finished .*\n")
        return [l for l in lines(self.text()[at:self.at]) if l != "resume"]

    def script(self, js):
        self.web("script", js)
        return json.loads(self.wait(r"FIX value (.*)\n")[1])

    def tap_on(self, id):
        # density 2, below the status bar
        x, y = json.loads(self.script(f"(() => {{ const r = document.getElementById('{id}').getBoundingClientRect(); return JSON.stringify([r.x + 5, r.y + r.height / 2]) }})()"))
        assert "ok" in self.send(f"tap {round(x * 2)} {round(y * 2) + 48}")

    def pixel(self, x, y):
        self.web("pixel", x, y)
        return self.wait(r"FIX pixel (.*)\n")[1]

    def shows(self, x, y, color):
        end = time.monotonic() + 5
        while (now := self.pixel(x, y)) != color:
            assert time.monotonic() < end, f"{self.name}: {now} at {x},{y}, not {color}"

    def cleared(self):
        """What the app cleared is gone: the list of sites has nothing left to clear."""
        bc.until(lambda: not any(re.search("^-", f.read_text(), re.M) for f in Path(self.home).glob("cache/data/*/*.device/webview-storage")))

    def where(self):
        self.web("where")
        return self.wait(r"FIX where (.*)\n")[1]


class Kept(App, bc.Saved):
    """The same of a saved instance."""

    def __init__(self, name, iid, **env):
        self.home = env["APKSIM_HOME"]
        bc.Saved.__init__(self, name, iid, **env)

    def again(self):
        """It started over: maybe another process, on another port."""
        bc.until(lambda: self.row()["state"] == "running", 60)
        row = self.row()
        self.port, self.proc = row["port"], bc.Ended(row["pid"])


def same(got, want):
    assert got == want, f"\n got  {got}\n want {want}"


def loading(a, base, tls):
    assert not a.browser_pids(), "an engine before any page"
    same(a.load(base + "/one"), ["started /one", "title One", "visible /one", "finished /one"])
    a.shows(400, 400, "ff102030")
    a.load(base + "/two", "from the app")
    same(Site.hits[-1][2].get("X-App") or [h for h in Site.hits if h[0] == "/two"][-1][2].get("X-App"), "from the app")
    a.web("post", base + "/post", "a=1&b=2")
    assert "title POST a=1&b=2" in a.finished()
    a.web("data", "text/html", "<title>Data</title><p>data</p>")
    assert "title Data" in a.finished()
    a.web("base", base + "/base/page.html", "<title>B</title><script>document.title = location.pathname + ' ' + origin</script>")
    assert f"title /base/page.html {base}" in a.finished()
    a.web("base64", base + "/base64", "PHRpdGxlPg==")  # left as it is, whatever the app says of it: only a data: base is decoded
    a.finished()
    same(a.script("document.body.textContent"), "PHRpdGxlPg==")
    a.load("file:///android_asset/page.html")
    same(a.script("getComputedStyle(document.getElementById('p')).color"), "rgb(1, 2, 3)")
    print("PASS loading: callbacks in order, the picture, headers, POST, data, a base address, assets")

    got = a.load(base + "/nothing-here")
    assert "httperror 404 GET /nothing-here" in got, got
    a.web("post", base + "/nothing-here", "a=1")
    got = a.finished()
    assert "httperror 404 POST /nothing-here" in got, got
    with socket.create_server(("127.0.0.1", 0)) as s:
        nobody = s.getsockname()[1]
    got = a.load(f"http://127.0.0.1:{nobody}/closed")
    assert "error -6 net::ERR_CONNECTION_REFUSED /closed" in got, got
    got = a.load(tls + "/one")
    assert "sslerror 3" in got and "title One" not in got, got
    a.web("trust")
    got = a.load(tls + "/one")
    assert "sslerror 3" in got and "title One" in got, got
    a.web("load", base + "/file")
    a.wait(r"FIX download attachment; filename=thing.bin application/x-thing 4\n")
    print("PASS errors: 404, a refused connection, a certificate refused and taken; a download")


def console_objects(base):
    """`webconsole`: what an object a page's console took held, in the log. Off unless the control channel says so."""
    def quiet(a, mark):
        a.script("console.error({%s: 1}), 1" % mark)
        a.script("console.log('after %s'), 1" % mark)
        bc.until(lambda: '"after %s"' % mark in a.text())
        assert '{"%s"' % mark not in a.text(), a.text()[-3000:]

    a = App("console", APKSIM_HOME=str(TMP / "state12"))
    same(a.send("logcat on"), "ok")
    a.load(base + "/one")
    quiet(a, "fresh")
    same([a.send("webconsole"), a.send("webconsole errors")], ["usage: webconsole off|errors|all", "ok"])
    a.script("console.log({calm: 1}), console.error('why', {code: 7, inner: {list: [1, 'x']}}, 5), console.warn({warned: 1}),"
             "console.assert(false, {held: 1}), console.error(new Error('plain')), Promise.reject({rejected: 1}), 1")
    has = lambda *all: bc.until(lambda: not [x for x in all if not re.search(x, a.text())])  # in whatever order they come
    has(r'console\(1\) argument 1: \{"code":7,"inner":\{"list":\[1,"x"\]\}\}\n', *(r'argument 0: \{"%s":1\}\n' % k for k in ("warned", "held", "rejected")))
    same(a.send("webconsole all"), "ok")
    a.script("var loop = {}; loop.me = loop; console.log({loud: 'x'.repeat(9000)}, loop), 1")
    a.script("console.log(function big() { return '" + "y" * 9000 + "'; }), 1")
    has(r'console\(1\) argument 0: \{"loud":"x{8183}\n', r"console\(1\) argument 1: not JSON: TypeError", r"argument 0: function big\(\) \{ return 'y{8167}\n")
    said = a.text()
    # an Error's words are in its line already, and JSON has none of them
    assert '"why Object 5"' in said and '{"calm"' not in said and "argument 0: {}" not in said, said[-3000:]  # the console's own line is as it was
    same(a.send("webconsole off"), "ok")
    quiet(a, "off")
    # a page does not turn it on: the control channel takes no HTTP (this page's site is on loopback too, so it gets there)
    a.script("fetch('http://127.0.0.1:%d/', {method: 'POST', mode: 'no-cors', body: 'webconsole all\\n'}).catch(e => 0);"
             "try { new WebSocket('ws://127.0.0.1:%d/webconsole%%20all'); } catch (e) {} 1" % (a.port, a.port))
    time.sleep(1)
    quiet(a, "page")
    # the app started again, in this process and in a new one over the same data, starts with it off
    same(a.send("webconsole all"), "ok")
    assert a.send("restart").startswith("ok"), a.text()[-500:]
    a.wait(r"FIX resume")
    a.load(base + "/one")
    quiet(a, "again")
    same(a.send("webconsole all"), "ok")
    a.quit()
    a = App("console-2", APKSIM_HOME=str(TMP / "state12"))
    same(a.send("logcat on"), "ok")
    a.load(base + "/one")
    quiet(a, "next")
    a.quit()
    print("PASS console: an object's contents for the levels asked, off at every start, and no page turns it on")


def scripts(a, base):
    a.load(base + "/bridge")
    said = [json.loads(l[5:]) for l in lines(a.text()) if l.startswith("note [")][-1]
    same(said, [42, 'tiếng Việt 😀 "q" <b>', 200000, None, "a+b", "JavaBridge false",
                "threw Java exception was raised during method invocation", "inner", "undefined", "askme!", False, "alerted"])
    assert "alert hello" in lines(a.text())
    same(a.script("({a: [1, 'x'], b: null})"), {"a": [1, "x"], "b": None})
    same(a.script("undefined"), None)
    a.load(base + "/fetch")
    a.wait(r"FIX note 201\|app\|made by the app\n")
    assert "intercept GET false false null null" in lines(a.text())
    a.web("post", base + "/from-app", "a=1")
    assert "intercept POST true false application/x-www-form-urlencoded null" in a.finished()
    assert "intercept GET true false null from the app" in a.load(base + "/from-app", "from the app")
    # What the app changes behind an open page holds for the next one, though the page goes there by itself.
    a.load(base + "/one")
    for on, there in (("true", "object object"), ("false", "undefined undefined")):
        a.web("face", on)
        a.web("domstorage", on)
        a.wait("FIX domstorage")
        a.web("script", "location.href = '/two?" + on + "'")
        a.finished()
        same(a.script("typeof window.Late + ' ' + (window.localStorage ? 'object' : 'undefined')"), there)
    a.web("domstorage", "true")
    a.load(base + "/desktop")
    narrow = a.script("innerWidth")
    a.web("wide", "true")
    a.wait("FIX wide")
    bc.until(lambda: a.script("innerWidth") == 1200)
    a.web("wide", "false")
    a.wait("FIX wide")
    bc.until(lambda: a.script("innerWidth") == narrow)
    told = a.script("App.add.toString()")
    # what the page hangs on Object.prototype is no trap of the object's, and nothing replaces or removes a method
    same(a.script("(function() { Object.prototype.get = function() { return 7; }; try { var k = Object.keys(App).indexOf('add') >= 0 && App.hasOwnProperty('add'); Object.defineProperty(App, 'add', {get: function() { return 1; }, configurable: true}); var g = typeof App.add; App.add = 1; var s = typeof App.add, d = delete App.add; Object.setPrototypeOf(App, {z: 1}); return [k, g, s, d, typeof App.add, App.add(2, 3)].join(' '); } finally { delete Object.prototype.get; } })()"), "true function function true function 5")
    # a page that tries to freeze the app's object and puts a Proxy in front of it: a device refuses the freeze
    same(a.script("(function() { function t(f) { try { f(App); return 'ok'; } catch (e) { return e instanceof TypeError ? 'TypeError' : 'other'; } } var f = [t(Object.freeze), t(Object.seal), t(Object.preventExtensions), Reflect.preventExtensions(App), Object.isFrozen(App)]; App.extra = 1; var p = new Proxy(App, {get: function(t, k) { return k === 'add' ? function() { return 'wrapped'; } : t[k]; }}); return f.concat([Object.keys(App).indexOf('add') >= 0, p.add(), App.add(2, 3), App.extra]).join(' '); })()"), "TypeError TypeError TypeError false false true wrapped 5 1")
    same(a.script("App.add(2, 3)"), 5)
    assert "secret" in told and not re.search(r"[0-9a-f]{8}", told), told
    a.load(base + "/left")
    a.load(base + "/one")
    bc.until(lambda: re.search(r"FIX note left undefined\n", a.text()))
    print("PASS scripts: the bridge both ways and its types, dialogs, evaluateJavascript, a request the app answers")


def going(a, base):
    a.load(base + "/links")
    a.tap_on("taken")
    a.wait(r"FIX override /taken redirect=false gesture=true main=true\n")
    a.tap_on("scheme")
    a.wait(r"FIX override other.app:/x\?y=1 redirect=false gesture=true main=true\n")
    a.finished()
    time.sleep(0.3)
    same(a.script("document.title"), "Links")
    same(lines(a.text()).count("finished other.app:/x?y=1"), 1)
    a.tap_on("nobody")
    same(a.finished(), ["override nobody:/x redirect=false gesture=true main=true", "started nobody:/x",
                        "error -10 net::ERR_UNKNOWN_URL_SCHEME nobody:/x", "finished nobody:/x"])
    a.tap_on("moved")
    got = a.finished()
    same([l for l in got if not l.startswith(("title", "visible"))], ["override /moved redirect=false gesture=true main=true",
         "override /one?moved redirect=true gesture=true main=true", "started /one?moved", "finished /one?moved"])
    a.web("load", base + "/leave")  # how a sign-in comes back
    a.wait(r"FIX override other.app:/back\?code=1#part redirect=true .*\n")
    a.finished()
    same([l.replace("gesture=true", "").replace("gesture=false", "") for l in a.load(base + "/leave?nobody")],
         ["override nobody:/back?code=1#part redirect=true  main=true", "started nobody:/back?code=1#part",
          "error -10 net::ERR_UNKNOWN_URL_SCHEME nobody:/back?code=1#part", "finished nobody:/back?code=1"])
    time.sleep(0.5)
    same(len(re.findall("finished (nobody|other.app):/back", a.text())), 2)
    a.load(base + "/links")
    a.tap_on("blank")
    a.wait(r"FIX window true\n")
    a.wait(r"FIX note popup 2 (true|false)\n")
    a.wait(r"FIX windowclosed true\n")
    print("PASS going elsewhere: links, other apps' addresses, redirects, a window")
    a.web("destroy")
    a.wait("FIX destroyed")
    for p in ("/one", "/two", "/links"):
        a.load(base + p)
    a.web("back")
    assert "title Two" in a.finished()
    assert a.where().startswith("0 true true One *Two Links; Two;"), a.where()
    a.web("back")
    a.finished()
    a.web("forward")
    a.finished()
    a.load(base + "/fetch")
    assert a.where().startswith("0 true false One Two *Fetch;"), a.where()
    a.web("reload")
    assert "started /fetch" in a.finished()
    print("PASS history: a new view starts empty, back, forward, reload")


def whose(a, base):
    """Which page is the app's own load, whatever the engine writes its address like."""
    def url():
        a.web("url")
        return a.wait(r"FIX url (.*)\n")[1]

    def sent():
        return [h for h in Site.hits if h[0] == "/" and h[1] == "x=1"][-1][2].get("X-App")
    a.load(base + "/two")
    same(a.load(base + "?x=1", "mine"), ["started /?x=1", "title Root", "visible /?x=1", "finished /?x=1"])
    same([sent(), url()], ["mine", "/?x=1"])
    n = len(Site.hits)
    a.web("reload")
    a.finished()
    same([len(Site.hits) > n, sent()], [True, "mine"])
    a.tap_on("again")
    assert "override /?x=1 redirect=false gesture=true main=true" in a.finished()
    same(sent(), "mine")  # a device remembers them by the address
    a.load(base + "?x=1")
    same(sent(), None)
    a.load(base + "/moved")
    same(url(), "/one?moved")
    a.web("twice", base + "/twice", "<title>Second</title><script>App.note('second ' + location.pathname)</script>")
    a.wait(r"FIX note second /twice\n")
    a.finished()
    a.web("script", "location.reload()")
    a.wait(r"FIX note second /twice\n")
    a.finished()
    a.load(base + "/two")
    a.web("back")
    a.wait(r"FIX note second /twice\n")
    a.finished()
    same([url(), [h[0] for h in Site.hits if h[0] == "/twice"]], ["about:blank", []])
    page = "<title>Big</title><script>addEventListener('load', () => App.note('big ' + origin + ' ' + App.add(3, 4) + ' ' + (document.lastChild.outerHTML.length > 3e6)))</script>"
    for kind, shown in (("data", r"data:text/html,<titl\.\.\. 31\d{5}"), ("https://history.test/x", "/x")):
        a.web("big", kind, page)
        a.wait(r"FIX note big null 7 true\n")
        a.finished()
        assert re.fullmatch(shown, url()), url()
        a.load(base + "/two")
        a.web("back")
        a.wait(r"FIX note big null 7 true\n")
        a.finished()
        assert re.fullmatch(shown, url()), url()
    assert "apksim.invalid" not in a.text()
    print("PASS whose page: an address the engine writes otherwise, headers kept by address, two pages of one address, 3 MB of page")


def touching(a, base):
    a.load(base + "/long")
    a.shows(400, 1600, "ffff0000")
    assert "ok" in a.send("swipe 400 1500 400 500")
    end = time.monotonic() + 6
    while (now := int(a.where().split()[0])) < 700:
        assert time.monotonic() < end, now
    time.sleep(1)  # the fling's end
    at = int(a.where().split()[0])
    assert abs(a.script("scrollY") * 2 - at) <= 2, (a.script("scrollY"), at)
    a.web("scroll", 2000)
    a.shows(400, 400, "ff0000ff")
    assert abs(a.script("scrollY") - 1000) <= 1, a.script("scrollY")
    assert a.where().endswith("; 4900"), a.where()
    a.load(base + "/form")
    a.tap_on("f")
    time.sleep(0.3)
    a.send("type hey you")
    a.wait(r"FIX note f=hey you\n")
    assert "unknown" not in a.send("key DEL")
    a.wait(r"FIX note f=hey yo\n")
    assert "unknown" not in a.send("key ENTER")
    a.wait(r"FIX note enter hey yo\n")
    a.tap_on("t")
    time.sleep(0.3)
    a.send("type typed ahead")
    a.wait(r"FIX note t=typed ahead\n")
    erasing(a)
    a.tap_on("p")
    time.sleep(0.3)
    a.send("type s3cret")
    a.wait(r"FIX note p=s3cret\n")
    a.tap_on("s")
    bc.until(lambda: "green" in a.send("nodes"))
    time.sleep(0.3)
    assert a.send("tap-text green").startswith("tapped")
    a.wait(r"FIX note s=green\n")
    time.sleep(0.5)  # the list is gone
    a.tap_on("u")
    a.wait(r"FIX choose 0 \.txt\n")
    a.wait(r"FIX note u=chosen.txt from the app\n")
    time.sleep(0.3)  # the picture of it
    print("PASS touch, fling, scrollTo, the picture at the scroll position, typing, delete, Enter, a list, a file")
    a.load(f"{base}/fields?{urllib.parse.quote(base.replace('127.0.0.1', 'localhost'), safe='')}")
    for id in ("near", "shade", "far"):  # a frame of the same site, a shadow tree, a frame of another site
        a.tap_on(id)
        time.sleep(0.3)
        a.send("key A 1 ctrl")
        a.send("key C 1 ctrl")
        bc.until(lambda: "in " + id in a.send("clipboard"))
        a.send("clipboard set none")
        a.send("key X 1 ctrl")
        a.wait(r"FIX note field=\n")
        bc.until(lambda: "in " + id in a.send("clipboard"))
        a.send("type abc")
        a.wait(r"FIX note field=abc\n")
        a.send("key DPAD_LEFT 1 shift")
        a.web("erase", "1 0")
        a.wait(r"FIX note field=ac\n")
        a.web("erase", "0 0", "x")  # the selection is still there: written over
        a.wait(r"FIX note field=ax\n")
    print("PASS deleteSurroundingText: around the selection, which stays, in any field, a frame and a shadow tree too")
    print("PASS copy and cut: in the field that has the focus, in a frame and a shadow tree too")


def erasing(a):
    """What a keyboard deletes around the cursor, on /form with the textarea in focus: the selection is not part of it, and
    what it writes before and after comes before and after."""
    a.script("document.body.insertAdjacentHTML('beforeend', '<div id=c contenteditable></div><input id=e type=email>')")
    text = "['t', 'e'].includes(document.activeElement.id) ? document.activeElement.value : c.innerText"
    for id, value, start, end, erase, write, left in (
            ("t", "one two three", 4, 7, "3 2", None, "otwohree"), ("t", "one two three", 4, 7, "3 2", "X", "oXhree"),
            ("t", "a\nb\nc", 2, 3, "1 1", "X", "aXc"), ("t", "hello", 2, 3, "2147483647 2147483647", None, "l"),
            ("t", "ab\U0001f600cd", 4, 4, "2 0", None, "abcd"), ("t", "ab\U0001f600cd", 4, 4, "1 1 points", None, "abd"),
            ("t", "ab", 1, 1, "0 0", None, "ab"), ("e", "abcdef", 6, 6, "2 0", None, "abcd"), ("c", "one two three", 4, 7, "3 2", "X", "oXhree"),
            ("t", "one two three", 4, 7, "cut", "X", "one X three"), ("t", "", 0, 0, "mend", "end", "the " * 20 + "end")):
        a.script(f"(() => {{ {id}.focus(); const v = {json.dumps(value)}; if ({id} !== c) {{ {id}.value = v; if ({id} === t) t.setSelectionRange({start}, {end}); }}"
                 f"else {{ c.textContent = v; getSelection().setBaseAndExtent(c.firstChild, {start}, c.firstChild, {end}); }} }})()")
        time.sleep(0.3)
        a.web("erase", erase, write)
        a.wait(r"FIX erase\n")
        until = time.monotonic() + 3
        while (now := a.script(text)) != left:
            assert time.monotonic() < until, f"{value!r}[{start}:{end}] less {erase}: {now!r}, not {left!r}"


def strict(base):
    """An app that lets nothing past the cache, and one whose own code throws."""
    s = App("strict", APKSIM_HOME=str(TMP / "state7"))

    def hits(path, query=""):
        return sum(h[:2] == (path, query) for h in Site.hits)
    s.load(base + "/keep")
    s.load(base + "/two")
    for what, on, off in (("cachemode", 3, -1), ("block", "true", "false")):  # LOAD_CACHE_ONLY, LOAD_DEFAULT
        s.web(what, on)
        s.wait(rf"FIX {what}\n")
        assert "title Keep" in s.load(base + "/keep"), s.text()[-800:]
        same([hits("/keep"), s.script("navigator.onLine")], [1, True])
        s.web("script", f"fetch('/two?{what}').catch(() => App.note('kept from it'))")
        s.wait(rf"FIX error -1 net::ERR_CACHE_MISS /two\?{what}\n")
        assert f"error -1 net::ERR_CACHE_MISS /one?{what}" in s.load(f"{base}/one?{what}"), s.text()[-800:]
        same([hits("/two", what), hits("/one", what)], [0, 0])
        s.load(base + "/from-app")
        same(s.script("document.body.textContent"), "made by the app")
        s.web(what, off)
        s.wait(rf"FIX {what}\n")
        assert "title One" in s.load(f"{base}/one?{what}")
    print("PASS cache only: what is kept is shown, the rest is a cache miss, and the site is asked for nothing")
    # an app's own provider, put in WebViewFactory's field: the next view is made through it, with the client it swaps in
    s.web("hook")
    s.wait(r"FIX hook 1 1\n")
    assert "title Hooked" in s.load(base + "/from-hook"), s.text()[-800:]
    same([hits("/from-hook"), s.script("token + ' ' + App.echo('heard')")], [0, "from the hook heard"])
    s.web("load", "javascript:App.note('answer ' + token)")
    s.wait(r"FIX note answer from the hook\n")
    s.load(base + "/links")  # a window the page opens: its view is found behind the app's provider
    s.tap_on("blank")
    s.wait(r"FIX window true\n")
    s.wait(r"FIX note popup 2 (true|false)\n")
    s.wait(r"FIX windowclosed true\n")
    assert "title Keep" in s.load(base + "/keep"), s.text()[-800:]
    print("PASS an app's own provider in the factory: its views and their clients go through it")
    assert any(l.startswith("error ") for l in s.load(base + "/torn")), s.text()[-800:]
    s.load(base + "/one")
    s.web("load", base + "/throws")
    same(s.proc.wait(20), 10)
    assert re.search(r"FATAL EXCEPTION: main[\s\S]*from the interceptor", s.text()), s.text()[-1500:]
    print("PASS an exception: of the app's shouldInterceptRequest, which ends the app; of its stream, which fails the request")


def framed(a, base):
    """A frame's storage in another site's page is its own, and goes with the rest, WebView or none."""
    other = base.replace("127.0.0.1", "localhost")

    def frame(old):
        a.web("load", f"{base}/holder?{urllib.parse.quote(other, safe='')}")
        same(a.wait(r"FIX note frame (.*)\n")[1], old)
        bc.until(lambda: "FIX finished /holder" in a.text()[a.text().rindex("FIX started /holder"):])
    frame("none")
    frame("kept")
    a.web("origins")
    same(a.wait(r"FIX origins (.*)\n")[1], f"[{base}]")
    a.web("nostorage")
    a.wait(r"FIX nostorage\n")
    a.cleared()
    frame("none")
    a.web("noorigin", other)
    a.wait(r"FIX noorigin\n")
    a.cleared()
    frame("none")
    frame("kept")
    a.web("nostorage-between")
    a.wait(r"FIX nostorage-between\n")
    a.web("origins")
    same(a.wait(r"FIX origins (.*)\n")[1], "[]")
    frame("none")
    print("PASS storage: a frame's too, and cleared with no WebView left")


def books(i, base, who, uncache=False):
    """How often the site has been asked for the script of WHO's /shelf, once the page has been shown again."""
    if uncache:
        i.web("uncache")
        i.wait(r"FIX uncache\n")
    assert "note book" in i.load(f"{base}/shelf?{who}"), i.text()[-800:]
    return sum(h[:2] == ("/book", who) for h in Site.hits)


def again(i, base):
    """What a page stores after its site was cleared goes with the next clearing, though it is the same page."""
    i.load(base + "/one")
    for _ in range(2):
        i.script("localStorage.setItem('k', 'late') || indexedDB.open('late') && 1")
        i.web("nostorage")
        i.wait(r"FIX nostorage\n")
        time.sleep(0.3)
    assert any(l.startswith("note store none") for l in i.load(base + "/store?again")), i.text()[-800:]


def stores(a, b, base):
    ids = []
    for i in (a, b):
        i.load(base + "/visit")
        i.web("cookies", base)
        m = i.wait(r"FIX cookies (.*)\n")[1]
        assert "secret=1" in m, m  # HttpOnly: the app sees it, the page does not
        ids.append(re.search(r"who=(id-\w+)", m)[1])
        i.web("setcookie", base, "app=1; Path=/; Max-Age=900")
        assert "app=1" in i.wait(r"FIX setcookie true (.*)\n")[1]
        i.load(f"{base}/store?{i.name}")
        same(i.text()[:i.at].count(f"FIX note store none app=1 who={ids[-1]}"), 1)
        sent = [h for h in Site.hits if h[1] == i.name][-1][2]["Cookie"]
        assert "app=1" in sent and "secret=1" in sent, sent
    assert ids[0] != ids[1]
    same([books(i, base, i.name[0]) for i in (a, b, a, b)], [1] * 4)
    same([books(a, base, "a", uncache=True), books(a, base, "a")], [2, 2])
    return ids


def redirected(c, base):
    """A page of a site that asked for the memory, sent on to another site: that one is told the page's origin, never its address."""
    page = base + "/cores?token=mine"
    other = base.replace("127.0.0.1", "localhost")
    c.load(page)
    c.wait(r"FIX note cores .*\n")
    here, there = (s.split("//")[1] for s in (base, other))
    asks = {"get": "{}", "post": "{method: 'POST', body: 'x'}", "asked": "{headers: {'X-Mine': '1'}}"}
    to = "&".join(urllib.parse.quote(s, safe="") for s in (base, other, base))
    Site.hops.clear()
    c.script("(async () => { for (const [n, o] of [" + ", ".join(f"['{n}', {o}]" for n, o in asks.items()) +
             f"]) await fetch('/hop?' + n + '&{to}', o).catch(e => App.note(n + ' ' + e)); App.note('hopped') }})(), 1")
    c.wait(r"FIX note hopped\n")
    for name, sent in (("get", ["GET"]), ("post", ["POST"]), ("asked", ["OPTIONS", "GET"])):
        method = sent[-1]
        same([h[1:] for h in Site.hops if h[0] == name],
             [(method, here, page)] * 2 + [(m, there, base + "/") for m in sent] + [(m, here, base + "/") for m in sent])
    print("PASS a request sent on to another site, twice, names the page's origin alone: GET, POST and what is asked before one")


def cookie_rules(base, tls):
    c = App("cookies", APKSIM_HOME=str(TMP / "state4"))
    # What the callbacks were told stands behind the rest: they are posted. Not accepting cookies is about pages alone.
    want = ("rules true / narrow=1; wide=1 / wide=1 / safe=1; narrow=1; wide=1 / narrow=1; wide=1"
            " / year=1; short=1; session=1 / year=1; short=1 true false false true false true / year=1 / after=1")

    def rules():
        c.web("rules", base)
        got = c.wait(r"FIX (rules .*)\n")[1]
        same([sorted(p.split("; ")) for p in re.split(r" / | (?=true|false)", got)],
             [sorted(p.split("; ")) for p in re.split(r" / | (?=true|false)", want)])
    rules()
    # An address that is a Domain attribute (https://.site.test/), as apps copy a sign-in to their other domains.
    c.web("setcookie", "https://.dotted.test/", "early=1; Domain=.dotted.test; Path=/; Secure; HttpOnly")
    c.wait(r"FIX setcookie true ")
    assert not c.browser_pids(), "cookies alone started the engine"
    c.web("agent")
    agent, default, version, device = c.wait(r"FIX agent (.*)\n")[1].split(" | ")
    # An Android WebView on this device, of the version its package has: nothing of the Mac or of the engine.
    same([agent, default], [f"Mozilla/5.0 (Linux; Android {device}; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/{version} Mobile Safari/537.36"] * 2)
    hints = ("(() => { const d = navigator.userAgentData; return d ? [d.platform, d.mobile, d.brands.map(b => b.brand + ' ' + b.version).sort().join()] : null })()")
    major = version.split(".")[0]

    def seen(name):
        c.load(base + "/one?" + name)
        sent = [h for h in Site.hits if h[1] == name][0][2]
        return [sent["User-Agent"], c.script("navigator.userAgent"), sent.get("sec-ch-ua-platform"), c.script(hints)]
    same(seen("agent"), [agent, agent, '"Android"', ["Android", True, f"Android WebView {major},Chromium {major},Not?A_Brand 99"]])
    c.load(base + "/cores")  # of the device, as Runtime.availableProcessors, and not the Mac's
    same(c.wait(r"FIX note cores (.*)\n")[1], CORES)
    redirected(c, base)
    # The engine has both, the one from before it started and one set while it runs.
    c.web("setcookie", "https://.dotted.test/", "late=1; Path=/")
    c.wait(r"FIX setcookie true ")
    c.web("cookies", "https://www.dotted.test/list")
    same(sorted(c.wait(r"FIX cookies (.*)\n")[1].split("; ")), ["early=1", "late=1"])
    c.web("say", "mine/1")  # the app's own name goes as it is, and nothing says WebView beside it
    c.wait(r"FIX say\n")
    said = seen("named")
    same([said[:3], (said[3] or ["", False, ""])[2]], [["mine/1", "mine/1", None], ""])
    rules()
    for on, page in (("false", ""), ("true", "after=1; mine=1")):
        c.web("accept", on)
        c.wait(rf"FIX accept {on}\n")
        c.load(base + "/jar")
        assert f"FIX note jar {page}\n" in c.text(), c.text()[-600:]
    c.web("trust")
    c.wait(r"FIX trust\n")
    for on, there in (("false", "null"), ("true", "third=1")):
        c.web("third", on)
        c.wait(rf"FIX third {on}\n")
        c.load(f"{base}/embeds?{tls}")
        c.web("cookies", tls)
        c.wait(rf"FIX cookies {there}\n")
    # "apart" is the engine's, under the site of the page around it: a page of its own site has another one, or none.
    c.load(f"{base}/embeds?{tls}")
    assert "apart=1" in [h for h in Site.hits if h[0] == "/third"][-1][2]["Cookie"], "no partitioned cookie to tell apart"
    for on, cookie, got in ((base, "own=1; Partitioned", "false after=1; mine=1"), (tls, "apart=2; Path=/; Secure; Partitioned", "true third=1; apart=2"),
                            (tls, "apart=3; Path=/; Secure", "true third=1; apart=2; apart=3"),
                            (tls, "apart=; Path=/; Secure; Partitioned; Max-Age=0", "true third=1; apart=3")):
        c.web("setcookie", on, cookie)
        said = c.wait(r"FIX setcookie (.*)\n")[1]
        same(sorted(re.split("; | ", said)), sorted(re.split("; | ", got)))
    c.load(f"{base}/embeds?{tls}")
    assert "apart=1" in [h for h in Site.hits if h[0] == "/third"][-1][2]["Cookie"], "the app's cookie took the other site's"
    print("PASS cookies: the same rules before a page and behind it, other sites' only when asked for")
    c.web("dialogs")
    c.wait(r"FIX dialogs\n")
    for button, answer in (("OK", True), ("Cancel", False)):
        c.web("script", "confirm('really?')")
        bc.until(lambda: "really?" in c.send("nodes"))
        assert c.send(f"tap-text {button}").startswith("tapped"), button
        same(json.loads(c.wait(r"FIX value (.*)\n")[1]), answer)
    c.quit()
    print("PASS dialogs: Android's own when the app has none")


def two_instances(base, tls):
    a = App("a1")
    b = App("b1")
    loading(a, base, tls)
    scripts(a, base)
    going(a, base)
    whose(a, base)
    touching(a, base)
    a.send(f"shot {TMP}/form.png")
    ids = stores(a, b, base)
    a.load(base + "/cores")
    a.wait(r"FIX note cores " + CORES + r"\n")
    pids = a.browser_pids()
    renderer = [p for p in pids if "--type=renderer" in subprocess.run(["ps", "-o", "command=", "-p", p], capture_output=True, text=True).stdout]
    assert renderer
    [os.kill(int(p), signal.SIGKILL) for p in renderer]
    a.wait(r"FIX gone true\n")
    a.web("destroy")
    a.wait(r"FIX destroyed\n")
    a.load(base + "/cores")  # the service worker ran in that process, and starts again
    a.wait(r"FIX note cores " + CORES + r"\n")
    print("PASS the page's process killed: the app hears it, and a new view has the site with its service worker")
    bc.together(a.quit, b.quit)
    a, b = App("a2"), App("b2")
    same([books(a, base, "a", uncache=True), books(b, base, "b")], [3, 1])  # before a's engine runs; b's is kept
    print("PASS the engine's cache: cleared through a view without a page, before the engine runs too")
    for i, who, old in ((a, ids[0], "a1"), (b, ids[1], "b1")):
        i.load(f"{base}/store?{i.name}")
        assert f"FIX note store ?{old} app=1 who={who}" in i.text(), i.text()[-1500:]
    print("PASS two instances: cookies and storage apart, and kept over a restart")
    a.web("nocookies")
    a.wait(r"FIX nocookies true false\n")
    a.web("nostorage")
    a.wait(r"FIX nostorage")
    time.sleep(0.3)
    a.load(base + "/store?cleared")
    assert lines(a.text()[:a.at])[-3:] and "FIX note store none \n" in a.text() + "\n", a.text()[-800:]
    bc.together(a.quit, b.quit)
    b = App("b3", "--fresh")  # the slot that is free first: a's, which now has the page's data of ?cleared
    b.load(base + "/store?fresh")
    assert "FIX note store none " in b.text(), b.text()[-800:]
    again(b, base)
    framed(b, base)
    b.quit()
    print("PASS cleared: by the app, and with the slot (--fresh)")


def proxied(base, port):
    proxy = bc.Proxy(port)
    p = App("proxy", APKSIM_HOME=str(TMP / "state2"), APKSIM_BROWSER_PROXY=f"http://127.0.0.1:{proxy.port}")
    seen, stop = set(), threading.Event()

    def watch():
        while not stop.is_set():
            pids = p.browser_pids()
            if pids:
                out = subprocess.run(["lsof", "-nP", "-a", "-i", "-p", ",".join(pids)], capture_output=True, text=True).stdout
                seen.update(l.split("->")[1].split(" ")[0] for l in out.splitlines() if "->" in l)
    w = threading.Thread(target=watch, daemon=True)
    w.start()
    assert "title One" in p.load("http://fixture.test/one?p1")  # a name only the proxy knows
    assert "title One" in p.load(base + "/one?p2")  # loopback too
    same([MARK in h[2] for h in Site.hits if h[1] in ("p1", "p2")], [True, True])
    p.web("post", "http://fixture.test/post?p4", "x=1&y=2")
    assert "title POST x=1&y=2" in p.finished()
    assert "title One" in p.load("http://fixture.test/one?p5", "from the app")
    p.web("load", "http://fixture.test/file?p6")
    p.wait(r"FIX download .*\n")
    sent = {h[1]: h[2] for h in Site.hits if h[1] in ("p4", "p5", "p6")}
    same([[MARK in sent[q] for q in ("p4", "p5", "p6")], sent["p5"].get("X-App")], [[True] * 3, "from the app"])
    p.load(base + "/leaky?p3")
    p.wait(r"FIX note ice 0\n")
    proxy.stop()
    for url, b in (("/one?dead", None), ("/one?dead-header", "x"), ("/file?dead-file", None)):
        got = p.load(base + url, b)
        assert any("ERR_PROXY_CONNECTION_FAILED" in l for l in got), got
    p.web("post", base + "/post?dead-post", "x=1")
    got = p.finished()
    assert any("ERR_PROXY_CONNECTION_FAILED" in l for l in got), got
    assert not [h for h in Site.hits if h[1].startswith("dead")]
    stop.set()
    w.join()
    same(seen, {f"127.0.0.1:{proxy.port}"})
    p.quit()
    print("PASS proxy: pages, forms, headers and files through it, WebRTC finds no way around, an error page with it down")


def proxied_ipv6(base, port):
    """A proxy at an IPv6 address, written the long way: the engine's sandbox lets it be reached, and nothing else."""
    proxy = bc.Proxy(port, "::1")
    p = App("proxy6", APKSIM_HOME=str(TMP / "state11"), APKSIM_BROWSER_PROXY=f"http://[0:0:0:0:0:0:0:1]:{proxy.port}")
    assert "title One" in p.load("http://fixture.test/one?p6a")  # a name only the proxy knows
    assert "title One" in p.load(base + "/one?p6b")
    same([MARK in h[2] for h in Site.hits if h[1] in ("p6a", "p6b")], [True, True])
    proxy.stop()
    got = p.load(base + "/one?dead6")
    assert any("ERR_PROXY_CONNECTION_FAILED" in l for l in got), got
    assert not [h for h in Site.hits if h[1] == "dead6"]
    p.quit()
    print("PASS proxy at an IPv6 address: pages through it, an error page with it down")


def proxied_webkit(base):
    """The Mac's WebKit (dev.apksim.webview), asked for by name, is not taken with a proxy: it does not know the proxy."""
    proxy = bc.Proxy(urllib.parse.urlsplit(base).port)
    p = App("webkit", "--jvm", "-Dapksim.webview=webkit", APKSIM_HOME=str(TMP / "state8"), APKSIM_BROWSER_PROXY=f"http://127.0.0.1:{proxy.port}")
    assert "title One" in p.load("http://fixture.test/one?k1")
    assert MARK in [h[2] for h in Site.hits if h[1] == "k1"][0] and p.browser_pids()
    out = subprocess.run(["lsof", "-p", str(p.proc.pid)], capture_output=True, text=True).stdout
    assert "libelfloader" in out or "apksim.jar" in out, out[-500:]
    assert "libwebview" not in out
    p.quit()
    proxy.stop()
    print("PASS proxy: WebKit asked for by name is not started")


def updated(base, port):
    """`adb install` of another build starts the instance over (upstream 1143): its pages keep to the proxy, on a cold launch
    and on one from a standby."""
    adb, home, proxy = os.environ["ADB"], {"APKSIM_HOME": str(TMP / "state9"), "APKSIM_STANDBY": "1"}, bc.Proxy(port)
    home["APKSIM_BROWSER_PROXY"] = f"http://127.0.0.1:{proxy.port}"
    other = TMP / "other.apk"
    shutil.copy(APK, other)
    with zipfile.ZipFile(other, "a") as z:
        z.writestr("assets/other.txt", "another build")
    try:
        for name in ("update-cold", "update-warm"):
            p = App(name, "--adb", "auto", **home)
            serial = "localhost:" + re.search(r"adb device on localhost:(\d+)", p.text())[1]
            assert "title One" in p.load(f"http://fixture.test/one?{name}-1")
            subprocess.run([adb, "connect", serial], capture_output=True, timeout=30)
            out = subprocess.run([adb, "-s", serial, "install", "-r", str(other)], capture_output=True, text=True, timeout=60)
            assert "Success" in out.stdout, out.stdout + out.stderr
            p.wait(r"FIX resume", 60)
            assert "title One" in p.load(f"http://fixture.test/one?{name}-2")
            same([MARK in h[2] for h in Site.hits if h[1].startswith(name)], [True, True])
            if name == "update-warm":
                proxy.stop()
                assert any("ERR_PROXY_CONNECTION_FAILED" in l for l in p.load(f"{base}/one?dead-update"))
                assert not [h for h in Site.hits if h[1] == "dead-update"]
            subprocess.run([adb, "disconnect", serial], capture_output=True, timeout=30)
            p.send("quit")
            assert p.proc.wait(timeout=20) == 0, name
            if name == "update-cold":
                root = Path(APKSIM).parent
                sock = subprocess.run([root / "work/runtime/apksim-client", "sock", f"{root}:{home['APKSIM_HOME']}", ""], capture_output=True, text=True).stdout.strip()
                bc.until(lambda: Path(sock).exists(), 60)
        assert "] handoff" in p.text(), "not a warm launch"
    finally:
        subprocess.run([APKSIM, "--stop-standbys"], env={**os.environ, **home}, capture_output=True)
    print("PASS proxy: kept when adb installs another build, cold and warm, and an error page with it down")


def saved(base, port):
    """A saved instance (`apksim instance start`) from a shell with a proxy: its pages keep to it, also when the instance
    starts over because adb installed another build, cold and warm, and not in the next start without it."""
    adb, home, proxy = os.environ["ADB"], str(TMP / "state10"), bc.Proxy(port)
    env = {"APKSIM_HOME": home, "APKSIM_STANDBY": "1", "APKSIM_BROWSER_PROXY": f"http://127.0.0.1:{proxy.port}"}
    other = TMP / "saved-other.apk"
    shutil.copy(APK, other)
    with zipfile.ZipFile(other, "a") as z:
        z.writestr("assets/other.txt", "another build")
    iid = bc.Saved.made(home)
    try:
        for name in ("saved-cold", "saved-warm"):
            p = Kept(name, iid, **env)
            assert "title One" in p.load(f"http://fixture.test/one?{name}-1")
            row = p.row()
            mine = subprocess.run([adb, "-s", p.serial, "shell", "settings get secure android_id"], capture_output=True, text=True, timeout=30).stdout.strip()
            same(mine, row["identity"]["androidID"])  # no other emulator that adb knows by that name
            out = subprocess.run([adb, "-s", p.serial, "install", "-r", str(other)], capture_output=True, text=True, timeout=60)
            assert "Success" in out.stdout, out.stdout + out.stderr
            # Not `wait`, which gives up with the process: the launch that follows one from a standby is another.
            bc.until(lambda: "FIX resume" in p.text()[p.at:], 60)
            p.again()
            assert "title One" in p.load(f"http://fixture.test/one?{name}-2")
            same([MARK in h[2] for h in Site.hits if h[1].startswith(name)], [True, True])
            if name == "saved-warm":
                assert "] handoff" in p.text(), "not a warm launch"
                proxy.stop()
                assert any("ERR_PROXY_CONNECTION_FAILED" in l for l in p.load(f"{base}/one?dead-saved"))
                assert not [h for h in Site.hits if h[1] == "dead-saved"]
            else:
                root = Path(APKSIM).parent
                sock = subprocess.run([root / "work/runtime/apksim-client", "sock", f"{root}:{home}", ""], capture_output=True, text=True).stdout.strip()
                bc.until(lambda: Path(sock).exists(), 60)
            p.quit()
        p = Kept("saved-next", iid, APKSIM_HOME=home, APKSIM_STANDBY="1")
        assert "title One" in p.load(f"{base}/one?saved-next")
        same([MARK in h[2] for h in Site.hits if h[1] == "saved-next"], [False])
        p.quit()
    finally:
        subprocess.run([APKSIM, "--stop-standbys"], env={**os.environ, **env}, capture_output=True)
    print("PASS a saved instance: its pages keep to the proxy of the shell that started it, over adb's installs, cold and warm, and not the next start's")


def without(base):
    """--no-network: a WebView has no engine, so there is nothing that could go around it, and the app is told why."""
    n = App("none", "--no-network", APKSIM_HOME=str(TMP / "state3"))
    no_page(n, base, "none", "--no-network")
    n.web("reload")
    n.wait(r"FIX error -1 apksim: no WebView engine: .*--no-network.*\n")
    n.send(f"shot {TMP}/none.png")
    n.quit()
    print("PASS --no-network: no engine starts, nothing is asked for, and the error says so, as a reload's does")


def no_page(n, base, tag, why):
    n.web("script", "1 + 1")
    n.wait(r"FIX value null\n")
    n.web("load", f"{base}/one?{tag}")
    n.wait(rf"FIX error -1 apksim: no WebView engine: .*{why}.*\n")
    time.sleep(0.5)
    assert not re.search(r"FIX (started|finished)", n.text()), n.text()[-1500:]
    assert not n.browser_pids() and not [h for h in Site.hits if h[1] == tag]


def warm(base):
    """The same of a launch that takes over a standby, which is of the same kind; one of the other kind does not take it."""
    root, home = Path(APKSIM).parent, {"APKSIM_HOME": str(TMP / "state5"), "APKSIM_STANDBY": "1"}
    try:
        one = App("warm1", "--no-network", **home)
        sock = subprocess.run([root / "work/runtime/apksim-client", "sock", f"{root}:{home['APKSIM_HOME']}", "n"], capture_output=True, text=True).stdout.strip()
        bc.until(lambda: Path(sock).exists(), 60)
        one.quit()
        for name, args in (("warm2", ("--no-network",)), ("warm3", ())):
            two = App(name, *args, **home)
            if args:
                assert "apksim-client" in subprocess.run(["ps", "-o", "command=", "-p", str(two.proc.pid)], capture_output=True, text=True).stdout, "not a warm launch"
                no_page(two, base, name, "--no-network")
            else:
                assert "title One" in two.load(f"{base}/one?{name}")
            two.quit()
    finally:
        subprocess.run([APKSIM, "--stop-standbys"], env={**os.environ, **home}, capture_output=True)
    print("PASS --no-network, a launch after another: still no engine, and one in the launch without it")


def helper_boxed():
    """The app may start the helper itself: inside --no-network's sandbox it says that it has none."""
    root = Path(APKSIM).parent
    state = TMP / "state-helper"
    state.mkdir(exist_ok=True)
    out = subprocess.run([APKSIM, "--no-network", APK], capture_output=True, text=True, stdin=subprocess.DEVNULL, timeout=60, env={
        **os.environ, "APKSIM_HOME": str(state), "APKSIM_SANDBOX_TEST": f"'{root}/work/runtime/apksim-browser' webview '{state}' test.webview 0 x"})
    assert "sandbox has no browser (--no-network" in out.stdout + out.stderr, (out.stdout + out.stderr)[-1500:]
    print("PASS --no-network, the helper started by the app itself: refused")


def bad_proxy(base):
    n = App("badproxy", APKSIM_HOME=str(TMP / "state6"), APKSIM_BROWSER_PROXY="ftp://127.0.0.1:1")
    no_page(n, base, "badproxy", "the proxy is not")
    n.quit()
    print("PASS a proxy that is not one: no page, and the error says why")


def serve(tls=False):
    s = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Site)
    if tls:
        c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        c.load_cert_chain(TMP / "cert.pem", TMP / "key.pem")
        s.socket = c.wrap_socket(s.socket, server_side=True)
    threading.Thread(target=s.serve_forever, daemon=True).start()
    return s.server_port


def main():
    port, tls = serve(), serve(True)
    base = f"http://127.0.0.1:{port}"
    try:
        bc.together(lambda: two_instances(base, f"https://localhost:{tls}"), lambda: proxied(base, port), lambda: proxied_ipv6(base, port), lambda: proxied_webkit(base), lambda: updated(base, port), lambda: saved(base, port), lambda: without(base), lambda: warm(base), lambda: console_objects(base),
                    helper_boxed, lambda: bc.boxed("webview"), lambda: bad_proxy(base), lambda: strict(base),
                    lambda: cookie_rules(base, f"https://localhost:{tls}"))
    finally:
        for p in bc.Instance.all:
            if p.proc.poll() is None:
                p.proc.kill()
    print("webview-engine-check: all passed")


if __name__ == "__main__":
    main()
