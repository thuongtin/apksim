#!/usr/bin/env python3
"""The fork's crash behaviour (fork/changes/no-crash-questions.md): after a crash nothing is asked, no engine is offered and
no browser opens; `apksim report` only prints; a record holds nothing of the command line. It takes the place of
crash-offer-check.py, whose stand-ins it uses, in the quick checks.
"""
import importlib.util, os, shutil, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
spec = importlib.util.spec_from_file_location("offer", os.path.join(ROOT, "scripts/crash-offer-check.py"))
offer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(offer)
check, environment, record, Terminal = offer.check, offer.environment, offer.record, offer.Terminal


def checks(tmp):
    java = subprocess.run(["bash", "-c", 'ROOT="$1"; source "$ROOT/scripts/jdk.sh"; echo "$JDK"', "-", ROOT], stdout=subprocess.PIPE,
                          text=True).stdout.strip() + "/bin/java"
    p = subprocess.run([java, "-cp", os.path.join(ROOT, "work/apksim.jar"), "dev.apksim.CrashReportCheck"], stdout=subprocess.PIPE,
                       stderr=subprocess.STDOUT, text=True)
    print(p.stdout, end="")
    check("what a report leaves out", p.returncode == 0)

    # A copy of the launcher with a built apksim-client, so that the wrapper upstream asks from could run.
    root = os.path.join(tmp, "root")
    os.makedirs(root + "/work/runtime")
    subprocess.run(["cc", "-O2", "-D_GNU_SOURCE", "-o", root + "/work/runtime/apksim-client",
                    os.path.join(ROOT, "native/apksim-client.c")], check=True)
    os.symlink(os.path.join(ROOT, "work/apksim.jar"), root + "/work/apksim.jar")
    os.symlink(os.path.join(ROOT, "scripts"), root + "/scripts")
    with open(offer.LAUNCHER) as f:
        text = f.read()
    mark = "# A team's default device: the profile in $APKSIM_DEVICE_PROFILE"
    check("the launcher has the place where a launch begins", text.count(mark) == 1)
    with open(root + "/apksim", "w") as f:
        f.write(text.replace(mark, 'if [[ -n "${PLAIN:-}" ]]; then exec /bin/sh -c "$APP" app "$@"; fi\n' + mark))
    os.chmod(root + "/apksim", 0o755)
    launcher, opened = root + "/apksim", os.path.join(tmp, "opened")
    crash = '[ -z "$APKSIM_OFFERED" ] || echo wrapped; echo "ran: $*"; ' + record(tmp) + "exit 10"

    def silent(t, code):
        return t.end() == code and "[y/N" not in t.out and "wrapped" not in t.out and not os.path.exists(opened)

    for more in ({}, {"APKSIM_ASK": "1"}):
        t = Terminal([launcher, "a.apk"], environment(tmp, APP=crash, PLAIN="1", APKSIM_JAVA=java, **more))
        check(f"a crash at a terminal asks nothing {more}", silent(t, 10) and t.out.count("ran:") == 1, t.out)
    env = environment(tmp, APKSIM_JAVA=java)
    t = Terminal([launcher, "--after-crash", "10", "default.txt", "art", "a.apk"], env)
    check("--after-crash asks nothing and starts no engine", silent(t, 10) and "window-open" not in t.out, t.out)
    for args in (("report",), ("report", "--print")):
        t = Terminal([launcher, *args], env)
        check(f"apksim {' '.join(args)} only prints", silent(t, 0) and "NoSuchMethodError" in t.out and "secret" not in t.out, t.out)

    # The native summary's record: nothing of the command line, which hs_err holds.
    shutil.rmtree(os.path.join(tmp, "state"))
    scratch = os.path.join(tmp, "state/tmp/1")
    os.makedirs(scratch)
    with open(scratch + "/hs.log", "w") as f:
        f.write("#  SIGSEGV (0xb) at pc=0x0000000100001010, pid=1, tid=2\n# Problematic frame:\n# C  0x0000000100001010\n\n"
                "Command Line: -Dx dev.apksim.Main --env TOKEN=sentinel-env --header Authorization:sentinel-header a.apk\n"
                "Environment Variables:\nTOKEN=sentinel-env\n\n")
    subprocess.run([launcher, "--crash-summary", scratch + "/hs.log", "134"], env=env, stderr=subprocess.DEVNULL)
    native = os.path.join(tmp, "state/cache/crashes/native.txt")
    text = open(native).read() if os.path.exists(native) else ""
    check("a record holds no --env or --header value", "native crash" in text and "sentinel" not in text, text)


with tempfile.TemporaryDirectory(prefix="fork-crash-") as tmp:
    tmp = os.path.realpath(tmp)
    with open(tmp + "/browser", "w") as f:
        f.write(f'#!/bin/sh\nprintf "%s" "$1" > "{tmp}/opened"\n')
    os.chmod(tmp + "/browser", 0o755)
    checks(tmp)
sys.exit(1 if offer.failed else 0)
