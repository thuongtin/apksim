# The app's shell has ping, df, date, env, grep, chmod, pipes, variables and globs

- PR: #170, on thuongtin/apksim
- Why: an app that ran one of these got the IOException of a missing program, so a network meter saw no network and a
  storage screen was empty.
- Behavior to keep:
  - No program of the Mac runs, and nothing of the Mac shows: `df` prints the simulated 128 GB disk, `env` what the
    app's process starts with and what it was given, `chmod` changes only the app's files.
  - `ping` goes through `dev.apksim.net.Net`: INTERNET, the network profile, airplane mode and the proxy answer as for
    the app's own connections.
  - `sh -c` has pipes, `$VAR`, `${VAR}`, `$?` and globs. A bad option or bad syntax is a message and a status, never a
    Java exception.
- Touches:
  - New files of the fork: `runtime/src/main/java/dev/apksim/AppPrograms.java`,
    `testapks/shell-fixture/shell-fixture-nonet.apk`
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/AdbShell.java`: the app's hook
    - `runtime/src/main/java/dev/apksim/OsEnv.java`: `initialSnapshot` is package-visible
- Proof: `scripts/app-exec-check.py DIR`.
- On upstream sync: a program upstream adds to the app's shell replaces ours only if it keeps the rules above.
- Depends on: app-exec-simulated.md

