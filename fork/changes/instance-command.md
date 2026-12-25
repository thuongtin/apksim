# apksim instance: saved instances with an identity and data of their own

- PR: #5, and `instance-kept-apks.md` for the copies of the APKs
- Why: many instances of one app, each the same phone every time it is opened, need an id, an identity and data that
  belong to it. The instance manager runs on this command.
- Behavior to keep:
  - `apksim instance create|set|start|stop|delete|list|events` work from `instances/ID/instance.json` in the state folder,
    without a daemon: any reader finds what runs from files and the kernel's locks.
  - An instance keeps its serial number, ANDROID_ID, device, region and data slot over launches; two never share one.
  - `stop` and `delete` act on that instance's process and files only, checked by the slot's lock and the control port.
    `delete` also removes what its browser kept (`instance-browser.md`).
  - `start` refuses an instance with a proxy while apksim has no `--proxy`, and passes on none of the shell's `APKSIM_`
    options, saved defaults or device profile, but for `APKSIM_BROWSER_PROXY` (`instance-browser-proxy.md`).
  - An app cannot write `instances/`, and a beamed app cannot read it either.
- Touches:
  - Upstream files changed:
    - `apksim`: the `instance` command, the usage text, `instances` in the sandbox's denied writes and in beam's denied
      reads
    - `runtime/src/main/java/dev/apksim/Host.java`: `stats` is not logged as a command
    - `docker/scripts.list`: `instance.py`
    - `scripts/package-release.sh`: the same
    - `scripts/run-quick-checks.py`: the check's line
    - `scripts/ci-smoke.sh`: an instance in the image
    - `scripts/beam-check.py`: a beamed app and `instances/`
    - `scripts/check-sandbox-writes.sh`: an app and `instances/`
    - `scripts/docs-site.py`: the page's place
    - `docs/beam.md`: what a beamed app cannot read
  - New files of the fork:
    - `scripts/instance.py`
    - `scripts/instance-check.py`
    - `docs/instances.md`
- Proof: the second line is for the sandbox, the third opens real instances of the test app:

  ```bash
  python3 -B scripts/instance-check.py
  scripts/check-sandbox-writes.sh
  python3 -B scripts/instance-check.py --real APK
  ```
- On upstream sync: keep the `instances` alternatives when upstream edits the sandbox's regular expressions. When
  upstream changes a launch option that `start` passes, the devices in `Device.java` and `Fold.java`, or what `stats`
  prints (`pid=`, `data=`), change `instance.py` with it: `instance-check.py` compares the devices. Not droppable while
  `manager/` is kept, unless upstream has saved instances.
- Depends on: `device-pixels-and-named-slot.md` (`--data-slot`)
