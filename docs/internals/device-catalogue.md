# The device catalogue

`device-profiles.md` has what a named device is to an app and which class answers it; this is where the lines of the others come
from: `DeviceCatalog.device` sets `DeviceProfile.others`, once a launch names one.

`--device samsung/a16` is any of 25,418 real devices by brand and code name, beside the eight of `devices.tsv`, whose old names
keep working. `scripts/import-device-catalog.py` writes them to `runtime/src/main/resources/dev/apksim/catalog/` from two pinned
commits (both Apache 2.0): Google Play Console's device catalogue as hossain-khan/android-device-catalog-parser has it, and what
execubench's probes read of 83 of those devices. Battery, refresh rate and panel size are in neither: they come from `scripts/device-figures.tsv` ("Battery and
panel" below). The same commits and list give the same bytes; `--check` compares. No serial number, SIM or boot digest is read from a probe.

| File | What |
| --- | --- |
| `00.tsv` to `15.tsv` | A device a line, in the file its code name's bytes add up to modulo 16, sorted: code name, brand, maker, name, kind, RAM (a range), chip, GPU, screens, densities, ABIs, SDKs, GLES versions, `key=value\|...` measured, and `key=value@source\|...` of the battery and panel |
| `groups.tsv` | What measured devices of one chip, or one brand, agree on, and how many they were |
| `about.tsv` | The sources: date, commit, SHA-256, licence, counts (`figures.*`: the battery and panel ones) |

A launch reads one of the 16 files, and only for a name that is no preset, kind or size; any other launch reads none. A code name (`grizzly`) or a model
code alone also works when only one device has it. `DeviceCatalog` reads them,
`DeviceSearch` is `apksim devices`, and `DeviceProfile` gives a launch the result as it does a line of `devices.tsv`.

How many there are, in `apksim devices stats` (2026-12-22):

- 25,418 in the catalogue: 83 measured and 25,335 known from the catalogue alone. 14,701 **of these** can be run.
- 16,851 more by name only, **outside** the 25,418: they are in Google's list of model codes and not in the catalogue. They are found by a
  search and cannot be run. The number is of the day `apksim devices update` fetched the list; without the list there are none.
- The eight presets of `devices.tsv` are counted apart.

Google's list (`supported_devices.csv`) has no licence, so it is not in the repository, the jar or a release: `apksim devices update` fetches it
to `STATE/devices/models.zip`. A launch needs it for the model code (`SM-A165F`) of a device nobody measured, and says so when it is missing.

**Which value a launch takes.** `apksim devices show samsung/a16` says of each value how it is known: `measured`, `catalogue`, `inferred`,
`configured`, `published`, `assumed` ("assumed: not a figure of this device"), or `unpublished` for one that is not there. `--json` has the same words in
`basis`.

- Screen: the measured density, else the highest one listed, and the size with the most pixels. The catalogue lists sizes and densities apart, some
  of them of a display mode the device does not come in, or of another device, so (`Entry.screen`): a device that is also a preset has the preset's
  size; a phone does not take a size 600 dp wide or more when another is listed; and a panel 1440 pixels across with a density of up to 480, which
  belongs to the 1080 mode such phones come in, is taken in that mode (Galaxy S24 Ultra: 1440x3120 and 450 are listed, a launch has 1080x2340).
- Maker: the catalogue's, spelled as measured devices of that maker have it in `Build.MANUFACTURER` ("samsung"; "Xiaomi" for Redmi).
- RAM: the measured MemTotal, else the low end of the catalogue's range. The whole range is kept and shown.
- Model: the measured one, else the only one Google lists under the brand (else under the maker). With several, `Build.MODEL` is "unknown", the
  launch says which there are, and `--device samsung/a16/SM-A165M` takes one. A model other than the measured one keeps the hardware and loses the
  product name and the build. A folding device runs as its preset, whose values are one model's, so `--device samsung/q7q/SM-F966U` is refused.
- Fingerprint and the other build values: only of a device probed on the Android version that runs here (seven Pixels). Never made up, and never
  another version's.
- Processors: measured, or those of the measured devices with the same chip (1,876 devices with both), when these all agree. The catalogue's chip name is not
  used where devices that share it have different chips (it calls the Pixel 11's a Tensor G5). Heap limits: measured, or what all measured devices of the brand have.
- `ro.build.type` and `ro.build.tags`: a retail phone's.
- Battery, refresh rate and panel size: below. A catalogue device that is also a preset has the preset's.
- The kernel's name without a build: `6.6.0-apksim`, as without a device.

## Battery and panel

`scripts/device-figures.tsv` has 718 values, each with the repository, commit and file it was read in and the file with its Apache 2.0 notice:

| Value | Devices | From | Basis |
| --- | --- | --- | --- |
| Battery | 524 | `battery.capacity` in the `power_profile.xml` of LineageOS's tree for the device | `configured` |
| Refresh rate | 157 | `config_defaultPeakRefreshRate` there, or in the common tree it builds on: the rate Android goes up to by default | `configured` |
| Panel size | 37 | Google's SDK definitions of its own devices (`nexus.xml`) | `published` |

`scripts/device-figures.py` makes the list from downloaded trees and `check` fetches every file again and compares. A value is taken only when the device's code name
is that of the tree (or one the tree's build file names), the brand is the tree's, and the file or one beside it has the notice. Left out by hand: 19 batteries more
than 6% away from what LineageOS's wiki says (`DISPUTED`), and five entries sold with 144 Hz whose tree sets less (`SLOWER`). Another panel can still do more than its
tree sets.

**Every other device gets one default**, marked `assumed`: 4,000 mAh, 60 Hz, and a panel as large as its density says (diagonal pixels / dpi), so xdpi and
ydpi are the density's. These are for the app to get one answer however it asks, and are no device's figures.

Turned down: LineageOS's wiki and stf-device-db (CC BY-SA: used to compare, not copied), the kernels' device trees (GPL), lists without a licence or whose data's
origin is unclear, makers' and review sites' pages whose terms forbid collecting, and Wikidata (few devices, no code names). So the Xiaomi 13's 6.36 inches are on
its maker's page and not here: it has 5.98, `assumed`.

**What cannot be run** is still found, with the reason: a TV, watch, car, desktop or PC (their shells and input differ; use the generic kinds), an
unknown kind, a device without `arm64-v8a`, or a screen outside the limits of `--device WxH`. A device never seen on Android 17 runs, and the launch notes that this is
assumed: only 428 were seen on it. The catalogue lists folding devices by their open screen as "tablet", or as "phone"; only the presets fold.

**JSON.** `--json` on `search`, `show` and `stats` is what other tools read. `format` is 1: fields are added, never renamed or removed. A search answers `format,
catalogue, models, total, offset, devices`, each device with `key, brand, manufacturer, name, codename, models, form, runnable, reason, data, screen, ram, soc,
gpu, abis, sdks, android17, fingerprint, preset`; a missing value is null. `key` is what `--device` takes and is stable. `data` is `preset`,
`measured`, `catalogue` or `name`. Errors go to stderr: exit 1 for no such
device, or a code name several brands share (they are listed), and 2 for an option it cannot take.

## What still tells

What device-profiles.md lists, and:

- A catalogue device whose chip nobody measured has the Mac's number of processors, and its heap limits are the framework's unless the brand's are known.
- A catalogue screen can be another device's or another mode's where the record has nothing better: 423 of the 9,571 phones that can be run are 480 dp wide or
  more, most of them small tablets that the catalogue calls phones.
- `apksim serve` and `apksim avd install` take the names of `devices.tsv`, not the catalogue's.

## What was checked

`scripts/check-device-catalog.py` (a quick check): the files, then `apksim devices` with a list of 20,011 made-up model codes; with `--apk`, as
on a Mac in the quick checks, it also launches `google/grizzly`, `samsung/a16`, `Lenovo/TB336FU` and `Xiaomi/fuxi`, or the devices named, and compares every
surface with `check-device-identity.py`'s code, and with the made list a second model code of a Pixel 8a, whose empty lines must be absent for Java and native code alike.

By hand on 2026-12-22: AIDA64 on `google/grizzly` (Pixel 11
Pro), `samsung/a56x/SM-A566B`, `Xiaomi/fuxi`, `google/tangorpro` and `Lenovo/TB336FU` shows the values of `apksim devices show`, the same after a hand-off to a standby (the first
and third). Cold first frame of the test app, eight interleaved runs each: 1592 ms without a device, 1594 on `galaxy-a56`, 1574 to 1636 on three catalogue devices. The files add 3.5 MB to the jar. Of the
14,701 that can be run, those named here were. `scripts/device-figures.py check` on the same day: all 718 values are in the 716 files at their commits, with the notice.
