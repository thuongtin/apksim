#!/usr/bin/env python3
"""Keys do in an app built with views what they do on a device: Tab moves the focus, Ctrl+A selects, a remote gets about.

Usage: key-focus-check.py PORT [--adb SERIAL]
Drives a running instance of the test app over its --control port:
- on its sign-in form (apksim://login: two EditTexts and a Button). The views leave these keys to ViewRootImpl's input
  stages (KeyDelivery). Keys handed straight to the views never got there: what was typed after Tab went on in the user
  name field, a password in plain text.
- on apksim://keys (KeysActivity), in the activity and in a dialog: a pasted text goes into the focused field whole, the
  Tabs in it too, and never on into the next one, where a password could be read; a typed Tab moves on. And a key has the
  flags it has on a device: 0x48 on the system's Back (0x8 on a TV, whose remote has a real key), none on `key` and `adb
  shell input` (--adb: an instance started with --adb), its own on an injected one, 0x8 on a key pressed on the Mac's
  keyboard (in an instance with a window: `--window background`).
The paste is `paste64`, which shares all but the reading of the Mac's clipboard with `paste`; Cmd+V posts the same events.
The app ends on its start screen, as a phone. Exit 0 when it passes, 1 otherwise.
"""
import base64
import re
import socket
import subprocess
import sys


def main():
    serial = sys.argv[3] if sys.argv[2:3] == ["--adb"] else None
    s = socket.create_connection(("127.0.0.1", int(sys.argv[1])), timeout=30)
    f = s.makefile("rw")
    failed = []

    def do(*cmds):
        for c in cmds:
            f.write(c + "\n")
            f.flush()
            reply = f.readline().strip()
        return reply

    def check(ok, what, seen):
        print(("ok    " if ok else "FAIL  ") + what + ("" if ok else f" (seen: {seen})"), flush=True)
        if not ok:
            failed.append(what)

    def fields():
        """The user name, and whether the password field holds anything (`nodes` shows any password as three dots)."""
        do("settle 10000 200")
        nodes = do("nodes")
        name = re.search(r'field clickable text="([^"]*)" hint="Username"', nodes)
        return name.group(1) if name else "", bool(re.search(r'password-field clickable text="[^"]+" hint="Password"', nodes))

    def signed_in():
        do("settle 10000 200")
        return "Signed in as tester" in do("nodes")

    def fresh(device):
        do("device " + device, "settle 10000 200", "restart", "settle 10000 200", "open apksim://login", "settle 10000 200")
        if signed_in():
            do("tap-text Sign out", "settle 10000 200")

    fresh("phone")
    do("tap-text Username", "type ana", "key TAB", "type kiwi")
    got = fields()
    check(got == ("ana", True), "Tab goes to the next field, and what is typed goes there", got)
    do("key TAB shift", "key A ctrl", "type tester")
    got = fields()
    check(got == ("tester", True), "Shift+Tab goes back, and Ctrl+A selects what is there", got)
    do("key DPAD_DOWN", "type s")
    got = fields()
    check(got == ("testers", True), "a keyboard's arrow stays in the text field", got)
    do("key Z ctrl")
    got = fields()
    check(got[0] != "testers" and got[1], "Ctrl+Z undoes typing", got)
    do("key A ctrl", "type tester", "key TAB", "key A ctrl", "type apksim-test", "key TAB", "key ENTER")
    check(signed_in(), "Tab goes on to the button, and Enter presses it", fields())

    def keys(screen="keys"):
        do("open apksim://" + screen, "settle 10000 200")

    def line(start):
        do("settle 10000 200")
        m = re.search(r'text="' + start + '([^"]*)"', do("nodes"))
        return m.group(1) if m else ""

    def paste(text):
        do("paste64 " + base64.b64encode(text.encode()).decode())

    for screen, where in (("keys", ""), ("keys?dialog=1", ", in a dialog")):
        keys(screen)
        do("tap-text First")
        paste("ana\tkiwi\t\tx\ny\t")
        got = line("state: ")
        check(got == "focus=First First=[ana<TAB>kiwi<TAB><TAB>xy<TAB>] Password=[] Digits=[] Pin=[] Last=[]",
              "a pasted text stays in its field, Tabs and all" + where, got)
        do("key A ctrl", "key DEL", "type64 " + base64.b64encode(b"ana\tkiwi").decode())
        got = line("state: ")
        check(got == "focus=Password First=[ana] Password=[kiwi] Digits=[] Pin=[] Last=[]", "a typed Tab goes to the next field" + where, got)
        do("key A ctrl", "key DEL")
        paste("ki\twi")
        got = line("state: ")
        check(got == "focus=Password First=[ana] Password=[ki<TAB>wi] Digits=[] Pin=[] Last=[]", "a pasted password stays in its field" + where, got)
        do("tap-text Digits")
        paste("1\t2\t3")
        got = line("state: ")
        check(got.startswith("focus=Digits ") and got.endswith(" Digits=[123] Pin=[] Last=[]"), "a field that takes no Tab drops it and keeps the focus" + where, got)
        do("tap-text Pin")
        paste("4\t5\t6")
        got = line("state: ")
        check(got.startswith("focus=Pin ") and got.endswith(" Digits=[123] Pin=[456] Last=[]"), "so does a view that takes text as keys" + where, got)

        # The flags of a key say where it is from.
        do("back")
        got = line("last key: ")
        check(got == "BACK 0x48 0x48", "the system's Back has the navigation bar's flags" + where, got)
        do("key BACK")
        got = line("last key: ")
        check(got == "BACK 0x0 0x0", "`key BACK` has none" + where, got)
        do("key BACK flags=0x28")
        got = line("last key: ")
        check(got == "BACK 0x28 0x28", "an injected Back keeps its own" + where, got)
        do("key F5 flags=0x8")
        got = line("last key: ")
        check(got == "F5 0x8 0x8", "an injected key keeps its own" + where, got)
        if serial:
            for code in ("BACK", "4"):
                do("key F6")
                subprocess.run(["adb", "-s", serial, "shell", "input", "keyevent", code], check=True, timeout=30)
                got = line("last key: ")
                check(got == "BACK 0x0 0x0", f"`adb shell input keyevent {code}` has none" + where, got)
        if do("window key 122") == "ok":  # F1, which the window has no key for: only asks whether there is a window
            do("window key 48")
            got = line("last key: ")
            check(got == "TAB 0x8 0x8", "a key pressed on the Mac's keyboard has a keyboard's flag" + where, got)
            do("window key 53")
            got = line("last key: ")
            check(got == "BACK 0x48 0x48", "Escape there is the system's Back" + where, got)
    # A TV starts out of touch mode, its first field focused: the remote's arrows are all there is.
    fresh("tv")
    do("type tester", "key DPAD_DOWN", "type apksim-test", "key DPAD_DOWN", "key DPAD_CENTER")
    check(signed_in(), "a TV remote's arrows and centre button get through the form", fields())
    if signed_in():
        do("tap-text Sign out", "settle 10000 200")
    keys()
    do("back")
    got = line("last key: ")
    check(got == "BACK 0x8 0x8", "a TV remote's Back is a real key", got)
    do("device phone", "settle 10000 200", "restart", "settle 10000 200")
    print("key-focus-check: " + ("FAILED: " + "; ".join(failed) if failed else "passed"))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
