# Instances: settings by app, backup of the data, and import

- PR: #149 and the one for the manager's backups, on thuongtin/apksim
- Why: an app that needs translated libraries opened only from a script full of environment variables, outside the saved
  instances. Moving it into one has to keep its data and its phone, or the app may ask for the sign-in again.
- Behavior to keep:
  - `KNOWN_APPS` in `scripts/instance.py` has what an app needs, by package. It is read at each start and saved nowhere; an
    instance's own `native` comes before it, field by field. Another package never gets any of it.
  - An `instance.json` without `native` or `identitySeed` is as before, so an older apksim reads it.
  - `import` only reads its source, refuses while the app is open there, holds the source's locks until the instance is
    there, and leaves nothing after a failure or SIGTERM, SIGHUP or Ctrl-C.
  - Before data is moved out of the `.new-*` folder, `moves-<id>.json` there names where it goes, from the state folder, and
    the next sweep (`kept_apks.sweep`) deletes those places in its own state folder unless an instance of that id was published.
    Only `cache/data/<package>/<id>[.device]` and `browser/<package>/<id>`, with no link below; a record it cannot use
    deletes nothing and is said, with what to delete by hand. So a killed import leaves no copy.
  - A link into the data leads to the copy's own place, a relative one into another of the copied folders too.
  - A second import of the same data says so (`sameDataAs`, of the same package only) and goes on.
  - The instance it makes has the source's `ANDROID_ID`, and by `--identity-seed` the serial and phone made from the name of
    the source's slot. The keystore is in the copied data.
  - `backup` and `restore` are for both kinds of instance. A restore that was cut short is taken back at the next start.
  - A restore, and taking one back, exchange what is in the data folders under the slot's locks: the folders and their
    `.lock` files never leave their places, so a launch of the slot by hand stays out.
  - The lock files at the top of a slot are never opened while a lock is held: closing one drops the lock (fcntl).
  - Only those (`app_data.LOCKS`, regular files) stay out of a copy and in place in a restore: a folder or link of that
    name, or another name starting `.lock`, is the app's data.
  - The manager offers backup and restore for both kinds of instance, not backup for one with a proxy, and says "máy ảo"
    only of an Android emulator.
  - While an apksim instance is backed up or restored its row is `stopped` with `stage` `backup` or `restore` and no
    `pid` (the copy holds the slot's lock, not the app), and `stop` refuses. `copy.lock` says which, and counts only while
    held, so a killed copy leaves no stage behind.
  - `push` into an apksim instance holds `push.lock` shared while it writes, and `backup` and `restore` take it whole after
    `copy.lock`: a push is refused during a copy and after a restore that was cut short, and a copy waits for a push.
  - The manager measures the data again when a `backup` or `restore` stage ends, and after its own backup or restore.
  - Not handled: a restore cut short by the code of d67e9bac8 and taken back by later code can drop a file of the app's
    named `.lock*`. That commit was never installed anywhere.
- Touches:
  - Upstream files changed:
    - `apksim`, `scripts/launch-options.tsv`: `--identity-seed`
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`: `defaultSerial`
    - `runtime/src/main/java/dev/apksim/PhoneProfile.java`: `seed`
    - `runtime/src/main/java/dev/apksim/AppProcesses.java`: `SHARED`
    - `docker/scripts.list`, `scripts/package-release.sh`: `app_data.py` beside `instance.py`
    - `scripts/kept_apks.py` (the fork's own since `instance-kept-apks.md`): `will_move`, the sweep
    - `docs/internals/scripts-docs-ci.md`, `docs/internals/test-app.md`, `website/docs/devices-and-launch-options.md`
  - New files of the fork:
    - `scripts/app_data.py`, `scripts/instance-import-check.py`
    - `testapks/data-fixture/Data.java`, `testapks/data-fixture/build.sh`
- Proof: `python3 -B scripts/instance-check.py`, `python3 -B scripts/android-emulator-check.py`, and on a Mac with the Android
  SDK `scripts/instance-import-check.py`.
- On upstream sync: a new value that apksim makes from the data slot's name has to go through `--identity-seed` too
  (`rg heldSlot runtime/src/main/java` finds them).
- Depends on: `instance-command.md`, `instance-kept-apks.md`, `same-isa-translator.md`, `proc-self-maps.md`
