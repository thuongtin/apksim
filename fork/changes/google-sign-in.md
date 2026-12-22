# Google sign-in with the user's own OAuth client

- PR: #9
- Why: an app's native "Sign in with Google" has no Google Play services to ask here. For an app of your own there is an
  honest way to make it work: your own OAuth client, on Google's own page.
- Behavior to keep:
  - It is opt-in: only `--google-sign-in FILE` turns it on. A launch without it behaves as
    `credential-manager-answers.md` says, and does not see Google Play services.
  - With it, GoogleSignInClient, Identity (One Tap, `getSignInIntent`) and Credential Manager's two Google options
    give the app the ID token Google issued to the client in FILE. Its signature, issuer, audience, time, nonce and
    domain are checked first. Nothing makes up a token, or claims to be another app, signature or client.
  - An app that asks for tokens of another client gets status 10 or `NoCredentialException`, and the log says why.
  - An account is chosen without asking only while it is the one signed in, or when the app names it
    (`setAccountName`). Two instances of an app keep their accounts apart.
  - Cancel, busy, network and refusal each answer with the API's own code. A bind to any other Play service fails.
  - The accounts file (`apksim-google-accounts.json` in the slot's device folder) has mode 0600. It is not in a slot
    archive, a flight recorder checkpoint or a crawl's copy of a slot. In the macOS sandbox an app launched without the
    option, or with it on a slot of another name, cannot read, write, rename or delete it, nor move or clone a folder
    above it. Slots of the same name of other packages are open to a launch with the option. `--data-slot NAME` opens
    that name alone, so a saved instance's accounts are its own.
  - `revokeAccess` forgets the account only when the provider took the permission back or no longer knows the token.
  - `--fresh` forgets the accounts: at once with the option, else when a launch with the option next asks for them.
  - No token, code, secret or sign-in address goes to the log.
- Touches:
  - Upstream files changed:
    - `apksim`: the option, and the sandbox profile's rules for `apksim-google-accounts.json` and the folders above it
    - `runtime/src/main/java/dev/apksim/ActivityResults.java`: a sign-in started for a result, and `forgetPending`
    - `runtime/src/main/java/dev/apksim/DeviceControls.java`: the `google-account` command
    - `runtime/src/main/java/dev/apksim/ExternalBinders.java`: `refuseOthers`, and what `bind` returns with no entry
    - `runtime/src/main/java/dev/apksim/FlightRecorder.java`: `cloneDevice` leaves the accounts out of a checkpoint
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: the reset of the pilot between tests
    - `runtime/src/main/java/dev/apksim/SlotDevice.java`: the names of the accounts file and of the mark that clears it
    - `runtime/src/main/java/dev/apksim/Storage.java`: clearing a slot marks the accounts it may not delete
    - `runtime/src/main/java/dev/apksim/TestActivities.java`: where the pilot is installed
    - `runtime/src/main/java/dev/apksim/net/Net.java`: `replaying`
    - `runtime/src/main/java/dev/apksim/serve/SlotPack.java`: leaves the accounts out of an archive
    - `scripts/crawl.py`: `--keep-data` leaves the accounts out of its copies
    - `scripts/crawl-data-check.py`: that copy, checked
    - `scripts/check-sandbox-writes.sh`: the accounts file and the folders above it are closed to the app
    - `scripts/launch-options.tsv`: the option
    - `scripts/subsystem-audit.py`: the `play-services` row
    - `README.md`: the line about Play services
    - `docs/internals/control-commands.md`: `google-account`
    - `docs/internals/external-binders.md`: `refuseOthers`, and the pilot
    - `docs/internals/external-service-trace-note.md`: the pilot
    - `docs/internals/recording.md`: what a checkpoint leaves out
    - `docs/internals/scripts-docs-ci.md`: `google-sign-in-check.py`
    - `docs/internals/test-app.md`: the fixture
    - `website/descriptions.tsv`, `website/mkdocs.yml`: the page of `docs/google-sign-in.md`
    - `website/docs/devices-and-launch-options.md`: the option
    - `website/pages/limitations.md`: Play services
  - New files of the fork:
    - `experimental/google-sign-in/src/main/java/dev/apksim`: the pilot, built into a jar of its own
    - `runtime/src/main/java/dev/apksim/SignInProvider.java`
    - `runtime/src/main/java/dev/apksim/CredentialService.java`: is `credential-manager-answers.md`'s; get and clear
      here ask the provider first
    - `scripts/google-sign-in-check.py`
    - `testapks/google-signin-fixture`: an app with Google's own client libraries, and a local OpenID provider
    - `docs/google-sign-in.md`
- Proof: on a Mac, after `scripts/build.sh`, `scripts/build-native.sh`, `scripts/train.sh` and
  `./apksim browser install`. The first says "114 answers as expected"; nothing in it reaches Google:

  ```bash
  python3 scripts/google-sign-in-check.py
  scripts/check-sandbox-writes.sh
  scripts/external-binders-check.sh
  ```
- On upstream sync: in the launcher keep the `apksim-google-accounts.json` rules after the rule that allows the state
  folder, keep an allow naming the same operation as the deny it undoes, and allow none by the file's name alone. An option
  that picks the slot another way needs its case in `SLOT_NAMES` there, or the launch is refused its own accounts and
  given `default`'s. A new way upstream copies, packs or clears a slot (`rg -n '\.device' runtime/src apksim scripts`) must leave the accounts
  out. `SafeParcels` and `GmsSignInBinders` follow the wire format of the client libraries in the fixture, so a newer
  library needs the proof again. Drop this change when upstream signs in with the user's own client and the first proof
  passes on it.
- Depends on: `credential-manager-answers.md` (the answers without a provider), `instance-browser.md` (Google's page
  opens in the instance's browser), `device-pixels-and-named-slot.md` (`--data-slot`, whose accounts the sandbox opens)
