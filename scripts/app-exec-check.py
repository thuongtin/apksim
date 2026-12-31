#!/usr/bin/env python3
"""The programs an app runs are answered by the simulated shell, not started on the host (dev.apksim.AppExec).

    scripts/app-exec-check.py STATE_DIR [APKSIM]

testapks/shell-fixture runs programs the ways an app can and prints what each said; this launches it headless with
STATE_DIR as APKSIM_HOME and checks every line, then once more with --build TYPE=userdebug for Build's flags, offline for
ping, and without the INTERNET permission (shell-fixture-nonet.apk).
APP_EXEC_PORT moves the control port (default 7460).
"""
import os
import re
import socket
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APK = ROOT / "testapks/shell-fixture/shell-fixture.apk"
NO_NETWORK_APK = ROOT / "testapks/shell-fixture/shell-fixture-nonet.apk"
PACKAGE = "dev.apksim.shellfixture"


def launch(apksim, port, state, log, last, *options, apk=APK):
    """What the fixture said, by name, waiting until it has said [last]; `network failures` goes to LOG.failures."""
    env = dict(os.environ, APKSIM_HOME=str(state), APKSIM_STANDBY="0", LC_MONETARY="POSIX")
    with log.open("w") as out:
        run = subprocess.Popen([apksim, "--headless", "--control", str(port), *options, str(apk)], env=env, stdout=out,
                               stderr=subprocess.STDOUT)
    try:
        end = time.time() + 90
        while time.time() < end and f"SHELL {last}|" not in log.read_text(errors="replace") and run.poll() is None:
            time.sleep(0.3)
    finally:
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=10) as control:
                control.sendall(b"network failures\n")
                log.with_suffix(".failures").write_text(control.makefile().readline())
            with socket.create_connection(("127.0.0.1", port), timeout=10) as control:
                control.sendall(b"quit\n")
                control.recv(100)
        except OSError:
            run.terminate()
        run.wait(timeout=30)

    said = {}
    for line in log.read_text(errors="replace").splitlines():
        if line.startswith("SHELL "):
            name, status, stdout, stderr = line[6:].split("|", 3)
            said[name] = (status, stdout.replace("\\n", "\n"), stderr.replace("\\n", "\n"))
    return said


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    state = Path(sys.argv[1]).resolve()
    state.mkdir(parents=True, exist_ok=True)
    apksim = sys.argv[2] if len(sys.argv) > 2 else str(ROOT / "apksim")
    port = int(os.environ.get("APP_EXEC_PORT", "7460"))
    log = state / "app-exec.log"
    said = launch(apksim, port, state, log, "done")
    built = launch(apksim, port, state, state / "app-exec-build.log", "flags", "--build", "TYPE=userdebug")

    offline = launch(apksim, port, state, state / "app-exec-offline.log", "done", "--network-profile", "offline",
                     "--clock", "2024-02-03T04:05:06Z")
    # Every connect is slower than any -W here, so none answers: what is measured is how long ping takes to say so.
    slow = launch(apksim, port, state, state / "app-exec-slow.log", "done", "--network-profile", "latency:30000")
    tried = (state / "app-exec-slow.failures").read_text()
    denied = launch(apksim, port, state, state / "app-exec-nonet.log", "done", apk=NO_NETWORK_APK)
    given = launch(apksim, port, state, state / "app-exec-path.log", "done", "--env", "PATH=/data/local/tmp:/system/bin")

    failures = []

    def check(name, status, out=None, err=None, of=said):
        got = of.get(name)
        ok = got is not None and got[0] == status and all(
            want is None or re.fullmatch(want, text, re.S) for want, text in ((out, got[1]), (err, got[2])))
        print("ok  " if ok else "FAIL", name)
        if not ok:
            print("     got", got)
            failures.append(name)

    uid = r"uid=1\d{4}\(u0_a\d+\) gid=1\d{4}\(u0_a\d+\) groups=.*context=u:r:untrusted_app:s0\n"
    check("flags", "0", "user true false false\n", "")
    flags = built.get("flags", ("", ""))[:2]
    print("ok  " if flags == ("0", "userdebug false true false\n") else "FAIL", "flags of --build TYPE")
    if flags != ("0", "userdebug false true false\n"):
        failures.append("flags of --build TYPE")
    check("id", "0", uid, "")
    check("whoami", "0", r"u0_a\d+\n", "")
    check("uname", "0", r"Linux localhost .* Toybox\n", "")
    check("hostname", "0", "localhost\n", "")
    check("users", "1", "", "ls: /Users: No such file or directory\n")
    check("root", "1", "", "ls: /: Permission denied\n")
    check("passwd", "1", "", "cat: /etc/passwd: No such file or directory\n")
    check("escape", "1", "", ".*(No such file or directory|Permission denied)\n")
    check("otherData", "1", "", "ls: /data/data/com.android.settings: Permission denied\n")
    check("build", "0", "\n", "")
    check("retail", "0", "0\n1\n1\nuser\nrelease-keys\n", "")
    check("systemProperties", "0", "user release-keys\n", "")
    check("logcat -dv time", "0", r"(.*\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} .*)?", "")
    check("logcat -S", "1", "logcat: -S is not supported here\n", "")
    check("logcat --help", "0", "Usage: logcat .*", "")
    check("logcat -d -f out.log", "1", "logcat: -f is not supported here; redirect the output instead\n", "")
    check("logcat -G1M", "0", "", "")
    check("logcat -dz", "1", "logcat: Unknown option '-z'\n", "")
    for name, what in (("substitution", "command substitution"), ("backticks", "command substitution")):
        check(name, "2", "", f"/system/bin/sh: {what} not supported here\n")
    check("variables", "0", "0\n", "")
    check("commentThenVariable", "0", "\n", "")
    check("comment", "0", "hi\n", "")
    check("scriptComments", "0", "hi\n", "")
    check("logcat --buffer-size", "0", r"main: ring buffer is .*\n", "")
    check("literals", "0", re.escape("a $b `c` #d e#f g$\n"), "")
    check("devNull", "0", "", "")
    check("bigFile", "0", "true true true\n", "")
    check("unreadable", "1", "", "ls: unreadable: Permission denied\n")
    check("reflectedExec", "0", uid, "")
    check("reflectedStart", "0", r"u0_a\d+\n", "")
    check("reflectedPipeline", "0", "localhost\n", "")
    check("reflectedInvoke", "0", r"u0_a\d+\n", "")
    check("serial", "0", "\n", "")
    check("sdk", "0", r"\d\d\n", "")
    check("sh", "0", uid + "Linux\n", "")
    check("shPath", "3", "ok\n", "")
    check("own", "0", "own file\n", "")
    check("cwd", "0", "own file\n", "")
    check("su", "IOException", r'Cannot run program "su": error=2, No such file or directory')
    check("whichSu", "1", "", "")
    check("grant", "255", "", r"java.lang.SecurityException: Permission Denial: .*\n")
    check("control", "IOException", r'Cannot run program "apksim": error=2, No such file or directory')
    check("merged", "1", "ls: /nope: No such file or directory\n", "")
    check("lambda", "0", "localhost\n", "")
    check("stdin", "0", r"first\nu0_a\d+\n", "")
    check("redirect", "0", r"\d\d\n", "")
    check("shSystem", "0", "Linux\nhi\n", "")
    check("stdinStatus", "1", "", "")
    check("exitLast", "1", "", "")
    check("idNames", "0", r"u0_a\d+\n", "")
    check("catDash", "0", "own file\ntyped\n", "")
    check("errMergedState", "0", "-1 true", "")
    check("mainThread", "0", r"(feature:\S+\n)+", "")
    check("mainThreadTime", "0", "true", "")
    check("errorsToOutput", "1", "ls: /nope: No such file or directory\n", "")
    check("errorsDropped", "1", "", "")
    check("errorsToFile", "0", "ls: /nope: No such file or directory\n", "to\n")
    check("errorsOrder", "0", "", "moved\n")
    check("noRedirect", "0", "recovered\n", "/system/bin/sh: missing/errors: No such file or directory\n")
    check("rmFails", "1", "", "rm: locked/kept: Permission denied\n")
    check("inputFile", "0", "from a file\nrecovered\n", "/system/bin/sh: .: Is a directory\n")
    check("startFails", "0", "true\n", "")
    check("logcatPattern", "0", r"(?s).*for the -c pattern\n.*", "")
    check("brokenPipe", "141", "", "")
    for name in ("logcat", "shLogcat"):
        check(name, "143", "read=true alive=true early=false ended=true after=false", "")
    check("pipeline", "IOException", r'Cannot run program "su": error=2, No such file or directory')
    lit = re.escape
    for name, status, out in (
            ("pipe", "0", "two\n"), ("pipeStatus", "0", "1\n0\n"), ("pipeThree", "0", "3\n"), ("pipeWaits", "0", "ok\n"),
            ("pipeClosed", "0", "1\n"), ("expand", "0", "one onex one $A $A []\n"), ("split", "0", "x y\nx  y\n"),
            ("status", "0", "1\n0\n"), ("ownAssignment", "0", "C=1\n"), ("notExported", "1", "0\n"),
            ("exported", "0", "C=2\n"), ("glob", "0", "g/a.txt g/b.txt g/a.txt g/b.txt g/b.txt\n"),
            ("globQuoted", "0", "g/* g/* g/*\n"), ("globNone", "0", "g/*.zip /Users/* ../../*\n"), ("globPipe", "0", "2\n"),
            ("grepNumbers", "0", "1:alpha\n2:beta\n3:Gamma 12\n"), ("grepCount", "0", "1\n"),
            ("grepExtended", "0", "alpha\nbeta\n"), ("grepInverted", "0", "Gamma 12\n"), ("grepOnly", "0", "12\n"),
            ("grepContext", "0", "alpha\nbeta\n"),
            ("grepTree", "0", "g/.hidden.txt:hidden beta\ng/a.txt:beta\ng/b.txt:beta two\ng/sub/c.txt:c beta\n"),
            ("grepNames", "0", "g/a.txt\ng/b.txt\n"), ("grepNone", "1", ""),
            ("dateEpoch", "0", "Thu Jan  1 00:00:00 UTC 1970\n"),
            ("dateFormat", "0", "2026-03-04 05:06:07 063 1772600767 +0000 +00:00 %\n"),
            ("dateIso", "0", "1970-01-01T00:00:00+00:00\n"), ("envAlone", "0", "A=b\n"), ("envRuns", "0", "1\n"),
            ("envUnset", "1", "0\n"), ("givenEnv", "0", "ONLY=this\n")):
        check("p." + name, status, lit(out), "")
    sh = "/system/bin/sh: "
    for name, status, err in (
            ("openPipe", "1", sh + "syntax error: 'end of file' unexpected\n"),
            ("pipeFirst", "1", sh + "syntax error: '|' unexpected\n"), ("quote", "1", sh + "no closing quote\n"),
            ("expansion", "2", sh + "this parameter expansion is not supported here\n"),
            ("grepMissing", "2", "grep: nope: No such file or directory\n"),
            ("grepOption", "2", 'grep: Unknown option \'Z\' (see "grep --help")\n'),
            ("grepLong", "2", 'grep: Unknown option \'color\' (see "grep --help")\n'),
            ("dfOption", "1", 'df: Unknown option \'Z\' (see "df --help")\n'),
            ("dateOption", "1", 'date: Unknown option \'k\' (see "date --help")\n'),
            ("dateBad", "1", "date: bad date 'nonsense'\n"),
            ("envOption", "125", 'env: Unknown option \'q\' (see "env --help")\n'),
            ("chmodMissing", "1", "chmod: nope: No such file or directory\n"),
            ("chmodMode", "1", "chmod: bad mode '999'\n"),
            ("chmodOperands", "1", 'chmod: Needs 2 arguments (see "chmod --help")\n'),
            ("pingOption", "2", "ping: invalid option -- 'z'\n"),
            ("pingNowhere", "1", "ping: usage error: Destination address required\n"),
            ("pingRange", "1", "ping: invalid argument: '0': out of range\n"),
            ("pingUnknown", "2", "ping: unknown host nowhere.invalid\n")):
        check("p." + name, status, "", lit(err))
    check("p.grepRegex", "2", "", r"grep: bad regex '\\\(': .*\n")
    check("p.grepOutside", "2", "", r"grep: /etc/passwd: .*\ngrep: /data/data/com.android.settings/x: .*\n")
    header = r"Filesystem +1K-blocks +Used +Available +Use% +Mounted on\n"
    check("p.df", "0", header + r"/dev/block/dm-6 +(\d+) +(\d+) +\2 +50% /data\n", "")
    check("p.dfHuman", "0", r"Filesystem +Size +Used +Avail +Use% +Mounted on\n(\S+ +[\d.]+G +[\d.]+G +[\d.]+G +50% \S+\n){2}", "")
    # toybox prints the header whatever becomes of the operands
    check("p.dfMissing", "1", r"Filesystem +1K-blocks +Used +Available +Use% +Mounted on\n", lit("df: 'nope': No such file or directory\n"))
    check("p.dateYear", "0", r"20\d\d\n", "")
    check("p.dateNow", "0", r"17069\d{5}\n", "", of=offline)  # the --clock of that launch, not the Mac's
    check("p.globQuotedDir", "0", r"/\S+/files/g/a\.txt g/b\.txt\n", "")
    check("p.grepInterval", "0", lit("3\n"), "")
    check("p.pingDropped", "ended", "", "")
    check("p.nestedWaits", "alive", "", "")
    check("p.dateSet", "1", lit("Thu Jan  1 00:00:00 UTC 1970\n"), lit("date: cannot set date: Operation not permitted\n"))
    check("p.envMissing", "127", "", r"env: .*nope.*\n")
    check("p.env", "0", r"(?=.*PATH=/product/bin:)(?=.*ANDROID_ROOT=/system\n).*", "")
    check("p.builderEnv", "0", r"(?=.*APP_SET=yes\n)(?=.*ANDROID_ROOT=/system\n).*", "")
    check("p.copiedEnv", "0", r"(?=.*MINE=1\n)(?=.*PATH=/product/bin:).*", "")
    modes = ("mode of 'c.sh' changed from 0600 (rw-------) to 0700 (rwx------)\n"
             "mode of 'c.sh' changed from 0700 (rwx------) to 0600 (rw-------)\n")
    check("p.chmod", "0", lit(modes), "")
    check("p.chmodTakes", "0", lit("1\nx\n"), lit("cat: c.sh: Permission denied\n"))
    check("p.chmodSystem", "1", "", r"chmod: /system/bin/sh: (No such file or directory|Operation not permitted)\n")
    pinged = (r"PING 127\.0\.0\.1 \(127\.0\.0\.1\) 56\(84\) bytes of data\.\n"
              r"(64 bytes from 127\.0\.0\.1: icmp_seq=\d ttl=64 time=[\d.]+ ms\n){2}"
              r"\n--- 127\.0\.0\.1 ping statistics ---\n2 packets transmitted, 2 received, 0% packet loss, time \d+ms\n"
              r"rtt min/avg/max/mdev = [\d./]+ ms\n")
    check("p.pingLocal", "0", pinged, "")
    check("p.pingLocal", "0", pinged, "", of=offline)
    check("p.pingQuiet", "0", r"PING localhost .*\n\n--- localhost ping statistics ---\n1 packets transmitted, 1 received.*", "")
    check("p.direct", "0", r"PING .* 1 received.*", "")
    # What a documentation address answers is the host's network's to say: only the form is checked.
    away = said.get("p.pingAway", ("", "", ""))
    check("p.pingAway", away[0] if away[0] in ("0", "1") else "0 or 1",
          r"PING 192\.0\.2\.1 .*1 packets transmitted, [01] received, (0|100)% packet loss.*", "")
    check("p.pingAway", "2", "", lit("ping: connect: Network is unreachable\n"), of=offline)
    check("p.pingUnknown", "2", "", lit("ping: unknown host nowhere.invalid\n"), of=offline)
    check("p.pingStopped", "143", "read=true", "")
    check("p.pingLocal", "2", "", lit("ping: socket: Operation not permitted\n"), of=denied)
    for name, packets in (("p.pingSlow", "2"), ("p.pingDeadline", r"\d")):
        check(name, "1", r"PING .*" + packets + r" packets transmitted, 0 received, 100% packet loss.*", "", of=slow)
        took = re.search(r"packet loss, time (\d+)ms", slow.get(name, ("", "", ""))[1])
        ok = took is not None and int(took[1]) < 3000  # -c 2 -W 1, and -w 2: two seconds, whatever the ports tried
        print("ok  " if ok else "FAIL", name, "in time", took and took[1])
        if not ok:
            failures.append(name + " time")
    check("p.pingDropped", "ended", "", "", of=slow)
    check("pingThreads", "0", "0", "", of=slow)
    # 192.0.2.1 is no DNS server of the device's: a network that redirects port 53 would answer for it.
    ok = "port 443" in tried and "port 53" not in tried
    print("ok  " if ok else "FAIL", "ports ping tries")
    if not ok:
        print("     got", tried)
        failures.append("ping ports")
    check("p.grepCrlf", "0", lit("0\n1\n"), "")
    # -b counts bytes: of the line, or with -o of the match; trailing context has none (toybox).
    check("p.grepBytes", "0", lit("0:\u0111 match\n15:xx match \u00e9 match\n" "3:match\n18:match\n27:match\n"
                                  "bytes.txt:3:15:xx match \u00e9 match\n" "0-\u0111 match\n9:plain\nxx match \u00e9 match\n"
                                  "2\n" "3:match\n"), "")
    check("p.grepLongLine", "0", lit("1048576\n1048576\n"), "")
    # POSIX takes the longest match at a place, within one pattern's alternatives too.
    check("p.grepLongest", "0", lit("ab\nab\nxabcd\n0:ab\n"), "")
    # Without and with a longer way through an optional group; -w keeps the whole word.
    check("p.grepGreedy", "0", lit("ab\naab\nab\nabcd\nab\nab\n"), "")
    # -v -o prints what lies between the matches, and -c counts the lines that have any (toybox).
    check("p.grepRest", "0", lit("a\nc\nd\nbc\n1:0:al\n1:4:a\n2:6:beta\n3:11:Gamma 12\n2\nalpha\nGamma 12\n"), "")
    check("p.grepRestNone", "0", lit("1\n0\n1\n"), "")
    check("p.grepDeep", "0", lit("1\n1\n1\n"), "")
    check("p.grepDeepDirect", "0", lit("1\n"), "")
    check("p.grepTooDeep", "0", lit("ab.txt:1\n2\n"), r"grep: deep\.txt: .*\n")
    # ProcessBuilder.environment() holds what a program gets, nothing of the Mac's, and its edits are the program's.
    mapped = sorted(said.get("p.envMap", ("", "", ""))[1].splitlines())
    got = sorted(said.get("p.envUntouched", ("", "", ""))[1].splitlines())
    ok = mapped == got and "APP_TOKEN=value" in mapped and not any(line.startswith("LC_MONETARY=") for line in mapped)
    print("ok  " if ok else "FAIL", "p.envMap is what a program gets")
    if not ok:
        print("     only in the map:", sorted(set(mapped) - set(got)), "only the program's:", sorted(set(got) - set(mapped)))
        failures.append("p.envMap")
    check("p.envEdited", "0", r"(?!.*APP_TOKEN=)(?=.*LC_MONETARY=POSIX\n)(?=.*ANDROID_ROOT=/system\n).*", "")
    check("p.envCleared", "0", lit("A=b\n"), "")
    check("p.envPipeline", "0", lit("LC_MONETARY=POSIX\n"), "")
    check("p.envReference", "0", r"(?=.*LC_MONETARY=POSIX\n)(?=.*APP_TOKEN=value\n).*", "")
    check("p.envReflected", "0", r"(?=.*ANDROID_ROOT=/system\n)(?=.*PATH=/data/local/tmp:/product/bin:).*", "")
    check("p.assignSees", "0", lit("one/two\n[]\none\nG=1\n"), "")
    # A PATH the launch passed is the programs' as written.
    check("p.path", "0", lit("/data/local/tmp:/system/bin\n"), "", of=given)
    for name in ("p.osEnv", "p.osEnvBuilder"):
        check(name, "0", r"\[value\] \[\] \[\] /data/local/tmp:/(product|apex|system)[^\n]*/system/bin[^\n]*\n", "")
    check("p.pwd", "0", r"(/data/(data|user/0)/dev\.apksim\.shellfixture/files)\n\1/g\n", "")
    check("p.dateModifiers", "0", lit("4 3  5 04 WED wED 63  63 5 MARCH 26 am  3,+0\n"), "")
    check("pingThreads", "0", "0", "")
    # Nothing of the Mac: no program's answer names its user or a folder of theirs.
    mine = [w for w in (str(Path.home()), os.environ.get("USER", ""), socket.gethostname().split(".")[0]) if len(w) > 2]
    leaked = sorted(n for n, v in said.items() if n.startswith("p.") and any(w in v[1] + v[2] for w in mine))
    print("ok  " if not leaked else "FAIL", "nothing of the Mac in the programs' output", *leaked)
    if leaked:
        failures.append("leaked")
    check("threads", "0", "0", "")
    check("done", "0")
    if failures:
        print(f"{len(failures)} failed; the app's output is in {log}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
