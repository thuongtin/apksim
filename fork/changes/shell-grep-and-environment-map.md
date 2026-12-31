# A ProcessBuilder's map is the device's environment, and grep survives long lines

- PR: #175, on thuongtin/apksim
- Why: `ProcessBuilder.environment()` in app code was a copy of the JVM's environment, so the app read the Mac's `HOME`,
  `PATH` and shell variables. The shell's `grep` let a StackOverflowError out on a repeated group (`(a|b)*`, a line of
  20,000 characters), printed nothing for `-v -o`, and looked for the longest match only in a pattern with `|`.
- Behavior to keep:
  - The map of `ProcessBuilder.environment()`, called directly, by method reference or by `Method.invoke`, starts as what
    a program gets, and the program gets it as edited, a value equal to the Mac's too. `--env`, `Os.setenv` and a `PATH`
    built on are in it.
  - `grep` never throws the StackOverflowError: the line is matched on a deeper stack, and one too long for that is a
    message and status 2.
  - `grep -v -o` prints and counts as toybox of Android 17 does.
  - `grep -o` takes the longest match of a pattern with `|`, `?` or a group, at most 256 characters past Java's.
- Not done: `System.getenv()` still has the JVM's variables other than those `OsEnv` cuts (`app-environment.md`).
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `runsProgram` takes `environment()` too
    - `docs/internals/translator-and-caches.md`, `docs/internals/launch.md`, `website/pages/limitations.md`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/AppExec.java`, `AppPrograms.java`: files of earlier entries, changed here
    - `testapks/shell-fixture/`, `scripts/app-exec-check.py`: the checks
- Proof: `scripts/app-exec-check.py DIR`.
- On upstream sync: with `app-exec-simulated.md`.
- Depends on: app-exec-simulated.md, app-environment.md
