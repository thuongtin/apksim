#!/usr/bin/env python3
"""No check leaves its temporary files behind.

Usage: check-temp-files.py [--self-test]
Reads the sources of scripts/*.sh and scripts/*.py; runs nothing. Nobody notices one folder more in $TMPDIR: one Mac had
3,400 entries of them after two days of CI's quick checks. `# temp: REASON` on the line that makes a file says what
becomes of it instead, for rules 2 and 3.
1. Java. A dev.apksim *Check class that makes a temporary file (Files.createTemp...) is only started with a temporary
   folder of the script's own, whether or not the class removes its files: one that fails ends with System.exit, which
   runs no `finally`. That is `java_check` (scripts/java-check.sh), or -Djava.io.tmpdir="$DIR" with a DIR rule 2 holds
   for. $TMPDIR would not do: a Mac's JVM does not read it.
2. Shell. What mktemp gives is put in a variable of its own, and an EXIT trap removes that variable, itself or through a
   function it calls. A later EXIT trap replaces the first, so it has to remove it too (`trap - EXIT` comes right after
   an `rm` of it), and no `exec COMMAND` follows, because a script that became another program runs no trap. A subshell
   has traps of its own. The trap that java-check.sh sets for $T is held to the same.
   `cd "$(mktemp -d)"` is refused: when mktemp fails, `cd ""` succeeds, and what the trap removes is the current folder.
3. Python. What mkdtemp, mkstemp, mktemp or delete=False gives is removed by some line of the script, or the folder is
   check_folder.py's, which goes when the check passed and is named when it did not.

What it does not see. It matches lines, and follows no control flow:
- a Python script that removes its file on one way out only (a plain rmtree at the end that a failure does not reach);
  one with `tempfile.tempdir =` is not read any further, and neither is one that runs a class by a name it puts together;
- a subshell over several lines whose `(` or `)` is not the only thing on its line; a shell trap set only on some way
  through, a variable given another value before the trap runs (java-check.sh's $T too), or one of the same name in two
  functions; an `rm` without -r of a folder; what a here document or a quoted `bash -c` text does;
- a `java_check` given a -Djava.io.tmpdir of its own, and a class run by a java that is in a variable;
- files made at a name the script chose itself (> /tmp/x), by a program it runs, or by a class not named *Check;
- a kill -9, which nothing cleans up after; and scripts in other folders (scripts/hooks, testapks, docker, .github).
Exits 1 with a line for each that breaks a rule.
"""
import os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA_TEMP = re.compile(r"\b(?:Files|File)\.createTemp\w+\(")
PY_TEMP = re.compile(r"\b(?:mkdtemp|mkstemp|tempfile\.mktemp)\(|delete\s*=\s*False")
PY_NAMES = re.compile(r"\s*(?:with\b.*\bas\s+(\w+):|([\w.]+(?:\s*,\s*[\w.]+)*)\s*=[^=])")
HEREDOC = re.compile(r"(?<!<)<<(?!<)(-?)\s*\\?(['\"]?)([A-Za-z_]\w*)\2")
TRAP = re.compile(r"\btrap\s+(?:--\s+)?('[^']*'|\"(?:\\.|[^\"\\])*\"|[\w-]+)((?:\s+(?:EXIT|0|INT|TERM|HUP|QUIT))+)")
EXEC = re.compile(r"(?:^|[;&|{]|\b(?:then|do|else)\b)\s*exec\s+(?![\d{<>&])")
WHY = "one that is to stay says so on this line, `# temp: REASON`"


def commands(text):
    """(line, command) of a shell script, with no comments and no here documents, and a continued command in one."""
    out, end, joined = [], None, None
    for n, line in enumerate(text.split("\n"), 1):
        if end:
            if (line.lstrip("\t") if end[0] else line) == end[1]:
                end = None
            continue
        if joined is None and line.lstrip().startswith("#"):
            continue
        first, line = (n, line) if joined is None else (joined[0], joined[1] + " " + line)
        joined = (first, line[:-1]) if line.endswith("\\") else None
        if joined:
            continue
        out.append((first, line))
        m = HEREDOC.search(line)
        end = m and (m.group(1), m.group(3))
    return out + ([joined] if joined else [])


def functions(cmds):
    """The text of each function of a shell script: one line, or up to the brace in its first line's column."""
    found = {}
    for i, (_, line) in enumerate(cmds):
        m = re.match(r"(\s*)([\w-]+)\s*\(\)\s*[{(]", line)
        if not m:
            continue
        body = [line]
        if not re.search(r"[})]\s*(?:#.*)?$", line):
            for _, more in cmds[i + 1:]:
                body.append(more)
                if re.match(m.group(1) + r"[})]", more):
                    break
        found[m.group(2)] = "\n".join(body)
    return found


def removes(text, var, funcs, depth=3):
    """Whether shell text removes $var itself (not only something in it), or calls a function that does."""
    if re.search(r"\brm\s[^;&|\n]*\$(?:%s|\{%s\})(?!\w)(?!\"?/)" % (var, var), text):
        return True
    return depth > 0 and any(re.search(r"(?<![\w$-])%s(?![\w-])" % re.escape(name), text) and removes(body, var, funcs, depth - 1)
                             for name, body in funcs.items())


def subshells(cmds):
    """For each command, the index of the line that opens the block it is in, `(` or `name() (` to a `)` in the same
    column; None outside one. A subshell has its own EXIT trap, and leaves the script's alone."""
    within, open_ = [], []
    for i, (_, line) in enumerate(cmds):
        if open_ and re.match(open_[-1][1] + r"\)", line):
            open_.pop()
        within.append(open_[-1][0] if open_ else None)
        m = re.match(r"(\s*)(?:[\w-]+\s*\(\)\s*)?\(\s*(?:#.*)?$", line)
        if m:
            open_.append((i, m.group(1)))
    return within


def exit_traps(cmds):
    """(index, position, text or None for `trap - EXIT`) of each EXIT trap."""
    return [(i, m.start(), None if m.group(1) == "-" else m.group(1)) for i, (_, line) in enumerate(cmds)
            for m in TRAP.finditer(line) if re.search(r"\b(?:EXIT|0)\b", m.group(2))]


def in_subshell(line, at):
    """Whether a parenthesis of this line is open there: $(...) and (...) are subshells too."""
    depth = 0
    for c in line[:at]:
        depth = depth + 1 if c == "(" else max(0, depth - 1) if c == ")" else depth  # a case's `x)` closes nothing
    return depth > 0


def variable_goes(cmds, i, var, held=False):
    """What is wrong with how $var, made in command i, is removed; None when nothing is. held: that command also set a
    trap that removes it."""
    funcs, within = functions(cmds), subshells(cmds)
    shell = lambda j, at: ("line", j) if in_subshell(cmds[j][1], at) else within[j]
    made = re.search(r"\b%s=" % re.escape(var), cmds[i][1])
    own = shell(i, made.start() if made else 0)
    traps = [t for t in exit_traps(cmds) if shell(t[0], t[1]) == own]
    held = held or any(text and removes(text, var, funcs) for j, _, text in traps if j < i)
    for j, at, text in (t for t in traps if t[0] >= i):
        if text is None:
            just_before = "\n".join(line for _, line in cmds[max(i, j - 2):j]) + "\n" + cmds[j][1][:at]
            if not removes(TRAP.sub("", just_before), var, {}):
                return f"line {cmds[j][0]} takes the EXIT trap away before ${var} is removed"
        elif removes(text, var, funcs):
            held = True
        elif held:
            return f"the EXIT trap of line {cmds[j][0]} replaces the one that removes ${var}"
    if not held:
        return f"no EXIT trap removes ${var}"
    for j, (n, line) in enumerate(cmds[i:], i):
        if any(shell(j, m.start()) == own for m in EXEC.finditer(line)):
            return f"line {n} execs another program, so the EXIT trap that removes ${var} never runs"
    return None


def shell_leaves(text):
    """(line, what is wrong) for each mktemp of a shell script that breaks rule 2."""
    cmds, bad = commands(text), []
    for i, (n, line) in enumerate(cmds):
        if not re.search(r"(?:\$\(|`)\s*(?:command\s+)?mktemp\b", line) and not re.match(r"\s*mktemp\b", line) or "# temp: " in line:
            continue
        if re.search(r"\bcd\s[^;&|]*(?:\$\(|`)\s*mktemp\b", line):
            bad.append((n, "cd into what mktemp gives: when it fails, this is the current folder. Two steps: T=\"$(mktemp -d)\"; cd \"$T\""))
            continue
        names = re.findall(r"\b(\w+)=\"?(?:\$\{\w+:-)?(?:\$\(|`)\s*(?:command\s+)?mktemp\b(?![^()]*\)/)", line)
        if not names:
            bad.append((n, "a temporary file in no variable of its own: nothing can remove it"))
        bad += [(n, wrong) for wrong in (variable_goes(cmds, i, var) for var in names) if wrong]
    return bad


def shell_runs(text, cls):
    """(line, what is wrong) for each time a shell script starts `cls` with no temporary folder of its own."""
    cmds, bad = commands(text), []
    for n, line in cmds:
        if not re.search(r"\s%s(?![\w.])" % re.escape(cls), line):
            continue
        if re.search(r"\bjava_check\s", line):
            at = next((i for i, (_, c) in enumerate(cmds) if re.search(r"^\s*(?:\.|source)\s.*\bjava-check\.sh\b", c)), None)
            wrong = "java_check without scripts/java-check.sh" if at is None else variable_goes(cmds, at, "T", held=True)
            if wrong:
                bad.append((n, wrong))
        elif re.search(r"/java\b|\bjava\s", line):
            m = re.search(r"-Djava\.io\.tmpdir=\"?\$\{?(\w+)", line)
            made = m and next((i for i, (_, c) in enumerate(cmds) if re.search(r"\b%s=.*\bmktemp\b" % m.group(1), c)), None)
            wrong = variable_goes(cmds, made, m.group(1)) if made is not None else "no temporary folder of the script's own"
            if wrong:
                bad.append((n, wrong))
    return bad


def python_leaves(text):
    """(line, what is wrong) for each temporary file of a Python script that no line of it removes."""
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
            left.append((i, "a temporary file nothing removes"))
    return left


def self_test():
    def lines(found):
        return [n for n, _ in found]
    trap = "trap 'rm -rf \"$T\"' EXIT\n"
    good = 'T="$(mktemp -d)"; ' + trap
    cls = "dev.apksim.XCheck"
    # Shell: the ways a folder was, or would have been, left.
    assert shell_leaves(good) == [] and shell_leaves('T="$(mktemp -d)"\necho a\n' + trap) == []
    assert lines(shell_leaves('a=1\nT="$(mktemp -d)"\n')) == [2]                                   # no trap
    assert lines(shell_leaves('T="$(mktemp -d)"\necho\nrm -rf "$T"\n')) == [1]                     # only when it passes
    assert "replaces" in shell_leaves(good + "trap 'kill $P' EXIT\n")[0][1]
    assert shell_leaves(good + "trap 'kill $P; rm -rf \"$T\"' EXIT\n") == []
    assert "no EXIT trap removes $T" == shell_leaves('T="$(mktemp -d)"; trap \'rm -rf "$U"\' EXIT\n')[0][1]
    assert lines(shell_leaves('T="$(mktemp -d)"; trap \'rm -rf "$T/x" "$TWO"\' EXIT\n')) == [1]     # not $T itself
    assert lines(shell_leaves('T="$(mktemp -d)"; trap \'rm -rf "$T"\' INT TERM\n')) == [1]
    assert "execs" in shell_leaves(good + '"$A" && exit\nexec "$JDK/bin/java" -cp a.jar x\n')[0][1]
    assert "execs" in shell_leaves(good + 'if a; then exec b; fi\n')[0][1]
    assert shell_leaves(good + "exec 3<>/dev/tcp/h/1\nexec 9>&-\n(exec a)\nx) b=$(c; exec a) ;;\nfind . -exec rm {} +\n") == []
    assert shell_leaves('T="${OUT:-$(mktemp -d)}"\n[[ -n "${OUT:-}" ]] || ' + trap) == []
    assert shell_leaves("exec_it() { :; }\n" + good) == []
    assert "takes the EXIT trap away" in shell_leaves(good + "a || { trap - EXIT; exit 2; }\n")[0][1]
    assert shell_leaves(good + 'a || { rm -rf "$T"; trap - EXIT; exit 2; }\n') == []
    assert shell_leaves(good + 'rm -rf "$T"\ntrap - EXIT\n') == []
    assert "current folder" in shell_leaves('T="$(cd "$(mktemp -d)" && pwd -P)"; ' + trap)[0][1]
    assert shell_leaves('T="$(mktemp -d)"; T="$(cd "$T" && pwd -P)"\n' + trap) == []
    assert "no variable" in shell_leaves('F="$(mktemp -d)/x"; trap \'rm -f "$F"\' EXIT\n')[0][1]
    assert "no variable" in shell_leaves('a "$(mktemp)"\n')[0][1]
    assert shell_leaves('cleanup() {\n  kill 1\n  rm -rf "$T"\n}\nT="$(mktemp -d)"\ntrap cleanup EXIT\n') == []
    assert lines(shell_leaves('cleanup() {\n  kill 1\n}\nT="$(mktemp -d)"\nrm -rf "$T"\ntrap cleanup EXIT\n')) == [4]
    assert shell_leaves('T=""; trap \'rm -rf "${T}"\' EXIT\nT="$(mktemp -d)"\n') == []
    assert shell_leaves('T="$(mktemp -d)"  # temp: stays, the last line names it\n# X="$(mktemp)"\n') == []
    assert shell_leaves("cat > a <<'EOF'\nX=\"$(mktemp)\"\nEOF\n") == [] and lines(shell_leaves('cat <<EOF\nEOF\nX="$(mktemp)"\n')) == [3]
    block = "(\nOUT=a\ntrap 'kill $P' EXIT\nexec b\n) > c\n"                                         # traps of its own
    assert shell_leaves(good + block) == [] and shell_leaves(good + "f() (  # why\n  trap 'kill $P' EXIT\n)\n") == []
    assert shell_leaves(good + "( trap 'kill $P' EXIT; a )\n") == []
    assert shell_leaves('( T="$(mktemp -d)"; ' + trap.strip() + "; a )\n") == []
    assert "replaces" in shell_leaves(good + block + "trap 'kill $P' EXIT\n")[0][1]
    assert lines(shell_leaves('T="$(mktemp -d)"\n( ' + trap.strip() + "; a )\n")) == [1]
    assert lines(shell_leaves('T="$(mktemp -d)"\n(\n' + trap + ")\n")) == [1]                     # not the script's
    assert lines(shell_leaves(good + '(\n  T="$(mktemp -d)"\n)\n')) == [3]
    assert shell_leaves('f() (\n  T="$(mktemp -d)"; ' + trap + ")\n") == []
    # Java.
    run = '"$JDK/bin/java" -Djava.io.tmpdir="$T" \\\n  dev.apksim.XCheck\n'
    assert shell_runs(good + run, cls) == []
    assert lines(shell_runs(good + '"$JDK/bin/java" -cp a.jar dev.apksim.XCheck\n', cls)) == [2]
    assert lines(shell_runs(good + 'java \\\n  -cp a.jar x\n"$JDK/bin/java" \\\n  dev.apksim.XCheck "$1"', cls)) == [4]
    assert lines(shell_runs(run, cls)) == [1]                                                       # nobody's $T
    assert lines(shell_runs(good + '"$JDK/bin/java" -Djava.io.tmpdir=/tmp dev.apksim.XCheck\n', cls)) == [2]
    assert "execs" in shell_runs(good + "exec " + run, cls)[0][1]
    assert "no EXIT trap" in shell_runs('U="$(mktemp -d)"\n' + good + run.replace("$T", "$U"), cls)[0][1]
    assert shell_runs("# java dev.apksim.XCheck\njava dev.apksim.XCheckTwo", cls) == []
    assert shell_runs('source "$ROOT/scripts/java-check.sh"\njava_check -cp a dev.apksim.XCheck\n', cls) == []
    sourced = 'source "$ROOT/scripts/java-check.sh"\n%sjava_check -cp a dev.apksim.XCheck\n'
    assert "replaces" in shell_runs(sourced % "trap 'kill $P' EXIT\n", cls)[0][1]
    assert "takes the EXIT trap away" in shell_runs(sourced % "trap - EXIT\n", cls)[0][1]
    assert "execs" in shell_runs(sourced % "" + "exec b\n", cls)[0][1]
    assert shell_runs(sourced % trap, cls) == [] and shell_runs(sourced % "(\ntrap 'kill $P' EXIT\n)\n", cls) == []
    assert lines(shell_runs("java_check -cp a dev.apksim.XCheck\n", cls)) == [1]
    # Python.
    assert lines(python_leaves("a = 1\nd = tempfile.mkdtemp()\n")) == [2]
    assert python_leaves("d = tempfile.mkdtemp()  # temp: stays, its pictures are to look at\n") == []
    assert lines(python_leaves("d = tempfile.mkdtemp()\nos.replace(a, b)\n")) == [1]
    assert lines(python_leaves("f(tempfile.mkdtemp())\n")) == [1]
    assert lines(python_leaves("p = tempfile.mktemp()\nwith NamedTemporaryFile(delete = False) as f:\n    pass\n")) == [1, 2]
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
    names = sorted(os.listdir(os.path.join(ROOT, "scripts")))
    shell = {n: read(f"scripts/{n}") for n in names if n.endswith(".sh")}
    python = {n: read(f"scripts/{n}") for n in names if n.endswith(".py") and n != os.path.basename(__file__)}
    bad, seen = [], {"class": 0, "shell script": 0, "Python script": 0}
    src = os.path.join(ROOT, "runtime/src/main/java")
    for folder, _, files in sorted(os.walk(src)):
        for name in sorted(n for n in files if n.endswith("Check.java")):
            path = os.path.relpath(os.path.join(folder, name), ROOT)
            if not JAVA_TEMP.search(read(path)):
                continue
            seen["class"] += 1
            cls = os.path.relpath(os.path.join(folder, name), src)[:-len(".java")].replace(os.sep, ".")
            word = re.compile(r"(?<![\w.])%s(?![\w.])" % re.escape(cls))
            runs = [n for n, text in {**shell, **python}.items() if word.search(text)]
            if not runs:
                bad.append(f"{path}: makes temporary files, and no script starts it with a folder for them")
            bad += [f"scripts/{n}:{line}: starts {cls}, which makes temporary files: {wrong}"
                    for n in runs if n in shell for line, wrong in shell_runs(shell[n], cls)]
            bad += [f"scripts/{n}: starts {cls}, which makes temporary files, without -Djava.io.tmpdir="
                    for n in runs if n in python and "-Djava.io.tmpdir=" not in python[n]]
    for n, text in shell.items():
        seen["shell script"] += any("mktemp" in line for _, line in commands(text))
        bad += [f"scripts/{n}:{line}: {wrong}" + (f"; {WHY}" if "current folder" not in wrong else "") for line, wrong in shell_leaves(text)]
    for n, text in python.items():
        seen["Python script"] += bool(PY_TEMP.search(text))
        bad += [f"scripts/{n}:{line}: {wrong}; {WHY}" for line, wrong in python_leaves(text)]
    for line in bad:
        print("FAIL " + line)
    # Fewer than these, and it is the patterns that no longer match the sources.
    few = [f"{n} of kind {kind}" for (kind, n), least in zip(seen.items(), (10, 40, 15)) if n < least]
    if few:
        print("FAIL too few files that make temporary files were found: " + ", ".join(few))
    if bad or few:
        sys.exit(1)
    print("check-temp-files: ok, " + ", ".join(f"{n} {kind}{'es' if kind == 'class' else 's'}" for kind, n in seen.items())
          + " that make temporary files")


if __name__ == "__main__":
    main()
