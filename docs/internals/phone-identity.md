# Simulated phone identity: how it works

`PhoneProfile` (`runtime/src/main/java/dev/apksim/PhoneProfile.java`) holds the resolved fictional phone identity for a
launch. It is plain JDK code and loads no Android telephony classes until an app asks for one. `PhoneTelephony`
(`PhoneTelephony.java`) builds the `ServiceState`, `SignalStrength`, `CellInfo` and `SubscriptionInfo` objects lazily
from the profile.

## Launch and seed

- `Main` validates `PhoneProfile.launching()` before ports or a window open; an invalid `-Dapksim.phone.*` prints
  `[apksim] --phone: ...` and exits 2. The launcher validates field names and the `KEY=VALUE` shape, then passes
  `-Dapksim.phone.KEY=VALUE`; `--no-sim` passes `-Dapksim.phone.sim=false`.
- `SimRunner` calls `PhoneProfile.launching()` before `DeviceIdentity.beforeApplication()` on every launch and every
  test setup, and in `resetState` when the class is loaded. A warm standby therefore re-reads the options of each launch;
  `-Dapksim.phone.*` is in the standby's allowed property list in `apksim`.
- `--identity-seed NAME` (`-Dapksim.identitySeed`) comes before all of these: an instance whose data was brought in from another slot
  has that slot's name, for this and for `DeviceIdentity.defaultSerial`.
- The seed is `-Dapksim.dataSlot` (instance id for instances, slot name for direct launches), else `"default"` in test
  runs, else `Storage.heldSlot()` when the slot is taken, else `"default"`. `AppDataSlot.beforeApplication()` calls
  `PhoneProfile.slotTaken()` after taking a slot and re-applies the properties if the seed changed.
- `DeviceIdentity.properties()` adds the profile's `gsm.*` properties and `persist.radio.multisim.config=none` last, so
  Java `SystemProperties`, native `ElfLoader` and `AdbShell.props()` (`getprop`) agree. Empty values remove a property
  for `--no-sim`.
- `SystemBroadcasts` sends the sticky `SIM_STATE_CHANGED` as `READY` with phone name, slot and subscription index when
  a SIM is present, or `ABSENT` when it is not; it carries no ICCID, as the Android broadcast does not.

## Validation and generation

`PhoneProfile.forSeedAndOptions()` applies explicit options over `generate(seed)`. The generation and validation rules
are duplicated in `scripts/phone_profile.py` for instance creation and validation, with the same carrier table, SHA-256
stream (`apksim-phone-v1:SEED:FIELD`), Luhn digit, masks and messages' meaning. `scripts/phone-identity-check.py` checks
that the Python profile for an id equals the runtime's profile for an old instance without a `phone` field.

Generated values: a catalogue carrier picks the MCC/MNC, ISO, name and national number mask; IMEI is a `35xxxxxx` TAC
plus a six-digit serial plus a Luhn digit; MEID is `A1` plus 12 hex digits; ICCID is `89`, the carrier country's E.164
calling code, deterministic digits and a Luhn check digit; IMSI is the operator followed by the rest of 15 digits;
`imeiSv` and a signal dBm and carrier id are derived from the same stream.
Explicit options are validated after merging, including that IMSI starts with the effective SIM operator, both
operator/name/country pair fields agree on a home network, and SIM fields are absent when `sim=false`.

## Framework shadows

`ShadowSimTelephony.ShadowSimTelephonyManager` answers the profile from `TelephonyManager` getters: identifiers, SIM
and network operator fields, SIM state, phone type/count, service state, signal strength and cell info. It also
overrides `createForSubscriptionId` (always returning a `TelephonyManager` as AOSP does, never null: subscription 1
answers the simulated subscription, other ids have empty or invalid subscription-scoped answers, and without a SIM it
answers as a phone without a SIM), `requestCellInfoUpdate` (delivering the profile's cell list unless offline) and
`initListener` / `initTelephonyCallback` so a new listener or callback starts from the profile's service state, cell
info and signal instead of Robolectric's empty defaults. It keeps the per-getter permission rules without toggling
Robolectric's shared `readPhoneStatePermission` flag:

No-argument subscription-scoped getters resolve the manager's `mSubId` (or the profile's default subscription when it
is not usable) before answering: a manager from `createForSubscriptionId(99)` returns null, empty, unknown or no
cells instead of reading subscription 1's values, while subscription 1 and the default manager answer the profile.

- `PermissionGuards.readIdentifier` follows the API 37 framework jar's
  `TelephonyPermissions.reportAccessDeniedToReadIdentifiers` and `DeviceIdentifiersPolicyService`: privileged
  reads get profile values; below target 29 with READ_PHONE_STATE, return null (UNKNOWN for the serial);
  `PhoneInterfaceManager.getPrimaryImei` throws even on that legacy denial;
  otherwise throw. The target is the APK's `ApplicationInfo` (`PermissionGuards.targetSdk`), there before any app
  code: not `CompatTable`'s, which `-Dapksim.compatTable=false` sets to -1. `slot-fidelity-check.py` checks it with
  the table off. The two `TelephonyManager.getMeid` bodies return null even on a CDMA profile.
- `READ_PHONE_STATE`: `getDeviceSoftwareVersion`, `getServiceState`, `getAllCellInfo` (with `ACCESS_FINE_LOCATION`)
  and the existing guarded getters.
- `getLine1Number` remains `PermissionGuards.needLine1Number()`.
- Cell info callbacks (`LISTEN_CELL_INFO`, `TelephonyCallback.CellInfoListener`) and `requestCellInfoUpdate` also
  require `ACCESS_FINE_LOCATION`, as Android's cell callback contract does.
- `isActiveSubscriptionId`/`isActiveSubId` require `READ_PHONE_STATE` and recognize subscription 1 for a SIM profile;
  subscription id 0 is not an active subscription, matching the subscription getters.
- Network type getters use `PermissionGuards.needBasicPhoneState()` with the existing target 29/28 rules.
- `getMeid` has no permission check, as on the API 37 emulator probe.

`PhoneTelephony.offline()` follows `dev.apksim.net.Net.offline()`: in airplane mode (`network offline`, or both radios
off) the service state is `STATE_POWER_OFF` with unknown radio technology, network type getters return
`NETWORK_TYPE_UNKNOWN`, cell info is empty, and signal strength is empty. `network online` restores the profile.
This also applies without a SIM, where the online state is out of service. Turning mobile data off while the profile
still has LTE/NR leaves the profile's network type and service state alone.
`PhoneTelephony` and `ShadowSimTelephony.ShadowSimTelephonyManager` read the offline state when answering, so no cached cell or signal
object survives an airplane-mode switch. `isDataEnabled()` and `getDataState()` derive from the shared radios and
offline state for every manager, including managers returned by `createForSubscriptionId`, instead of per-manager
Robolectric fields that `NetConnectivity` would not update. On offline/online transitions `NetConnectivity` calls
`PhoneTelephonyListeners.publishPhoneState()`, which delivers the new service state, cell list and signal to
`PhoneStateListener` and `TelephonyCallback` listeners registered before the transition (with their event and
permission rules). Initial registration notifications validate permissions synchronously and both initial and transition
deliveries run through each listener's dispatcher executor or callback's registration executor; `listen(listener, 0)`
and `unregisterTelephonyCallback` remove them, and `SimRunner.resetState()` clears both registries between instrumented
tests. `PhoneTelephonyListeners` owns the registries, the initial delivery and `publishPhoneState`; registrations are
recorded before their initial delivery, service state follows the manager's subscription (an unknown subscription gets
no subscription 1 state), and only `RejectedExecutionException` from an executor is ignored.

`ShadowSimSubscriptionManager` overrides instance and static methods to expose one subscription for a SIM profile
(`id=1`, slot 0) and empty/invalid answers for no SIM, while preserving `setThrowException` on the list getters.
`getActiveSubscriptionInfoList()` returns an empty list without `READ_PHONE_STATE` (the framework filters out
subscriptions the caller cannot see) and with it returns a permission-filtered copy: `getPhoneNumber()` and a
subscription's `number` need `READ_PHONE_NUMBERS` (or `READ_SMS`, or `READ_PHONE_STATE` below target 30), while the
ICCID follows `READ_PRIVILEGED_PHONE_STATE`. `getActiveSubscriptionInfoCountMax()` keeps the API 37 no-permission answer; counts
and per-subscription getters use `READ_PHONE_STATE` as a device does. `PhoneTelephony` guards its lazy subscription,
cell and signal caches with one lock so a profile change cannot race another thread building them.
`ShadowAnnouncedSmsManager` returns subscription 1 when a SIM profile has a default subscription, and invalid when no
SIM is present, for both an instance and the static default. `getAccessibleSubscriptionInfoList()` is empty because an
ordinary app has no carrier privileges.

`Radios` and `NetConnectivity` remain the ConnectivityManager view; mobile data still starts disconnected, and the
phone profile owns the reported network type and service state except for airplane mode.

## Instances and compatibility

`scripts/instance.py` imports `scripts/phone_profile.py`, stores the resolved profile as an optional `phone` top-level
object in `instance.json` (the manager ignores unknown fields), validates it on every load, and appends
`--phone KEY=VALUE` (or `--no-sim`) to the launcher command line at `start`. Old files without `phone` load and start
without phone options; the runtime derives the same profile from the instance id. Emulator instances cannot hold a
profile and refuse explicit phone options. `create` and `set` validate before writing, so a refusal leaves the saved
file untouched.

## Checks

- `PhoneIdentityTest` (test app, `--instrument`) covers the default profile, ICCID Luhn and country prefix, every
  getter's permission with and without `READ_PHONE_STATE`, `READ_PHONE_NUMBERS`, `READ_BASIC_PHONE_STATE`, scoped
  managers, subscription id 0 and unknown ids, listeners/callbacks/`requestCellInfoUpdate`, airplane mode, explicit
  launch values, `--no-sim`, and matching `getprop` values. `scripts/ci-tests.sh` runs the class in the Linux `suites`
  leg, including its no-SIM and explicit cases.
- `NoSimTelephonyTest` exercises both the default SIM and `--no-sim`.
- `PhoneListenerIsolationTest` registers a listener and a callback in one test without unregistering, then checks
  the next test's airplane-mode transitions do not reach them after `SimRunner.resetState()`.
- `scripts/phone-identity-parity-check.py` (CI quick check) compiles `PhoneProfile.java` on its own and compares 200+
  seeds and explicit/edge option cases with `scripts/phone_profile.py`: acceptance, every field, generated ICCIDs'
  Luhn and country prefix, and `validate_saved`. It covers 40-emoji carrier names, UTF-16 length boundaries and C1
  control characters so the two validators cannot drift.
- `scripts/phone-identity-check.py` runs the test on Mac with its own `APKSIM_HOME`, creates real instances and reads
  `PhoneProbeActivity` over adb, checks two instances differ, reopen, folder backup/restore, an old instance without a
  `phone` field, explicit values with NR, no SIM, and invalid launch options. It is Mac-and-real-instance only; Linux CI
  runs `PhoneIdentityTest` and the parity check instead.
- `scripts/instance-check.py` covers stored profiles, CLI/JSON options, validation, set, restore, old files and launch
  arguments with its stand-in launcher.
