#!/usr/bin/env python3
"""Checks, on a Mac, what an app shell holds when apksim-app has a release's signature (apksim-client shell).

macOS calls a bundle around a file signed by a certificate damaged, and the launch stays at _dyld_start behind that
dialog. So the shells of a release must hold a copy signed by nobody. Needs no key, no JDK and no window: apksim-app is
signed here as sign-macos.py signs it, but ad hoc, and the JDK is a stand-in. Nothing it starts can raise the dialog.

Usage: app-shell-check.py [--client FILE.c]   (--client builds another apksim-client, to see it fail)
"""
import argparse, glob, importlib.util, os, plistlib, shutil, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
failures = []


def check(what, ok, detail=""):
    print(("ok   " if ok else "FAIL ") + what + ("" if ok else f": {detail}"), flush=True)
    if not ok:
        failures.append(what)


def run(*args):
    subprocess.run(args, check=True, capture_output=True)


def release_entitlements():
    spec = importlib.util.spec_from_file_location("sign_macos", os.path.join(ROOT, "scripts/sign-macos.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.JAVA_ENTITLEMENTS


def signature(path):
    """codesign's description and the entitlements of the file, read from a copy outside any bundle: inside one,
    codesign takes the program for the bundle, whose Info.plist no shell's signature covers."""
    with tempfile.TemporaryDirectory() as d:
        copy = shutil.copyfile(path, d + "/program")
        verified = subprocess.run(["codesign", "--verify", "--strict", copy], capture_output=True).returncode == 0
        text = subprocess.run(["codesign", "-dvvv", copy], capture_output=True, text=True).stderr
        xml = subprocess.run(["codesign", "-d", "--entitlements", "-", "--xml", copy], capture_output=True).stdout
    return verified, text, plistlib.loads(xml) if xml else {}


def read(path):
    with open(path, "rb") as f:
        return f.read()


def main():
    if sys.platform != "darwin":
        print("app-shell-check: skipped, app shells are the Mac's")
        return
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client", default=os.path.join(ROOT, "native/apksim-client.c"))
    args = parser.parse_args()
    entitlements = release_entitlements()
    with tempfile.TemporaryDirectory() as tmp:
        tmp = os.path.realpath(tmp)
        os.makedirs(tmp + "/bin")
        os.makedirs(tmp + "/jdk/bin")
        os.makedirs(tmp + "/jdk/lib")
        client, stub, java = tmp + "/bin/apksim-client", tmp + "/bin/apksim-app", tmp + "/jdk/bin/java"
        run("cc", "-O2", "-o", client, args.client)
        build_stub = ["cc", "-O2", "-framework", "Foundation", "-framework", "CoreFoundation", "-lobjc",
                      os.path.join(ROOT, "native/apksim-app.c"), "-o"]
        run(*build_stub, tmp + "/linked")
        # The next build of apksim-app: other bytes under the signature.
        run(*build_stub, tmp + "/next", "-Wl,-sectcreate,__TEXT,__next," + os.path.join(ROOT, "native/apksim-app.c"))
        with open(tmp + "/java.c", "w") as f:
            f.write('#include <stdio.h>\nint main(void) { puts("plain java"); return 0; }\n')
        run("cc", "-o", java, tmp + "/java.c")
        with open(tmp + "/jli.c", "w") as f:
            f.write('#include <stdio.h>\nint JLI_Launch(void) { puts("from the shell"); return 0; }\n')
        run("cc", "-dynamiclib", "-o", tmp + "/jdk/lib/libjli.dylib", tmp + "/jli.c")
        with open(tmp + "/java.plist", "wb") as f:
            plistlib.dump(entitlements, f)

        def release_stub(linked="linked"):
            shutil.copyfile(f"{tmp}/{linked}", stub)
            os.chmod(stub, 0o755)
            run("codesign", "--force", "--options", "runtime", "--sign", "-", "--identifier", "apksim-app",
                "--entitlements", tmp + "/java.plist", stub)

        def launch(state):
            r = subprocess.run([client, "shell", state, java, java, "-version"], capture_output=True, text=True, timeout=60)
            return r.stdout.strip(), r.stderr.strip()

        def programs(state):
            return sorted(glob.glob(glob.escape(state) + "/*/*.app/Contents/MacOS/java"))

        def signed_well(state):
            found = programs(state)
            if len(found) != 16:
                return False, f"{len(found)} shells"
            for path in found:
                verified, text, has = signature(path)
                if not (verified and "Identifier=dev.apksim.shell\n" in text and "(adhoc,runtime)" in text
                        and "TeamIdentifier=not set" in text and has == entitlements):
                    return False, f"{path}: verified={verified} {text} {has}"
            return True, ""

        release_stub()
        state = tmp + "/shells"
        out = launch(state)
        check("a release's apksim-app starts from a shell", out[0] == "from the shell", out)
        ok, detail = signed_well(state)
        check("every shell's program is signed by nobody, hardened, with java's entitlements", ok, detail)

        def inodes():
            return [os.stat(p).st_ino for p in programs(state) + sorted(glob.glob(state + "/java-*"))]

        before = inodes()
        launch(state)
        check("a second launch signs and copies nothing", inodes() == before and len(before) == 17, (before, inodes()))

        # What an earlier version left: the shell's program a clone of the release's own.
        for path in programs(state):
            os.unlink(path)
            shutil.copy(stub, path)
        out = launch(state)
        ok, detail = signed_well(state)
        check("shells an earlier version filled are made anew", ok and out[0] == "from the shell", (out, detail))

        copies = glob.glob(state + "/java-*")
        old = [read(p) for p in programs(state)]
        release_stub("next")
        # What a client killed while signing leaves. No process has the number.
        for left in (".999999", ".999999.cstemp"):
            open(f"{state}/java-0{left}", "w").close()
        launch(state)
        ok, detail = signed_well(state)
        new = glob.glob(state + "/java-*")
        check("a changed apksim-app renews the shells and drops the last copy",
              ok and len(new) == 1 and new != copies and all(a != read(b) for a, b in zip(old, programs(state))),
              (detail, copies, new))

        def falls_back(name, why):
            other = f"{tmp}/{name}"
            out = launch(other)
            left = [p for p in glob.glob(other + "/**", recursive=True) if os.path.isfile(p) and not p.endswith(".lock")]
            check(f"{name}: plain java, one line, nothing left",
                  out[0] == "plain java" and why in out[1] and "\n" not in out[1] and not left, (out, left))

        # codesign refuses a Mach-O file cut short.
        with open(stub, "r+b") as f:
            f.truncate(os.path.getsize(stub) // 3)
        falls_back("when codesign fails", "codesign could not sign apksim-app")
        release_stub()
        # With the bit for "the user allowed it" (0x40): should the client ever run the file all the same, macOS asks nobody.
        run("xattr", "-w", "com.apple.quarantine", "00c1;00000000;check;", stub)
        falls_back("a quarantined apksim-app", "quarantined")

        shutil.copyfile(tmp + "/linked", stub)
        run("xattr", "-c", stub)
        local = tmp + "/local"
        out = launch(local)
        check("a local build's shells hold apksim-app itself",
              out[0] == "from the shell" and all(read(p) == read(stub) for p in programs(local))
              and not glob.glob(local + "/java-*"), out)
    if failures:
        sys.exit(f"app-shell-check: {len(failures)} failed")


if __name__ == "__main__":
    main()
