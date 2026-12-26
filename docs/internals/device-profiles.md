# Named devices: identity and hardware

`--device galaxy-a56` once changed the screen only: `Build` read "robolectric" everywhere, with the Mac's 30 processors,
a 24 GB heap and a 60 Hz display, so an app (or a device-information app) saw no phone. Now a named device is one to
the app, on every surface, before its first line of code. It is for telling instances apart and for apps that size
themselves by the device; it does not try to pass Play Integrity, hardware attestation or any other check of a real one.

## The table

`runtime/src/main/resources/dev/apksim/devices.tsv` is the only place these values are written. A line is `device, key,
value, basis, source`, tab-separated. A key is a system property (`ro.product.model`, `dalvik.vm.heapsize`) or one of these:

| Key | What |
| --- | --- |
| `hw.cpus` | A count, or groups `count:implementer:part:variant:revision:minKHz:maxKHz` in the kernel's order |
| `hw.mem.kb`, `hw.mem.advertised.mb` | MemTotal, and what the device is sold with |
| `hw.battery.mah` | The typical capacity |
| `hw.refresh.hz` | The panel's highest rate |
| `hw.inches` | The panel's diagonal (a folding device's are in `Fold.SPECS`) |
| `hw.kernel` | The kernel's release, only an Android 17 one |

The basis says how a value is known: `published` (the maker says it), `measured` (read from a retail device),
`inferred` (below), `unpublished` (looked for and not found, so there is no value). Two more come from the catalogue only: `configured`
(an open Android build for the device sets it) and `assumed` (apksim's own default, not a figure of the device; device-catalogue.md). The
source is one of the `@` lines at the top.

Rules, the first three of which `scripts/check-device-identity.py --table-only` checks:

- Every line has a basis and a listed source. Open the page and see the value there before writing the line.
- What was not found is a line with `unpublished` and no value. `Build` then reads "unknown" and the property is absent.
- A fingerprint is a whole one of the running Android release (17), and made of the device's own brand, name, device,
  build ID, incremental, type and tags. Do not put one together, and do not change the release in another's.
- `include` takes a group's lines; the device's own win over them.
- Published wins over measured, for the exact model of the preset. The probes in execubench are of the US models: only what the
  models share is taken from them (chip, processors, memory, heap), never the model, the device's code or the build.

A preset's screen is in `Device.PRESETS`, not in the table. The Galaxy A56's density, 450, is `ro.sf.lcd_density` in execubench's
`getprop` of an SM-A566U1 (`data/devices/probe/2026-10-04-v2/SM-A566U1-android15`), and the only density Play's catalogue lists for
`a56x`, the code name of the SM-A566B too. It was 420 until 2026-12-22, a guess. The S25 presets' 450 is not read from a device.

What was inferred:

- `pixel-10-pro-fold`: `ro.hardware`, `ro.build.display.id` and `ro.build.user` follow the rule all seven measured Android 17 Pixels
  keep (the device's name, the build ID, `android-build`). Its MemTotal is the Play catalogue's, whose MB are 10^6 bytes: compared
  with the measured devices, which are in both.
- Galaxy Z Fold7 and TriFold: nobody's probe was found, so they have the S25's lines for the same Snapdragon; Z Flip7 has the chip's
  name as board and hardware, as Samsung's other Exynos phones do, and a processor count without the parts.
- `ro.build.type` and `ro.build.tags` of a Galaxy: a retail phone's.

Data was taken from two projects under the Apache License 2.0: hossain-khan/android-device-catalog-parser (Google Play Console's device
catalogue) and ExperimentalMachines/execubench (probes of retail devices). The table has single facts of theirs only.

To add a device: its screen in `Device.PRESETS` (or `Fold.SPECS`), its lines in the table, then
`scripts/check-device-identity.py NAME`.

## Who answers what

`DeviceProfile` reads the table once, for a launch that names a device in it (`DeviceProfile.others` is where the lines of one that is
not in it can come from); every other launch and every test run
(`--instrument`) has no profile and reads what it read before, because suites compare with Robolectric's values.

| Surface | Class |
| --- | --- |
| `Build`, `Build.VERSION`, `SystemProperties` | `DeviceIdentity.beforeApplication`, from `DeviceIdentity.properties` |
| Native `__system_property_*` | `ElfLoader`, from the same map |
| `getprop`, adb's banner, `uname` in the shell | `AdbShell`, `AdbServer`, from the same map |
| `Runtime.availableProcessors`, `maxMemory`, `totalMemory`, `freeMemory` | `AppRuntime`, through `MethodTranslator` |
| `ActivityManager`'s memory and memory classes | `ShadowSimActivityManager` |
| `sysconf`, `sched_getaffinity`, `uname` | the bionic shim (`nativeSetDevice`) |
| `/proc/cpuinfo`, `/proc/meminfo`, `/sys/devices/system/cpu` | `DevicePaths`, `devicepaths.c` |
| xdpi, ydpi, refresh rate, the display's mode | `Device`, `ShadowSimDisplayManagerGlobal` |
| `BatteryManager`, `PowerProfile.getBatteryCapacity` | `ShadowSimBatteryManager`, `ShadowSimPowerProfile`, both from `DeviceProfile.batteryMah` |

- **`--build` and `--device-profile` win**, in `DeviceIdentity.properties`, so for every surface at once. A `--build` that changes a part of
  the fingerprint takes the device's fingerprint away, unless it gives one: it names a build that is no longer the one described.
- **A warm launch** has its own device whatever the standby booted with: the profile is read after the hand-off (`DeviceProfile.launching`).
- **The screen** is there from attachBaseContext (`SimRunner.forLaunch`), with its exact pixels (`DisplayPixels.launching`:
  Robolectric's own are whole dp times the density), of a named device and of any other; an `--instrument` run keeps its own.
- **The control command `device NAME`** changes the screen of the running app, not who the device is: `Build` does not change in a
  running process on a phone either.
- **The heap** is not made smaller. `maxMemory` is the device's `heapgrowthlimit` (`heapsize` with `android:largeHeap`), and an app is told
  it uses at most three quarters of it.
- **The refresh rate** is the panel's highest, at most `--max-fps`.
- **The battery** is one number however an app asks, in a launch without a device and in a test run too: 4,000 mAh there. `PowerProfile` said
  2 mAh, the framework's template, while `BatteryManager` counted from 4,000.
- **Processors whose parts are not known** have no implementer, variant, part or revision line in `/proc/cpuinfo`. It named Apple, the
  Mac's (0x61). A launch without a device still does.
- **xdpi and ydpi** are the density's own where the panel's size is only assumed.
- **Compose's lazy lists prefetch** on a named device, as on a phone: Compose turns that off when `Build.FINGERPRINT` is
  "robolectric" (`TestActivities.prefetchFingerprint`), which it still is without a device.

## The simulated phone identity

The phone identity is separate from a named device profile: `--device` picks the screen and `Build` fields, while
`PhoneProfile` (`runtime/src/main/java/dev/apksim/PhoneProfile.java`) gives every launch or instance one fictional
SIM and device identity, or no SIM with `--no-sim`. Its design, fields, validation and shadow behavior are in
[phone-identity.md](phone-identity.md). Physical devices' telephony services are not modelled beyond this profile.

## The serial number

An app gets what the phone service gives it on Android 10 and later (`ShadowSimBuild`, `TelephonyPermissions` in AOSP), with or without a
device and in test runs: `Build.getSerial()` is the serial for an app that holds `READ_PRIVILEGED_PHONE_STATE`, "unknown" for one that targets
less than 29 and holds `READ_PHONE_STATE`, and a `SecurityException` for every other. `Build.SERIAL` is the serial only for an app that
targets less than 28, from Application.onCreate on: the data slot, which the default serial comes from, is taken just before that. `ro.serialno` and
`ro.boot.serialno` read empty to the app, in Java and in native code.

The shell sees it, as a device's does: `adb shell getprop ro.serialno` (`AdbShell`, `DeviceIdentity.serialIfKnown`; empty until the slot is taken). The
manager and `apksim instance` have the instance's serial in `instance.json`, and adb and the Android CLI go by the address (`localhost:PORT`).

Not here: the other ways an app may be let in (a device or profile owner, a carrier's app, the `READ_DEVICE_IDENTIFIERS` app op).

## System.getProperty

App code gets ART's values on every device and in test runs: "The Android Project" for the four vendors, "Dalvik", 2.1.0,
"Android Runtime", 0.9 and so on (`AppProperties`; from libcore's `AndroidHardcodedSystemProperties` and `sun.misc.Version`). A large chat
app picks the class its native code is built for by whether `java.specification.vendor` has "android" in it, and crashed
with the JDK's. Properties only a desktop JVM has are null. `http.agent` is made as `RuntimeInit` makes it.

Objenesis, Mockito, Byte Buddy and MockK get the JVM's own values: they make classes for the VM they run on. `System.getProperties()` and
calls through reflection also give the JVM's.

## What still tells

- GL: vendor, renderer and extensions are the host's or null (two device-information apps crash on the null, with and without a
  named device). TLS and the camera are apksim's.
- Sensors: names and vendors are Goldfish's, the emulator's. No published list with every sensor's name was found.
- A Galaxy's `FINGERPRINT`, `ID`, `DISPLAY`, `HOST`, `PRODUCT` and `BOOTLOADER` read "unknown", which some apps' emulator checks look for.
  Samsung publishes a build's incremental and patch level only. Its kernel's name is not published for Android 17 either: `6.6.0-apksim`.
- `getprop`: `ro.debuggable`, `ro.secure`, `ro.adb.secure`, `service.adb.root` and the serial are apksim's, because its adb is a debuggable device's (the app does not see the serial).
  An app's own `getprop` reads a retail device's three and what its `Build` reads (translator-and-caches.md "Commands an
  app runs"). With no named device `Build.TYPE` is `user` and `Build.TAGS` `release-keys` (`DeviceIdentity.retailBuild`).
  `Build.IS_USER`, `IS_USERDEBUG` and `IS_ENG` follow whatever `TYPE` ends up as, `--build`'s too (`typeFlags`).
  `ro.product.<partition>.*` and `ro.opengles.version` are absent.
- `pixel-10-pro-fold`: the processors' parts were not found, so `/proc/cpuinfo` does not name them; its kernel's name ends in
  `-4k`, and pages here are 16 KB.
- Densities are the presets' (420 and 450), where retail phones were measured at 450 and 480.

## What was checked

`scripts/check-device-identity.py` (a quick check): every key of every device in attachBaseContext, onCreate and the first
activity (and the display again after a rotation and a theme change), compared between Java, native code, /proc and `getprop`; `--build` over it; a device without a profile; the serial, refused to the app and there in the
shell, with `--serial` too. `DeviceIdentityTest` and `Target28Test` have the serial's rules for the two targets, and a build of the test app for 27 had
`Build.SERIAL` by hand. By hand on
2026-12-22: AIDA64 on `galaxy-a56` and `pixel-10-pro-fold`, cold and warm; `translate-all.java` on the test app changes the 36 classes
that call the methods above and no other; flinging the test app's list, two interleaved runs, 118 fps on average, as without a
device. Not checked: a device profile's values through `Runtime.exec("getprop")` from an app (translator-and-caches.md "Commands an app runs"),
and the figures against a retail device in hand.

## Display changes

On a reshape that changes dpi, `DeviceControls` updates Java's `ro.sf.lcd_density` and the native property
before notifying the app. The display changes, not the build identity. See `scripts/slot-fidelity-check.py`.
