#!/usr/bin/env python3
"""Checks the Python scripts for a name nothing in the file gives them: an import taken out while a line still needs it
shows only when that line runs, and `apksim maestro` needs grpcio, adb and Maestro to get that far. Also runs
maestro.py, with a stand-in for grpcio, to where it says adb is missing."""
import ast, builtins, os, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GIVEN = set(dir(builtins)) | {"__file__", "__builtins__"}


def unbound(source, name):
    """(line, name) of each name read that the file binds nowhere, in whatever scope: few mistakes missed, none made up."""
    tree, bound, read = ast.parse(source, name), set(GIVEN), []
    for n in ast.walk(tree):
        if isinstance(n, (ast.Import, ast.ImportFrom)):
            if any(a.name == "*" for a in n.names):
                return []
            bound |= {(a.asname or a.name).split(".")[0] for a in n.names}
        elif isinstance(n, ast.Name):
            read.append((n.lineno, n.id)) if isinstance(n.ctx, ast.Load) else bound.add(n.id)
        elif isinstance(n, ast.arg):
            bound.add(n.arg)
        elif isinstance(getattr(n, "name", None), str):  # def, class, except ... as, case ... as
            bound.add(n.name)
        elif getattr(n, "rest", None):  # case {**rest}
            bound.add(n.rest)
    return [(line, x) for line, x in read if x not in bound]


assert unbound("import os\nshutil.which(os.sep)\n", "x") == [(2, "shutil")], "the check itself misses a name"
failed = 0
for folder, _, files in os.walk(os.path.join(ROOT, "scripts")):
    for f in sorted(files):
        if f.endswith(".py"):
            path = os.path.join(folder, f)
            with open(path, encoding="utf-8") as s:
                for line, x in unbound(s.read(), path):
                    print(f"FAIL {os.path.relpath(path, ROOT)}:{line}: nothing gives it the name {x}")
                    failed = 1

with tempfile.TemporaryDirectory(prefix="python-names-check-") as d:
    with open(os.path.join(d, "grpc.py"), "w") as s:
        s.write("class GenericRpcHandler: pass\n")
    r = subprocess.run([sys.executable, "-B", os.path.join(ROOT, "scripts", "maestro.py"), "x", "y"], text=True,
                       capture_output=True, env={**os.environ, "PYTHONPATH": d, "PATH": d})
    if "cannot find adb on PATH" not in r.stderr:
        print("FAIL maestro.py did not get to its look for adb:\n" + r.stderr)
        failed = 1
if not failed:
    print("python-names-check: all passed")
sys.exit(failed)
