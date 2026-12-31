# An app gets a list of environment variables, not the launching shell's

- PR: #2, #162, #165, #167
- Why: an app reads its process's whole environment (`System.getenv`, `environ`, `/proc/self/environ`), and that was the
  environment of the shell or CI job that started apksim, with the tokens those export.
- Behavior to keep:
  - The JVM of an app has only the variables `app_env_ok` names, however it starts: cold, a standby's boot,
    `--no-sandbox`, `--instrument`, serve, beam, `os`, fleet, the MCP server, and `--engine art` (whose app sees a
    narrower, Android environment: `upstream-9ea1631bc.md`). `--engine droidsim` is not covered.
  - A beamed app also gets the variables its agent's owner set (`apksim beam config env`), as in upstream.
  - If the variables cannot be listed, the launch stops with status 2 rather than start unfiltered.
  - `--env NAME`, `--env NAME=VALUE` (the last of a name wins) and `APKSIM_PASS_ENV="NAME NAME"` pass more, and such a
    launch is cold. A standby and a beamed instance do not take `APKSIM_PASS_ENV`.
  - What a launch passes reaches every process of the app (`--processes declared`), by the environment.
  - The JVM of `--engine art` has no `--env` value among its arguments.
  - `apksim instrument` has none on its own command line nor on a test's launcher (it carries them in
    `APKSIM_ENV_VALUE_NAME`), except for another `--apksim`, and `--engine droidsim` is handed the names alone. What a
    person types is as typed.
  - Under `--suites`, `{suite}` in a carried value is each suite's name, as it is elsewhere after `--`.
  - `--env NAME` and the filter itself put no value on a command line, and a bundle's `repro.sh`, on either engine,
    keeps each `--env NAME` and leaves out the values of `--env NAME=VALUE`.
  - A URL launch's `curl` still gets the shell's proxy and certificate variables, through a 0600 file that `Main`
    deletes; the app gets neither the variables nor a file left behind.
  - The environment `Os.getenv`, `Os.environ` and native `getenv` show an app has no `APKSIM_*` name, not the Mac's
    account name, and no folder or `PATH` entry under the Mac's home, although the JVM's own has some of them
    (`OsEnv.dropMacValues`). The app code's `System.getenv` shows the same environment
    (`MethodTranslator`); reflection and the libraries that keep the host's `System.getProperty` (Mockito, MockK,
    Byte Buddy, Objenesis) still see the JVM's. `ProcessBuilder.environment()` holds the device's
    (`app-exec-simulated.md`).
  - What `--env`, `APKSIM_PASS_ENV` or beam's `config env` passes on purpose is not cut: the launcher names those
    variables, never their values, in `-Dapksim.env.given`.
  - `--spawn-standby` boots no standby while `APKSIM_PASS_ENV` is set, except beam's.
- Touches:
  - Upstream files changed:
    - `apksim`: new `app_env_ok`, `pass_env` and `filter_app_env`, called just before the `exec` that starts the JVM;
      the `--env` option, `APKSIM_PASS_ENV`, `--spawn-standby`, the `repro.sh` redaction, the options that allow a warm
      launch, and `DL_ENV` for a URL launch; the arguments of the ART `exec` without the `--env` pairs; `refuse_engine`
      says where `--engine` goes
    - `scripts/art-automation-check.py`, `scripts/check-engine-default.sh`, `scripts/bundle-check.py`: the ART checks.
      The run of `aValuePassedOnPurposeArrivesWhole` in `art-automation-check.py` passes the same seven variables as
      the one in `native-loader-check.sh`: the test asserts them all
    - `art/src/dev/apksim/art/Main.java`: `reproArgs` takes the `--env` words from `-Dapksim.env.repro`
    - `runtime/src/main/java/dev/apksim/Main.java`: `takeDownloadEnvironment`, and `takeLines`, now shared with the
      `--header` file
    - `runtime/src/main/java/dev/apksim/ApkDownloader.java`: `curlEnvironment`, given to `curl`
    - `runtime/src/main/java/dev/apksim/Standby.java`: a restart does not repeat `-Dapksim.downloadEnv`
    - `runtime/src/main/java/dev/apksim/DownloadAuthCheck.java`: `curl` goes through the shell's proxy
    - `runtime/src/main/java/dev/apksim/OsEnv.java`: `initialSnapshot` calls `dropMacValues` and puts back the given
      values; `appEnvironment` and `getenv` are public
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: app code's `System.getenv` calls `OsEnv`
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: `env.given` among the shared options, and the values as
      `APKSIM_APP_ENV_*` for another process (`scripts/app-processes-check.sh`)
    - `scripts/native-loader-check.sh`: the `given` run
    - `runtime/src/main/java/dev/apksim/AppProperties.java`: `hostProperty`, and `user.name` in `hosts`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/OsEnvTest.kt`
    - `scripts/launch-options.tsv`: the `--env` row
    - `scripts/instrument.py`: `hide_env_values`, and `main` starting itself again without the values
    - `scripts/suites.py`: each suite's environment (`Suite.shell_env`, `Suite.carried`)
    - `apksim` also: `carried_env` (the `--env` option and both `repro.sh` redactions), and the arguments of the droidsim
      `exec` without the values
    - `scripts/run-quick-checks.py`: the check's line
    - `docs/internals/launch.md`: "The environment an app gets"
    - `docs/internals/scripts-docs-ci.md`: the check's description
    - `docs/beam.md`: `beam config env`
    - `docs/saved-options.md`: `--env` in a file
    - `docs/serve.md`: what sessions inherit
    - `website/docs/configuration-reference.md`: `APKSIM_PASS_ENV`
    - `website/docs/devices-and-launch-options.md`: `--env`
  - New files of the fork:
    - `scripts/check-app-environment.sh`
- Proof: after `scripts/build.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`; the last one is for a
  Mac:

  ```bash
  scripts/check-app-environment.sh
  scripts/check-download-auth.sh
  python3 scripts/check-launch-options.py
  python3 scripts/beam-check.py --only env testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  scripts/native-loader-check.sh
  ```
- On upstream sync: keep the call of `filter_app_env` between the last change to `ENVP` and the launcher's `exec`; if
  upstream adds another place that starts an app's JVM (`grep -n 'SANDBOX\[@\]' apksim`, and the ART launch), filter
  there too, and name what was passed in `-Dapksim.env.given`. When
  upstream's code reads a new variable, `check-app-environment.sh` names it: add it to `app_env_ok` only if an app may
  see it, else to the check's `NOT_PASSED` with the reason. A new `-Dapksim` option that upstream allows warm goes next
  to `downloadEnv` in that list, not in place of it. Drop this change when upstream filters the environment itself and
  the proof still passes.
- Depends on: none
