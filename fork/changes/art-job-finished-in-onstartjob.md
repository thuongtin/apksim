# The ART engine hears a jobFinished called in onStartJob after onStartJob's answer

- PR: thuongtin/apksim, the pull request that adds this entry
- Why: on `--engine art`, a `JobServiceEngine`'s `jobFinished(params, true)`, and any one from another process's job,
  ended the run while onStartJob was still running, so a job whose onStartJob then returned false ran again. A device
  has the answer first.
- Behavior to keep:
  - The same table as job-finished-in-onstartjob.md, on the ART engine: a JobService and a JobServiceEngine, in this
    process and in another one.
- Touches:
  - Upstream files changed:
    - `art/src/dev/apksim/art/Jobs.java`: `Job`'s `starting` and `asked`, `runForAnother`, `jobFinished`
    - `art/src/dev/apksim/art/KitNatives.java`: `JobServiceEngine.finished`
  - New files of the fork:
    - `testapks/process-fixture`: its `jobFinished` jobs run on the ART engine too (`process-fixture.apk` rebuilt)
    - `scripts/job-check.sh`: the "Finishing jobs" row once more on the ART engine
- Proof: `scripts/job-check.sh` (after `scripts/build-art.sh`) and `scripts/art-processes-check.py`, by hand on the Mac.
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: job-finished-in-onstartjob.md
