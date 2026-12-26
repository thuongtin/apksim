# Keep training and cleanup separate from an instance's saved data

- PR: #135 on thuongtin/apksim
- Why: the fork has exact slot names, a second lock and a filtered process environment that the upstream training and cleanup code does not know about.
- Behavior to keep:
  - A cold training gets its own slot directory through the launcher. A missing, linked or mismatched stage never selects an instance, ordinary data or its test reports.
  - Reserve `instance` for automatic allocation, not for a group. An existing `--data-slot` still reopens by its exact name. Children inherit the slot, not a new lease.
  - Only a marked crawler copy is swept, and only when both locks are free. A read-only subtree goes with the copy, but the prepared device's account files never do.
  - Erase checks the spelling and links before probing locks, including a lone device folder. A linked state root is allowed, a linked scratch directory is not traversed.
  - Both WebView engines answer the AndroidX settings, tracing and worker calls without changing proxy or offline routing. A hidden window still sends Back to the browser and lifts the Show taps spot.
- Touches:
  - Upstream files changed:
    - `apksim`, `runtime/src/main/java/dev/apksim/Storage.java`: environment, peek, take and restart
    - `scripts/ctl.py`, `scripts/crawl.py`: both locks, marked copies and companion data
    - `scripts/check-apk-training.py`, `scripts/check-app-environment.sh`, `scripts/check-data-slots.py`, `scripts/check-migrate-state.sh`, `scripts/crawl-cleanup-check.py`, `scripts/ctl-erase-check.py`: regression cases
    - `scripts/check-apk-training.py`: also passes `apksim.runtime`, as the launcher does, which the fork's ApkAot reads for the legacy HTTP library
    - `scripts/check-migrate-state.sh`: gives its probe `SLOT` with `--env`, since the fork's launcher drops the shell's variables
    - `scripts/check-migrate-state.sh`, `scripts/crawl-check.py`, `scripts/replay-adb.py`, `scripts/show-taps-check.py`: the fork's rules for temporary files (checks-temp-files)
    - `runtime/src/main/java/dev/apksim/Host.java`, `runtime/src/main/java/dev/apksim/webview/WebViewShadows.java`, `SupportLibGlue.java`: hidden input and shared provider answers
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/web/WebProvider.java`, `WebPageSettings.java`, `WebServices.java`: use the shared settings and controllers in place of inert stand-ins
    - `scripts/crawl-data-check.py`: keep the ownership marker, not accounts
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `scripts/data-slot-check.sh "$APKSIM_HOME" APP.apk`,
  `scripts/app-processes-check.sh`, `python3 scripts/show-taps-check.py APP.apk`,
  `python3 scripts/instrument.py APP.apk TEST.apk -e class dev.apksim.composeapp.WebViewProviderTest`
  and the same test with `-- --jvm -Dapksim.webview=false`.
- On upstream sync: keep the slot and environment adaptations until both named and automatic slots have the same isolation. The old worker and tracing stubs are superseded by the controllers from 463207465, not by a different page engine.
- Depends on: declared-process-slot, slot-lock-beside-data, webview-engine, app-environment, checks-temp-files.
