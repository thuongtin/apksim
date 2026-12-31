# After a crash apksim asks nothing, suggests no other engine and opens nothing

- PR: #PRNUM on thuongtin/apksim
- Why: upstream asks a person at a terminal, after a crash that looks like apksim's, whether to run the app on the ART
  engine or to file an issue at aglose/apksim in a browser. The fork's owner wants neither: a crash stays on this
  computer, and no path leads to the ART engine without `--engine art`.
- Behavior to keep:
  - No question after a crash, at a terminal too, with or without `APKSIM_ASK`, and `--after-crash` typed by hand starts
    no engine.
  - `apksim report` only prints, with or without `--print`: no browser, no issue page.
  - The crash record is kept on this computer and holds no value of `--env` or `--header`.
  - The hint after a crash never suggests `--engine art`. The `droidsim` hint stays.
- Touches:
  - Upstream files changed:
    - `apksim`: `CRASH_QUESTIONS=0` in front of the offer, the help text of `report`
    - `runtime/src/main/java/dev/apksim/CrashReport.java`: `ASKS`, in `report` and `after`
    - `runtime/src/main/java/dev/apksim/EngineHint.java`: `OFFERS_ART`, the line that says the crash is kept
    - `art/src/dev/apksim/art/CrashRecord.java`: its line
    - `runtime/src/main/java/dev/apksim/EngineHintCheck.java`: this fork does not name ART
    - `scripts/check-app-environment.sh`: `BROWSER` is not passed, its only reader is never reached
    - `scripts/droidsim-engine-check.py`: `EngineHintCheck` gets a temporary folder
    - `scripts/run-quick-checks.py`: the fork's check in place of `scripts/crash-offer-check.py`
    - `docs/crash-reports.md`
  - New files of the fork:
    - `scripts/fork-crash-check.py`
- Proof: `scripts/fork-crash-check.py` after `scripts/build.sh`.
- On upstream sync: a new way upstream asks, sends or opens after a crash goes behind `CRASH_QUESTIONS` or `ASKS`, and
  `scripts/fork-crash-check.py` gets its case.
- Depends on: none.
