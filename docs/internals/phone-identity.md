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
plus a six-digit serial plus a Luhn digit; MEID is `A1` plus 12 hex digits; ICCID is `89` plus 17 digits; IMSI is the
operator followed by the rest of 15 digits; `imeiSv` and a signal dBm and carrier id are derived from the same stream.
Explicit options are validated after merging, including that IMSI starts with the effective SIM operator, both
operator/name/country pair fields agree on a home network, and SIM fields are absent when `sim=false`.

## Framework shadows

`ShadowSimTelephony.ShadowSimTelephonyManager` answers the profile from `TelephonyManager` getters: identifiers, SIM
and network operator fields, SIM state, phone type/count, service state, signal strength and cell info. It also
overrides `createForSubscriptionId` (returning a manager for subscription 1), `requestCellInfoUpdate` (delivering the
profile's cell list) and `initListener` / `initTelephonyCallback` so a new listener or callback starts from the
profile's service state, cell info and signal instead of Robolectric's empty defaults. It keeps the per-getter permission rules without toggling Robolectric's shared
`readPhoneStatePermission` flag:

- `READ_PHONE_STATE`: `getImei`, `getPrimaryImei`, `getDeviceId`, `getDeviceSoftwareVersion`, `getSubscriberId`,
  `getSimSerialNumber`, `getServiceState`, `getAllCellInfo` (with `ACCESS_FINE_LOCATION`) and the existing guarded getters.
- `getLine1Number` remains `PermissionGuards.needLine1Number()`.
- Cell info callbacks (`LISTEN_CELL_INFO`, `TelephonyCallback.CellInfoListener`) and `requestCellInfoUpdate` also
  require `ACCESS_FINE_LOCATION`, as Android's cell callback contract does.
- `isActiveSubscriptionId`/`isActiveSubId` require `READ_PHONE_STATE` and recognize subscription 1 for a SIM profile.
- Network type getters use `PermissionGuards.needBasicPhoneState()` with the existing target 29/28 rules.
- `getMeid` has no permission check, as on the API 37 emulator probe.

`ShadowSimSubscriptionManager` overrides instance and static methods to expose one subscription for a SIM profile
(`id=1`, slot 0) and empty/invalid answers for no SIM, while preserving `setThrowException` on the list getters.
`getActiveSubscriptionInfoList()` returns an empty list without `READ_PHONE_STATE` (the framework filters out
subscriptions the caller cannot see) and with it returns a permission-filtered copy: `getPhoneNumber()` and a
subscription's `number` need `READ_PHONE_NUMBERS` (or `READ_SMS`, or `READ_PHONE_STATE` below target 30), while the
ICCID follows `READ_PHONE_STATE`. `getActiveSubscriptionInfoCountMax()` keeps the API 37 no-permission answer; counts
and per-subscription getters use `READ_PHONE_STATE` as a device does. `PhoneTelephony` guards its lazy subscription,
cell and signal caches with one lock so a profile change cannot race another thread building them.
`ShadowAnnouncedSmsManager` returns subscription 1 when a SIM profile has a default subscription, and invalid when no
SIM is present, for both an instance and the static default. `getAccessibleSubscriptionInfoList()` is empty because an
ordinary app has no carrier privileges.

`Radios` and `NetConnectivity` are unchanged: mobile data still starts disconnected and a profile's network type is
reported independently of whether the cellular radio of `ConnectivityManager` is on.

## Instances and compatibility

`scripts/instance.py` imports `scripts/phone_profile.py`, stores the resolved profile as an optional `phone` top-level
object in `instance.json` (the manager ignores unknown fields), validates it on every load, and appends
`--phone KEY=VALUE` (or `--no-sim`) to the launcher command line at `start`. Old files without `phone` load and start
without phone options; the runtime derives the same profile from the instance id. Emulator instances cannot hold a
profile and refuse explicit phone options. `create` and `set` validate before writing, so a refusal leaves the saved
file untouched.

## Checks

- `PhoneIdentityTest` (test app, `--instrument`) covers the default profile, every getter's permission with and without
  `READ_PHONE_STATE`, `READ_PHONE_NUMBERS`, `READ_BASIC_PHONE_STATE`, explicit launch values, `--no-sim`, and matching
  `getprop` values.
- `NoSimTelephonyTest` exercises both the default SIM and `--no-sim`.
- `scripts/phone-identity-check.py` runs the test on Mac with its own `APKSIM_HOME`, creates real instances and reads
  `PhoneProbeActivity` over adb, checks two instances differ, reopen, folder backup/restore, an old instance without a
  `phone` field, explicit values with NR, no SIM, and invalid launch options.
- `scripts/instance-check.py` covers stored profiles, CLI/JSON options, validation, set, restore, old files and launch
  arguments with its stand-in launcher.
