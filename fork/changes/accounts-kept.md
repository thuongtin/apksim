# AccountManager keeps accounts with the data slot, one store for every Context (default engine)

- PR: #185, on thuongtin/apksim
- Why: an app that remembers its sign-in in AccountManager was signed out by every launch, an activity did not see what
  the Application added, and `setAccountVisibility` crashed the app.
- Behavior to keep: accounts, passwords, user data, tokens, visibility and the last-authenticated time survive quit and
  relaunch in `<slot>.device/apksim-accounts.json` (0600, replaced whole, locked across the app's processes, never
  logged); `--fresh` and `ctl.py erase` remove them; flight recorder bundles leave them out; test runs start with none.
  A file that is there and was not read is never written over (the change is refused); a damaged one is renamed
  `apksim-accounts.corrupt` before a new one; a killed write's `.tmp` is removed under the lock and left out of backups,
  imports and slot packs; an interrupted thread's change is written; `setPassword`/`clearPassword` drop the tokens.
- Touches:
  - Upstream files changed: `runtime/src/main/java/dev/apksim/SimRunner.java`,
    `runtime/src/main/java/dev/apksim/FlightRecorder.java`, `runtime/src/main/java/dev/apksim/serve/SlotPack.java`,
    `scripts/app_data.py`, `testapks/composeapp/app/src/main/AndroidManifest.xml`,
    `docs/internals/storage-and-device.md`, `docs/internals/scripts-docs-ci.md`.
  - New files of the fork: `runtime/src/main/java/dev/apksim/ShadowSimAccountManager.java`,
    `runtime/src/main/java/dev/apksim/AccountStore.java`,
    `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/AccountsReceiver.kt`,
    `scripts/account-persist-check.py`.
- Proof: `python3 scripts/account-persist-check.py STATE_DIR app-debug.apk` (before: another Context sees no account and
  none is there after relaunch).
- On upstream sync: if upstream adds its own AccountManager shadow, keep one store and the check.
