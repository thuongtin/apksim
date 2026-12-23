#!/usr/bin/env python3
"""No check leaves its temporary files behind.

Usage: check-temp-files.py [--self-test]
Reads the sources; runs nothing. A check that ends with System.exit or sys.exit runs no `finally` it has not reached,
and nobody notices one folder more in $TMPDIR: one Mac had 3,400 entries of them after two days of CI's quick checks.
1. A dev.apksim *Check class that makes a temporary file (Files.createTemp...) removes it itself, or each script that
   starts it gives it a folder of the script's own (-Djava.io.tmpdir=, removed by an EXIT trap). $TMPDIR would not do:
   a Mac's JVM does not read it.
2. A Python script that asks for a temporary file it has to remove itself (mkdtemp, mkstemp, delete=False) removes it, or
   says on that line what becomes of it: `# temp: REASON`.
Exits 1 with a line for each that does neither.
"""
import os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA_TEMP = re.compile(r"(?:(\w+)\s*=\s*)?\b(?:Files|File)\.createTemp\w+\(")
PY_TEMP = re.compile(r"\b(?:mkdtemp|mkstemp)\(|delete=False")
PY_NAMES = re.compile(r"\s*(?:with\b.*\bas\s+(\w+):|([\w.]+(?:\s*,\s*[\w.]+)*)\s*=[^=])")


def java_leaves(text):
    """The lines of a class that make a temporary file no line of it removes."""
    left = []
    for m in JAVA_TEMP.finditer(text):
        var = m.group(1)
        if not var or not re.search(r"(?:\w*[dD]elete\w*|\bwalk)\(\s*%s\s*\)|\b%s\.delete" % (var, var), text):
            left.append(text.count("\n", 0, m.start()) + 1)
    return left


def runs_without_folder(text, cls):
    """The lines of a shell script that start `cls` with no temporary folder of the script's own."""
    text = "\n".join("" if line.lstrip().startswith("#") else line for line in text.split("\n"))
    text = re.sub(r"\\\n", lambda m: "\\\0", text)  # one command, one line
    bad, line = [], 1
    for command in text.split("\n"):
        if re.search(r"/java\b.*\s%s(?![\w.])" % re.escape(cls), command) and not (
                "-Djava.io.tmpdir=" in command and re.search(r"trap .*EXIT", text)):
            bad.append(line)
        line += 1 + command.count("\0")
    return bad


def python_leaves(text):
    """The lines of a script that make a temporary file no line of it removes, nor says why it stays."""
    if "tempfile.tempdir = " in text:  # every one is in a folder that goes
        return []
    left = []
    for i, line in enumerate(text.split("\n"), 1):
        if not PY_TEMP.search(line) or "# temp: " in line:
            continue
        m = PY_NAMES.match(line)
        name = m and "(?:%s)" % "|".join(re.escape(n.strip()) for n in (m.group(1) or m.group(2)).split(","))
        if not name or not re.search(r"\b(?:rmtree|rmdir|unlink|remove|replace|rename)\W+(?:\w+\W+)?%s\b|\b%s(?:\.name\))?\.(?:unlink|replace|rename)\("
                                     % (name, name), text):
            left.append(i)
    return left


def self_test():
    java = 'Path dir = Files.createTempDirectory("x");\n%s\n'
    assert java_leaves(java % "System.exit(0);") == [1]
    assert java_leaves(java % 'Files.delete(dir.resolve("a"));') == [1]
    assert java_leaves(java % "deleteTree(dir);") == [] and java_leaves(java % "try (var w = Files.walk(dir)) {") == []
    assert java_leaves('File f = File.createTempFile("x", ".wav");\nf.deleteOnExit();') == []
    assert java_leaves('new Journey(Files.createTempFile("x", ".json"));') == [1]
    trap = "trap 'rm -rf \"$T\"' EXIT\n"
    assert runs_without_folder(trap + '"$JDK/bin/java" -cp a.jar dev.apksim.XCheck\n', "dev.apksim.XCheck") == [2]
    assert runs_without_folder(trap + 'java \\\n  -cp a.jar x\n"$JDK/bin/java" \\\n  dev.apksim.XCheck "$1"', "dev.apksim.XCheck") == [4]
    assert runs_without_folder('"$JDK/bin/java" -Djava.io.tmpdir="$T" dev.apksim.XCheck', "dev.apksim.XCheck") == [1]
    assert runs_without_folder(trap + '"$JDK/bin/java" -Djava.io.tmpdir="$T" \\\n  dev.apksim.XCheck', "dev.apksim.XCheck") == []
    assert runs_without_folder("# java dev.apksim.XCheck\njava dev.apksim.XCheckTwo", "dev.apksim.XCheck") == []
    assert python_leaves("a = 1\nd = tempfile.mkdtemp()\n") == [2]
    assert python_leaves("d = tempfile.mkdtemp()  # temp: stays, its pictures are to look at\n") == []
    assert python_leaves("d = tempfile.mkdtemp()\nos.replace(a, b)\n") == [1]
    assert python_leaves("f(tempfile.mkdtemp())\n") == [1]
    assert python_leaves("tempfile.tempdir = d.name\nf(tempfile.mkdtemp())\n") == []
    assert python_leaves("fd, path = tempfile.mkstemp()\nos.unlink(path)\n") == []
    assert python_leaves("with tempfile.NamedTemporaryFile(delete=False) as out:\n    pass\nPath(out.name).replace(x)\n") == []
    assert python_leaves("d = tempfile.mkdtemp()\natexit.register(shutil.rmtree, d, ignore_errors=True)\n") == []
    print("check-temp-files: self-test ok")


def main():
    if "--self-test" in sys.argv[1:]:
        return self_test()
    def read(path):
        with open(os.path.join(ROOT, path), encoding="utf-8") as f:
            return f.read()
    scripts = sorted(os.listdir(os.path.join(ROOT, "scripts")))
    shell = {n: read(f"scripts/{n}") for n in scripts if n.endswith(".sh")}
    bad, seen = [], 0
    src = os.path.join(ROOT, "runtime/src/main/java")
    for folder, _, names in sorted(os.walk(src)):
        for name in sorted(n for n in names if n.endswith("Check.java")):
            path = os.path.relpath(os.path.join(folder, name), ROOT)
            text = read(path)
            seen += bool(JAVA_TEMP.search(text))
            left = java_leaves(text)
            if not left:
                continue
            cls = os.path.relpath(os.path.join(folder, name), src)[:-len(".java")].replace(os.sep, ".")
            runs = [(n, runs_without_folder(t, cls)) for n, t in shell.items() if re.search(r"\s%s(?![\w.])" % re.escape(cls), t)]
            if not runs:
                bad.append(f"{path}:{left[0]}: makes a temporary file it does not remove, and no script gives it a folder")
            bad += [f"scripts/{n}:{line}: starts {cls} without -Djava.io.tmpdir= of its own; {name}:{left[0]} leaves a file there"
                    for n, lines in runs for line in lines]
    for name in (n for n in scripts if n.endswith(".py") and n != os.path.basename(__file__)):
        text = read(f"scripts/{name}")
        seen += bool(PY_TEMP.search(text))
        bad += [f"scripts/{name}:{line}: a temporary file nothing removes" for line in python_leaves(text)]
    for line in bad:
        print("FAIL " + line)
    if seen < 20:
        bad.append("")
        print(f"FAIL only {seen} files that make temporary files were found: the patterns no longer match the sources")
    if bad:
        sys.exit(1)
    print(f"check-temp-files: {seen} files make temporary files, and each removes them or says why not")


if __name__ == "__main__":
    main()
