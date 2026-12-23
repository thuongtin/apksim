#!/usr/bin/env python3
"""Keys do in an app built with views what they do on a device: Tab moves the focus, Ctrl+A selects, a remote gets about.

Usage: key-focus-check.py PORT
Drives a running instance of the test app over its --control port, on its sign-in form (apksim://login: two EditTexts
and a Button). The views leave these keys to ViewRootImpl's input stages (KeyDelivery). Keys handed straight to the
views never got there: what was typed after Tab went on in the user name field, a password in plain text.
The app ends on its start screen, as a phone. Exit 0 when it passes, 1 otherwise.
"""
import re
import socket
import sys


def main():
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

    # A TV starts out of touch mode, its first field focused: the remote's arrows are all there is.
    fresh("tv")
    do("type tester", "key DPAD_DOWN", "type apksim-test", "key DPAD_DOWN", "key DPAD_CENTER")
    check(signed_in(), "a TV remote's arrows and centre button get through the form", fields())
    if signed_in():
        do("tap-text Sign out", "settle 10000 200")
    do("device phone", "settle 10000 200", "restart", "settle 10000 200")
    print("key-focus-check: " + ("FAILED: " + "; ".join(failed) if failed else "passed"))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
