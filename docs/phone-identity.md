# Simulated phone identity

apksim gives every launch a fictional phone identity: an IMEI (with its software version), an optional CDMA MEID, and
one inserted SIM with an ICCID, IMSI, carrier, phone number, network type and matching cell and signal. The values are
generated from the instance's id (or the data slot's name for an ordinary launch), so the same instance keeps the same
identity across launches, backups and restores, while two instances get different identities. They are test data, not
identifiers of a real device or subscriber. Use fictional numbers only.

`--phone KEY=VALUE` sets any field and is repeatable; `--no-sim` starts with no SIM. Instances take both at creation and
with `set`, and a JSON description can hold a `phone` object.

```bash
apksim --phone imei=353885102021794 --phone networkType=nr app.apk
apksim --no-sim app.apk
apksim instance create app.apk --phone simOperator=310990 --phone simOperatorName="Test Mobile"
apksim instance set i3f09c1d2ab --phone phoneNumber="202-555-0199"
```

## Fields

| Field | Default and rules |
|---|---|
| `sim` | `true`. `false` (or `--no-sim`) gives a phone without a SIM. The SIM fields cannot be set together with `sim=false`. |
| `imei` | 15 digits with a valid Luhn check digit. Generated from a fictional 35xxxxxx TAC and a deterministic serial. A privileged caller sees this from `getDeviceId()` on GSM. |
| `imeiSv` | 2 digits (01-99), the IMEI software version returned by `getDeviceSoftwareVersion()`. |
| `meid` | 14 hexadecimal digits. The CDMA profile keeps this for privileged `getDeviceId()`. API 37 returns null for `getMeid()`. |
| `phoneType` | `gsm` (default) or `cdma`. |
| `iccid` | 19 or 20 digits. Generated as `89` + the carrier country's E.164 calling code + deterministic digits + a valid Luhn check digit, for example `8944...` for the UK carrier in the catalogue. Returned by `getSimSerialNumber()` and `SubscriptionInfo.getIccId()`. |
| `imsi` | 15 digits, beginning with the SIM operator (MCC and MNC). Returned by `getSubscriberId()`. Generated from the seed when not set; an explicit value must start with the effective SIM operator. |
| `simOperator` | 5 or 6 digits: MCC (3 digits, 200-799) followed by MNC (2 or 3 digits), for example `310990` or `23499`. |
| `simOperatorName` | A carrier name of at most 64 characters. Generated from a small catalogue of fictional carriers. |
| `simCountryIso` | Two letters, stored lowercase. |
| `networkOperator` | Defaults to `simOperator`. If both are set they must be equal: a home network has one operator. |
| `networkOperatorName` | Defaults to `simOperatorName`. Must agree if both are set. |
| `networkCountryIso` | Defaults to `simCountryIso`. Must agree if both are set. |
| `phoneNumber` | 5 to 24 characters of digits, spaces, `+`, `-`, `(` and `)`, with at least 5 digits. Defaults to a fictional national-format number for the carrier. Returned by `getLine1Number()` when the app holds the number permission. |
| `networkType` | `lte` (default) or `nr` (also accepts `4g` and `5g`; stored as `lte` or `nr`). Reported as the network type by `TelephonyManager`, `ServiceState`, signal strength and cell info; `nr` makes the cell an NR cell. |

Values are deterministic from a SHA-256 stream over the seed (`apksim-phone-v1:SEED:FIELD`). The generated carrier is
one of five fictional carriers (US, UK, France, Canada and Australia MCC/MNC pairs). Signal dBm and a carrier id are
also derived from the seed and network type, so they stay the same on every launch.

Invalid values are refused before the app starts (`--phone` exits 2) and before an instance is saved (`create` and `set`
exit 1 and leave `instance.json` alone). Validation covers field names, IMEI length and Luhn digit, IMEI SV length, MEID
hex digits, ICCID and IMSI lengths, MCC range and operator length, IMSI prefix matching the SIM operator, ISO country
code shape, phone number characters, network and phone type values, and contradictory operator or SIM settings. Text
fields reject C0, DEL and C1 control characters and carrier names are at most 64 UTF-16 code units, so Java and Python
accept and reject the same values. Explicit ICCID values are stored as given when they are 19 or 20 digits; generated
ICCIDs carry the Luhn check digit.

## What an app reads

With a SIM and the needed permission, `TelephonyManager` and `SubscriptionManager` agree with each other and with the
profile:

- `getImei()`, `getPrimaryImei()`, `getDeviceId()` (GSM IMEI, CDMA MEID), `getDeviceSoftwareVersion()` answer according to the permissions below. Both `getMeid` overloads return null.
- `getSubscriberId()`, `getSimSerialNumber()` and `getLine1Number()` return the IMSI, ICCID and phone number.
- `getSimOperator()`, `getSimOperatorName()`, `getSimCountryIso()`, `getNetworkOperator()`,
  `getNetworkOperatorName()` and `getNetworkCountryIso()` return the SIM and home network fields.
- `getSimState()` is `READY`, `hasIccCard()` is true, `getPhoneType()` matches `phoneType`, `getPhoneCount()` is 1 and
  `isNetworkRoaming()` is false.
- `getServiceState()` is in service with the same operator names, operator numeric, network types and no roaming.
  `network offline` (airplane mode) changes the service state to `STATE_POWER_OFF`, network types to
  `NETWORK_TYPE_UNKNOWN`, and cell info and signal strength to empty; `network online` restores the profile. Turning
  mobile data off while the profile still has LTE/NR keeps the profile's network type and service state.
- `createForSubscriptionId(subId)` always returns a `TelephonyManager`, as AOSP does, never null: subscription 1
  answers the simulated subscription, an unknown subscription id has empty or invalid subscription-scoped answers, and
  without a SIM the returned manager answers as a phone without a SIM. `getSubscriptionId()` reports the manager's
  usable subscription id or the profile's default subscription id. `listen()` and `registerTelephonyCallback()` receive
  the profile's service state, one-cell cell list and signal strength on registration; `requestCellInfoUpdate()`
  delivers the same one-cell list. Cell info callbacks and `requestCellInfoUpdate()` also need
  `ACCESS_FINE_LOCATION`, per Android's cell callback contract. Listeners and callbacks registered before a
  `network offline`/`network online` transition also receive the changed service state, empty or restored cell list
  and signal; listeners on an unknown subscription do not receive subscription 1's service state.
- `getAllCellInfo()` returns one registered serving cell for the profile's network type (LTE or NR), with the profile's
  MCC/MNC and operator name and a signal strength; it needs `READ_PHONE_STATE` and `ACCESS_FINE_LOCATION`.
  `getSignalStrength()` carries the same cell signal strength, dBm and level.
- `SubscriptionManager` has one active subscription: subscription id 1, SIM slot 0, the profile's ICCID and phone number,
  carrier and display name, MCC/MNC, ISO country and no data roaming. The list is empty without `READ_PHONE_STATE`;
  with it, the subscription still clears its number unless the app has `READ_PHONE_NUMBERS` (or `READ_SMS`, or
  `READ_PHONE_STATE` below target 30), like `getLine1Number()`. Default subscription ids (data, voice, SMS and
  active data) are 1, `getSlotIndex(1)` is 0 and `getPhoneId(1)` is 0, and `isActiveSubscriptionId(1)` (and the
  deprecated `isActiveSubId(1)`) is true with `READ_PHONE_STATE`. `getAccessibleSubscriptionInfoList()` is empty,
  as an ordinary app has no carrier privileges.
- The sticky `android.intent.action.SIM_STATE_CHANGED` broadcast says `READY` with slot 0 and subscription index 1,
  and carries no ICCID. `adb shell getprop` and app reads of system properties show matching `gsm.sim.state`,
  `gsm.sim.operator.numeric`, `gsm.sim.operator.alpha`, `gsm.sim.operator.iso-country`, `gsm.operator.numeric`,
  `gsm.operator.alpha`, `gsm.operator.iso-country`, `gsm.operator.isroaming=false`, `gsm.network.type`,
  `gsm.current.phone-type` and `persist.radio.multisim.config=none`.

### Permissions

Android 17 (API 37) protects IMEI, device ID, IMSI, ICCID and the build serial even with
`READ_PHONE_STATE`. An ordinary app targeting 29 or later gets a `SecurityException`. Below 29, an app
with that grant gets null instead (`Build.UNKNOWN` for the serial); without it, access still throws.
`getPrimaryImei()` throws even with that legacy grant, as in the Android 17 phone service.
`SubscriptionInfo.iccId` is empty without privileged access. The simulation models the privileged grant,
not carrier privileges, device-owner or other role exceptions. The phone profile itself does not change.

| Permission | Getters |
|---|---|
| `READ_PRIVILEGED_PHONE_STATE` | IMEI, primary IMEI, device ID, subscriber ID, SIM serial number and build serial. |
| `READ_PHONE_STATE` | IMEI SV, service state, `SubscriptionManager.isActiveSubscriptionId()` and the subscription count. Cell info (`getAllCellInfo()`, `requestCellInfoUpdate()`, `LISTEN_CELL_INFO`, `TelephonyCallback.CellInfoListener`) also needs `ACCESS_FINE_LOCATION`. `getMeid()` needs no permission, matching the API 37 emulator probe. |
| `READ_PHONE_NUMBERS` (or `READ_SMS`; `READ_PHONE_STATE` below target 30) | `getLine1Number()`, `SubscriptionManager.getPhoneNumber()`, and the `number` of a `SubscriptionInfo` returned to a caller that also holds `READ_PHONE_STATE`. |
| `READ_PHONE_STATE` or `READ_BASIC_PHONE_STATE` | `getDataNetworkType()`, `getVoiceNetworkType()` and (from target 30) `getNetworkType()`. At target 29 without either, `getNetworkType()` returns `NETWORK_TYPE_UNKNOWN`; at target 28 and below it needs no permission. |
| No permission | SIM and network operator/name/country, SIM state, phone type and count, signal strength, roaming, `hasIccCard()`, and `SubscriptionManager.getActiveSubscriptionInfoCountMax()`. `getActiveSubscriptionInfoList()` returns an empty list without `READ_PHONE_STATE`, as the framework removes subscriptions the caller cannot see. |

## No SIM

`--no-sim` or `--phone sim=false` keeps the device's IMEI and other non-SIM fields, but removes the SIM: `getSimState()`
is `ABSENT`, `hasIccCard()` is false, the operator and country getters return empty strings, permitted SIM identifier reads and the phone
number return null, `getServiceState()` is out of service, the network types are unknown, `getAllCellInfo()` is empty,
`getSignalStrength()` is non-null (empty), `SubscriptionManager` has no subscriptions and its default ids are
`INVALID_SUBSCRIPTION_ID`, and the sticky broadcast and system properties say `ABSENT`. In airplane mode that service
state becomes `STATE_POWER_OFF`, as on a device. This is the old apksim no-SIM behavior, now selected by the launch
instead of being the default.

## Instances, persistence and backups

- New instances store the full resolved profile as `phone` in `instance.json`, so an explicit choice stays explicit and
  a generated one is copied with the instance folder. The field is optional for files from older apksim versions.
- **Downgrading:** an apksim version from before the `phone` field lists an instance that has it as `broken` and does
  nothing with it (the same behaviour as new `kind` or `file` fields). To use that instance with an older apksim,
  close it and remove `phone` from its `instance.json`; an older apksim then opens it without a saved profile.
- An older instance without `phone` still opens. Its profile is generated in the runtime from the instance id (the data
  slot name), giving the same deterministic values that `scripts/phone_profile.py` would generate for that id.
- A new instance gets a new id and therefore a different generated profile; a cloned instance folder with an edited id
  in `instance.json` is refused as another instance's. A copy of the folder restored as the same id keeps its profile.
  A backup and restore of the instance file or folder keeps `phone`; an Android emulator instance has no simulated phone
  profile and refuses explicit phone options.
- `instance set ID --phone ...` or `--no-sim` changes the stored profile; the change is validated before saving and
  applies from the next start. `list --json` includes `phone` when the instance has one.
- `--phone` and `--no-sim` are direct-launch and instance options. `apksim serve`, `beam` and the MCP server do not
  accept them.

## Limits

One SIM and one phone slot only (no dual SIM or eSIM switching), no real carrier provisioning, network registration or
SMS delivery, and no IMEI change while an instance runs. `phoneType=cdma` changes the phone type, privileged device ID and
system properties; it does not emulate a CDMA radio or CDMA cell identity. Android emulator instances use Android's own
phone identity. This profile is for apps that read telephony identity and subscriptions, not a way to authenticate to a
real mobile network.
