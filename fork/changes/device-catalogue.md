# --device takes any real device of a catalogue

- PR: #25
- Why: eight named devices are few for telling instances apart or trying an app on the devices its users have. Google
  Play's catalogue has 25,418 with their screen, memory and chip, and probes of retail devices have more of some.
- Behavior to keep:
  - `--device BRAND/CODENAME` and `BRAND/CODENAME/MODEL` give the app that device, on the surfaces of
    `device-identity.md`; the names of `devices.tsv` and the generic ones work as before.
  - A value is measured, from the catalogue or inferred by a written rule, and `apksim devices show` says which. What is
    not known has no value, but for the battery and panel (`device-values.md`); a fingerprint is only ever one measured on the running Android release.
  - A device that cannot be run is found, with the reason.
  - `apksim devices --json` has `format` 1: fields are added, never renamed, because other tools read it.
  - A launch without such a name reads none of the catalogue's files; one with it reads one of the 16.
  - Google's list of model codes has no licence: it is fetched by `apksim devices update`, never committed or shipped.
- Touches:
  - Upstream files changed:
    - `apksim`: the `devices` subcommand and its help; `skin` gets the state folder, for a catalogue `--device`
    - `scripts/avd.sh`: a comment
    - `runtime/src/main/java/dev/apksim/Device.java`: `named`
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: `device` takes a name with spaces
    - `runtime/src/main/java/dev/apksim/Main.java`: the note on stderr
    - `scripts/run-quick-checks.py`, `THIRD-PARTY-NOTICES.md`, `licenses/components.tsv`, `AGENTS.md`
    - `docs/internals/scripts-docs-ci.md`, `control-commands.md`, `launch.md`
    - `website/docs/devices-and-launch-options.md`, `website/pages/automation.md`
  - New files of the fork:
    - `runtime/src/main/resources/dev/apksim/catalog/about.tsv`, `groups.tsv`, `00.tsv`: and the other 15 like it
    - `runtime/src/main/java/dev/apksim/DeviceCatalog.java`, `DeviceSearch.java`
    - `scripts/import-device-catalog.py`, `scripts/check-device-catalog.py`, `docs/internals/device-catalogue.md`
- Proof: after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/train.sh` and
  `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-device-catalog.py --apk testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  python3 scripts/import-device-catalog.py --check
  ```
- On upstream sync: keep the fork's `Device.named` in front of a preset upstream adds. When the Android release changes,
  set `RELEASE` in the importer and `SDK` in `DeviceCatalog.java`, and run the importer: the fingerprints of the old release go away.
- Depends on: `device-identity.md`
