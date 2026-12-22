#!/usr/bin/env python3
"""Checks this fork's record of its own changes (fork/README.md): each entry in fork/changes/ has every field, and the
files under its Touches and the scripts in its Proof still exist, so a sync from upstream that loses one is noticed.

Usage: check-fork-changes.py [--self-test]
Prints a line per problem, naming the entry, and exits 1 if there is any. With no entries there is nothing to check.
It does not run the proofs. --self-test: made-up entries, right and wrong, in a temporary folder.
"""
import os, re, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REQUIRED = ["PR", "Why", "Behavior to keep", "Touches", "Proof", "On upstream sync"]
FIELDS = REQUIRED + ["Depends on"]
GROUPS = ("Upstream files changed:", "New files of the fork:")
FIELD = re.compile(r"^- (%s):(.*)$" % "|".join(FIELDS))
BULLET = re.compile(r"\s*[-*+] (.*)$")
# The files an item starts with: the first other word ends the list.
FILES = re.compile(r"`[^`]+`(?:(?:[,;]| and|, and)? `[^`]+`)*")
# A script's path from the root, not the end of an absolute path, a URL or $DIR/name.
SCRIPT = re.compile(r"(?<![\w./~$+-])(?:\./)?((?:[\w.+-]+/)*[\w.+-]+\.(?:sh|py|js|mjs|cjs|java))(?![\w/])")


def fields(text):
    """The entry's fields and what each says, and the names that come twice."""
    found, twice, name = {}, [], None
    for line in text.splitlines():
        m = FIELD.match(line)
        if m:
            name = m.group(1)
            if name in found:
                twice.append(name)
            found[name] = [m.group(2)]
        elif line.startswith("- "):
            name = None  # a field with another name
        elif name:
            found[name].append(line)
    return {n: "\n".join(lines).strip() for n, lines in found.items()}, twice


def missing(root, path):
    return os.path.isabs(path) or ".." in path.split("/") or not os.path.exists(os.path.join(root, path))


def items(text):
    """Each bullet of a field on one line, with the lines that continue it."""
    found = []
    for line in text.splitlines():
        m = BULLET.match(line)
        if m:
            found.append(m.group(1))
        elif found:
            found[-1] += " " + line.strip()
    return [" ".join(item.split()) for item in found]


def touched(root, text):
    """What is wrong with a Touches field."""
    problems, grouped, files = [], False, 0
    for item in items(text):
        group = next((g for g in GROUPS if item.startswith(g)), None)
        if group:
            grouped = True
            item = item[len(group):].strip()  # its files may start on the same line
            if item.rstrip(".") in ("", "none"):
                continue
        m = FILES.match(item)
        if not m or not grouped:
            problems.append("Touches: '%s' is not a file in backticks under '%s' or '%s'" % ((item[:60],) + GROUPS))
            continue
        folder = ""
        for path in re.findall(r"`([^`]+)`", m.group()):
            files += 1
            if not missing(root, path):
                folder = os.path.dirname(path.rstrip("/"))
            elif "/" in path or not folder or missing(root, folder + "/" + path):  # else: beside the one before it
                problems.append("Touches: no file %s in the repository" % path)
    if not files and not problems:
        problems.append("Touches: names no file")
    return problems


def entry_problems(root, text):
    found, twice = fields(text)
    problems = ["no '%s:' field" % n for n in REQUIRED if n not in found]
    problems += ["'%s:' is empty" % n for n in found if not found[n]]
    problems += ["'%s:' comes twice" % n for n in twice]
    if found.get("PR") and not re.match(r"#\d+\b", found["PR"]):
        problems.append("PR: wants the pull request's number, as #N")
    if found.get("Touches"):
        problems += touched(root, found["Touches"])
    if found.get("Proof"):
        if "`" not in found["Proof"]:
            problems.append("Proof: no command in backticks or a code block")
        problems += ["Proof: no script %s in the repository" % p
                     for p in dict.fromkeys(SCRIPT.findall(found["Proof"])) if missing(root, p)]
    return problems


def check(root):
    """(entries, problems) of the record in [root]; none of either when the folder is empty or not there."""
    folder = os.path.join(root, "fork", "changes")
    names = sorted(n for n in os.listdir(folder) if not n.startswith(".")) if os.path.isdir(folder) else []
    problems = []
    for name in names:
        path = os.path.join(folder, name)
        if not name.endswith(".md") or not os.path.isfile(path):
            problems.append("fork/changes/%s: not an entry (one .md file per change)" % name)
            continue
        with open(path, encoding="utf-8") as f:
            problems += ["fork/changes/%s: %s" % (name, p) for p in entry_problems(root, f.read())]
    return len(names), problems


GOOD = """# A change

- PR: #7
- Why: a reason
  on two lines
- Behavior to keep:
  - it stays
- Touches:
  - Upstream files changed:
    - `apksim`: `some_function`
    - `docs/a.md`, `docs/b.md`: a section
  - New files of the fork:
    - `scripts/proof.sh`
- Proof: after `./gradlew build`, with https://example.invalid/not-here.sh and $DIR/not-here.sh:

  ```bash
  scripts/proof.sh --quick && python3 ./scripts/proof.py
  ```
- On upstream sync: keep both sides
- Depends on: none
"""


def self_test():
    failed = 0

    def expect(what, problems, wanted):
        nonlocal failed
        right = len(problems) == len(wanted) and all(w in p for w, p in zip(wanted, problems))
        failed += not right
        print("%s %s%s" % ("ok  " if right else "FAIL", what, "" if right else ": %s, wanted %s" % (problems, wanted)))

    with tempfile.TemporaryDirectory() as root:
        expect("no fork folder", check(root)[1], [])
        os.makedirs(os.path.join(root, "fork", "changes"))
        expect("an empty folder", check(root)[1], [])
        for path in ("apksim", "docs/a.md", "docs/b.md", "scripts/proof.sh", "scripts/proof.py"):
            os.makedirs(os.path.dirname(os.path.join(root, path)), exist_ok=True)
            open(os.path.join(root, path), "w").close()

        def with_entry(text, name="some-change.md"):
            path = os.path.join(root, "fork", "changes", name)
            with open(path, "w", encoding="utf-8") as f:
                f.write(text)
            problems = check(root)[1]
            os.remove(path)
            return problems

        def changed(old, new):
            assert old in GOOD, old
            return with_entry(GOOD.replace(old, new))

        expect("a whole entry", with_entry(GOOD), [])
        expect("Depends on left out", changed("- Depends on: none\n", ""), [])
        for name in REQUIRED:
            expect("no " + name, changed("- %s:" % name, "- Something else:"),
                   ["some-change.md: no '%s:' field" % name])
        expect("an empty field", changed(" a reason\n  on two lines", ""), ["some-change.md: 'Why:' is empty"])
        expect("a field twice", changed("- Depends on: none", "- Why: again"), ["'Why:' comes twice"])
        expect("a pull request without its number", changed("#7", "to come"), ["PR: wants"])
        expect("a file that is gone", changed("`apksim`", "`gone.sh`"),
               ["some-change.md: Touches: no file gone.sh"])
        expect("the second file of a line is gone", changed("`docs/b.md`", "`docs/c.md`"),
               ["Touches: no file docs/c.md"])
        expect("files on the group's line and the next",
               changed("  - Upstream files changed:\n    - `apksim`: `some_function`\n",
                       "  - Upstream files changed: `apksim`,\n    `docs/a.md`\n"), [])
        expect("a file by its name beside the one before it", changed("`docs/b.md`", "`b.md`"), [])
        expect("a group without files", changed("\n    - `scripts/proof.sh`", " none"), [])
        for how, old, new in (("on the group's line", "fork:\n    - `scripts/proof.sh`", "fork: `gone.sh`"),
                              ("on the next line", "`docs/b.md`", "\n      `gone.sh`"),
                              ("after a semicolon", ", `docs/b.md`", "; `gone.sh`"),
                              ("after ', and'", ", `docs/b.md`", ", and `gone.sh`"),
                              ("in another kind of bullet", "- `scripts/proof.sh`", "* `gone.sh`")):
            expect("a file that is gone " + how, changed(old, new), ["Touches: no file gone.sh"])
        expect("a path outside the repository", changed("`apksim`", "`/bin/sh`"), ["Touches: no file /bin/sh"])
        expect("a file without backticks", changed("`apksim`", "apksim"),
               ["Touches: 'apksim: `some_function`' is not"])
        expect("files in neither group", changed("  - Upstream files changed:\n", ""),
               ["'`apksim`: `some_function`' is not", "'`docs/a.md`, `docs/b.md`: a section' is not"])
        expect("no files", changed(GOOD[GOOD.index("  - Upstream"):GOOD.index("- Proof")], "  the launcher\n"),
               ["Touches: names no file"])
        expect("a script that is gone", changed("./scripts/proof.py", "./scripts/gone.py"),
               ["some-change.md: Proof: no script scripts/gone.py"])
        expect("a proof without a command",
               changed(GOOD[GOOD.index(" after `"):GOOD.index("- On up")], " it was seen to work\n"),
               ["Proof: no command"])
        expect("a file that is no entry", with_entry(GOOD, "some-change.txt"), ["some-change.txt: not an entry"])
    with open(os.path.join(ROOT, "fork", "README.md"), encoding="utf-8") as f:
        example = f.read().split("```markdown\n", 1)[1].split("```", 1)[0]
    expect("fork/README.md's example has the fields checked here",
           [n for n in FIELDS if n not in fields(example)[0]] + [g for g in GROUPS if g not in example], [])
    print("check-fork-changes: %s" % ("%d FAILED" % failed if failed else "self-test passed"))
    return failed


def main():
    if sys.argv[1:] == ["--self-test"]:
        sys.exit(1 if self_test() else 0)
    if sys.argv[1:]:
        sys.exit(__doc__)
    entries, problems = check(ROOT)
    for p in problems:
        print("FAIL " + p)
    if problems:
        print("The format is in fork/README.md. A change is dropped only with its reason there.")
    else:
        print("check-fork-changes: %d entries, every field, file and script there" % entries)
    sys.exit(1 if problems else 0)


if __name__ == "__main__":
    main()
