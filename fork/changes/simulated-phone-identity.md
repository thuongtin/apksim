# A deterministic simulated phone identity for launches and instances

- PR: #110, on thuongtin/apksim
- Why: apps that read telephony identity, SIM/carrier fields and subscriptions got no-SIM answers or bare Robolectric defaults. The fork needs fictional per-instance identities for testing those apps without a device, configurable per launch or saved instance, with no-SIM mode kept for apps that test the absent case.
- Behavior to keep:
  - The identifier rules in `slot-fidelity.md` supersede the original read permissions: ordinary phone state does
    not expose persistent identifiers. The profile data and inputs are unchanged.
  - A launch without options has one READY fictional SIM: valid Luhn IMEI, IMEI SV, MEID, ICCID prefixed by 89 and the carrier country's E.164 calling code with a Luhn check digit, IMSI prefixed by simOperator, carrier/country/name, phone number, LTE or NR network, signal, one cell and one subscription (id 1, slot 0). Values are deterministic from the data slot name (instance id or "default"). JSON and CLI string validation agrees between Java and Python for control characters (C0/DEL/C1), UTF-16 length limits and edge cases.
  - `--phone KEY=VALUE` (repeatable) and `--no-sim` apply to direct launches and to `apksim instance create|set`; invalid keys/values or contradictions exit 2 before the app starts, or refuse to save and leave `instance.json` unchanged.
  - TelephonyManager, SubscriptionManager, ServiceState, SignalStrength, CellInfo, sticky SIM_STATE_CHANGED, SmsManager default subscription and getprop gsm.*/persist.radio.multisim.config agree with the profile, with READ_PHONE_STATE, READ_PHONE_NUMBERS, READ_PHONE_STATE or READ_BASIC_PHONE_STATE checked per getter. `createForSubscriptionId()` always returns a non-null manager as AOSP does, `isActiveSubscriptionId(1)` recognizes the subscription while id 0 is not an active subscription, `listen()`/`registerTelephonyCallback()` initialize from the profile's service state, cell list and signal, and `requestCellInfoUpdate()` delivers the one-cell list. Cell info reads, callbacks and requestCellInfoUpdate require `READ_PHONE_STATE` and `ACCESS_FINE_LOCATION`. SubscriptionInfo fields follow caller permissions: no list without READ_PHONE_STATE, and no number without READ_PHONE_NUMBERS/READ_SMS (or target < 30 READ_PHONE_STATE). `network offline` (airplane mode) powers telephony off (`ServiceState.STATE_POWER_OFF`, unknown network types, empty cells and signal) and notifies listeners/callbacks already registered through their executor/dispatcher; `network online` restores them; mobile data off alone keeps the profile's network type and service state. Listener registries are cleared by SimRunner.resetState between tests.
  - The subsystem audit classifies telephony-sms as partial (fictional identity and subscriptions, no radio, SMS or calls), and the device-difference probe's telephony differences are reduced to the intended profile and remaining unsimulated calls/voicemail/TAC/dialer gaps.
  - New instances store a resolved `phone` object in `instance.json` and get different identities; reopening and restoring the instance folder keep the profile; older instances without `phone` derive the same deterministic profile from the instance id. Android emulator instances have no profile and refuse explicit phone options.
  - `--no-sim` or `sim=false` keeps device identifiers and returns ABSENT/empty/out-of-service answers, empty SubscriptionManager and unknown network types.
- Touches:
  - Upstream files changed:
    - `apksim`: `--phone`, `--no-sim` option parsing and standby allowed properties
    - `runtime/src/main/java/dev/apksim/ShadowSimTelephony.java`, `PhoneTelephonyListeners.java`, `PhoneTelephony.java`: simulated TelephonyManager and SubscriptionManager answers, overloads, per-getter permissions, scoped managers and airplane-mode state
    - `runtime/src/main/java/dev/apksim/NetConnectivity.java`, `Radios.java`: data state stays in step with the radios without overriding the profile's network type; airplane-mode comment and behavior
    - `runtime/src/main/java/dev/apksim/DeviceIdentity.java`, `SystemBroadcasts.java`, `Main.java`, `SimRunner.java`, `AppDataSlot.java`, `ShadowKnownGaps.java`: phone properties, sticky SIM state, launch validation, setup, slot seed and SMS default subscription
    - `scripts/instance.py`, `scripts/instance-check.py`, `scripts/launch-options.tsv`, `docker/scripts.list`, `scripts/package-release.sh`: instance phone field, create/set/start options, validation, tests, image and Mac release shipping
    - `scripts/ci-tests.sh`, `scripts/run-quick-checks.py`: Linux CI PhoneIdentityTest runs and quick-check registration
    - `scripts/subsystem-audit.py`, `scripts/subsystem-audit-check.py`, `scripts/known-gaps-check.py`: telephony-sms is partial (identity only), and PhoneProbeActivity counts as test-app telephony use
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/NoSimTelephonyTest.kt`, `testapks/composeapp/app/src/main/AndroidManifest.xml`, `testapks/composeapp/device-probe-known.tsv`: dual-mode no-SIM/SIM test, PhoneProbeActivity declaration and updated device-probe differences
    - `docs/conformance.md`: device probe notes and telephony row updated for the simulated profile
    - `docs/instances.md`, `docs/internals/device-profiles.md`, `docs/internals/instrumentation-tests.md`, `docs/internals/robolectric-overrides.md`, `docs/internals/scripts-docs-ci.md`, `docs/internals/test-app.md`, `docs/public-roadmap.md`, `AGENTS.md`, `website/docs/devices-and-launch-options.md`, `website/mkdocs.yml`, `website/descriptions.tsv`: docs, nav and index updates
    - `manager/Sources/ManagerCore/CoreWords.swift`: Vietnamese wording for the new instance phone refusal messages (no SwiftUI view changed)
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/PhoneProfile.java`
    - `runtime/src/main/java/dev/apksim/PhoneTelephony.java`
    - `scripts/phone_profile.py`
    - `scripts/phone-identity-check.py`
    - `scripts/phone-identity-parity-check.py`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/PhoneIdentityTest.kt`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/PhoneListenerIsolationTest.kt`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/PhoneProbe.kt`
    - `docs/phone-identity.md`
    - `docs/internals/phone-identity.md`
    - `fork/changes/simulated-phone-identity.md`
- Proof:

  ```bash
  scripts/build.sh
  python3 scripts/phone-identity-check.py
  python3 scripts/phone-identity-parity-check.py
  python3 scripts/instance-check.py
  python3 scripts/check-launch-options.py
  python3 scripts/check-fork-changes.py
  ```

  Build the test app with `testapks/composeapp/gradlew :app:assembleDebug :app:assembleDebugAndroidTest` before the phone check.
- On upstream sync: keep `PhoneProfile.java`, `PhoneTelephony.java`, `scripts/phone_profile.py` and their integration unless upstream has an equivalent simulated telephony profile and the proof still passes; if upstream moves DeviceIdentity/SystemBroadcasts/SimRunner hooks, keep the `PhoneProfile.launching()` and property/broadcast wiring. Conflicts in `ShadowSimTelephony.java` or `scripts/instance.py` need the field names, validation, permissions and `phone` schema kept together. Drop this change only when upstream's telephony simulation passes the proof and keeps per-instance deterministic profiles plus no-SIM mode.
- Depends on: none.
