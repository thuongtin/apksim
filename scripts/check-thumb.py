#!/usr/bin/env python3
"""Checks what `thumb` answers over time, with testapks/thumb-fixture: a picture, `same` for it only while it is the
screen's, without bringing back a surface let go while idle, and `none` for a secure window and behind the home screen.
Usage: check-thumb.py PORT   (the instance runs thumb-fixture.apk)
"""
import socket
import sys
import time

# Longer than apksim.idleTrimMs (3 s) and the second between the looks that act on it.
IDLE = 7


def main():
    port = int(sys.argv[1])
    link = socket.create_connection(("127.0.0.1", port), timeout=30)
    lines = link.makefile("r", encoding="utf-8")

    def ask(command):
        link.sendall((command + "\n").encode())
        return lines.readline().rstrip("\n")

    def check(label, ok, detail=""):
        print(("ok   " if ok else "FAIL ") + label)
        if not ok:
            sys.exit(f"thumb: {label}: {detail[:200]}")

    def picture(command):
        answer = ask(command)
        words = answer.split(" ", 4)
        check(f"a picture for {command.split()[0]} {len(command.split()) - 2} hash", words[0] == "thumb" and len(words) == 5, answer)
        return words[3]

    def released():
        stats = ask("stats")
        check("the idle surface is let go", "surface=released" in stats, stats)

    def tap(text):
        answer = ask(f"tap-text {text}")
        check(f"tap {text}", answer.startswith("tapped"), answer)

    first = picture("thumb 400")
    check("the same screen is `same`", ask(f"thumb 400 {first}") == "same")
    tap("Change")
    time.sleep(IDLE)
    released()
    second = picture(f"thumb 400 {first}")
    check("a screen that changed and went idle has a new picture", second != first, second)
    time.sleep(IDLE)
    released()
    for _ in range(3):
        answer = ask(f"thumb 400 {second}")
        check("an idle screen is `same`", answer == "same", answer)
    released()
    tap("Secure")
    time.sleep(1)
    for command in (f"thumb 400 {second}", "thumb 400"):
        answer = ask(command)
        check("a secure window is not pictured", answer == "none", answer)
    time.sleep(IDLE)
    answer = ask(f"thumb 400 {second}")
    check("nor once it went idle", answer == "none", answer)
    tap("Secure")
    time.sleep(1)
    picture("thumb 400")
    for secure in (False, True):
        if secure:
            tap("Secure")
            time.sleep(1)
        ask("home")
        time.sleep(1)
        for when in ("", " once it went idle"):
            answer = ask("thumb 400")
            check(f"behind the home screen, {'secure ' if secure else ''}no picture{when}", answer == "none", answer)
            time.sleep(IDLE)
        ask("resume")
        time.sleep(1)
        if secure:
            check("a secure window is not pictured after `resume`", ask("thumb 400") == "none")
        else:
            picture("thumb 400")


if __name__ == "__main__":
    main()
