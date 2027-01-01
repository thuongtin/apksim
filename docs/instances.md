# Saved instances: `apksim instance`

An instance is an app with a device, an identity and data of its own, under an id that stays the same. It is opened,
closed and opened again as the same phone. Several of one APK run at once without sharing anything.

On a Mac, a checkout can also build a window for these commands: `manager/scripts/build-app.sh` prints the path of the app.

```bash
apksim instance create app.apk --device galaxy-a56 --name "Test A"    # prints the id: i3f09c1d2ab
apksim instance start i3f09c1d2ab        # its window opens; --headless for none
apksim instance list
apksim instance stop i3f09c1d2ab         # asks the app to quit and waits (--wait SEC, 15)
apksim instance backup i3f09c1d2ab       # a copy of its data, while it is closed; `restore ID --yes` puts it back
apksim instance delete i3f09c1d2ab --yes # the instance and the app's data, for good
```

The app is an APK, or one delivered as [splits](internals/translator-and-caches.md#split-apks): an `.xapk`, `.apks` or
`.apkm` file or a folder of APKs. Without `--name` an instance gets the app's own label and the end of its id.
The instance keeps [a copy of the APK](#the-apk), so the file can then be moved or deleted.

An app that will not run in apksim can have [an Android emulator](#android-emulator-instances) instead (`--emulator`).

`create` also takes `--locale`, `--timezone`, `--category`, `--tag` (again for each), `--note` and
[`--phone KEY=VALUE` / `--no-sim`](#the-simulated-phone). `set ID` changes the name, category, tags (`--no-tags` clears
them), note, [adb](#adb-and-the-android-cli) (`--adb on|off`), [the simulated phone](#the-simulated-phone)
(`--phone KEY=VALUE`, `--no-sim`), [how the app's libraries run](#apps-with-settings-of-their-own), [the APK](#the-apk) (`--apk APK`)
and [the device](#another-device) (`--device D`).
`import` makes an instance of [data from another state folder](#bringing-in-data). `apks`, `add-apk` and `delete-apk` are for [the library](#the-library) of APKs. `start`, `stop` and `delete` take several ids. Every command
takes `--json`. The status is 0, or 1 when something was refused (stderr says why), or 2 for a bad command line.

## The device
`--device` is one of apksim's own (`phone`, `tablet`, `galaxy-s25`, ...), a size (`1080x2400px@420dpi`), or a real device as
`apksim devices` names it: its key (`BRAND/DEVICE`), or its key and a model code (`BRAND/DEVICE/MODEL`, one argument even
with a space in it).

```bash
apksim devices search pixel 8 pro
apksim instance create app.apk --device "google/husky/Pixel 8 Pro"
```

The catalogue is asked once, by `create`. What is saved is its own spelling of the name with the model code, also when
that is the device's usual one, so the instance stays that device when a later catalogue calls another model the usual
one. A device whose code is not known here (it has several, or `apksim devices update` was never run) is saved by its
key. A device apksim cannot run is refused with the reason. An apksim without the `devices` command takes its own names
and sizes only.

### Another device

```bash
apksim instance set i3f09c1d2ab --device galaxy-a56   # and --device phone gives the first one back
```

Only while the instance is closed, and it takes what `create --device` takes. Only the name of the device in `instance.json`
changes, and each launch reads the rest from it:

- **Changes:** the screen's size, density and shape (folding or not), the processors, memory and battery, and what the app
  reads of the device: `Build`, the system properties, WebView's user agent, and the device's name in Settings and Bluetooth.
- **Stays:** the app's data, the APK, `ANDROID_ID`, the serial, the simulated phone, what the app or somebody wrote to
  Settings, language, time zone, category, tags and note. A backup goes back into the instance as before.

An app, or its server, may take the instance for a new device and ask to sign in again. An Android emulator instance has
one display and no other. On the ART engine (`--engine art`) a named device is the screen only ([ART](art.md)).
ApksimManager has the same in the details' "Thiết bị" tab: "Đổi kiểu máy...".

## The simulated phone

Every apksim instance has a fictional, deterministic phone identity: an IMEI and IMEI SV, an optional CDMA MEID, and
one inserted SIM with ICCID, IMSI, carrier, phone number, network type and matching signal and cell. The full profile
is saved as `phone` in `instance.json`; two instances have different ids and therefore different generated identities,
and the same instance keeps its identity when it is reopened or its instance folder is backed up and restored. An
instance from an older apksim without `phone` still opens and gets the same deterministic profile from its id.

```bash
apksim instance create app.apk --phone imei=353885102021794 --phone networkType=nr
apksim instance create app.apk --no-sim
apksim instance set i3f09c1d2ab --phone phoneNumber="202-555-0199"
apksim instance set i3f09c1d2ab --no-sim
```

`--phone KEY=VALUE` is repeatable; `--no-sim` starts with no SIM and empties the SIM fields while keeping the device
identifiers. The fields are `sim`, `imei`, `imeiSv`, `meid`, `phoneType`, `iccid`, `imsi`, `simOperator`,
`simOperatorName`, `simCountryIso`, `networkOperator`, `networkOperatorName`, `networkCountryIso`, `phoneNumber` and
`networkType`. A JSON description takes the same object under `"phone": {...}`. Values are validated before anything is
saved; a refusal leaves `instance.json` as it was. Android emulator instances have no simulated phone profile and
refuse these options. See [Simulated phone identity](phone-identity.md) for every field, default, validation rule,
permission and API behavior.

`create --json` reads one description or a list of up to 200 from stdin and creates all of them or none:

## The window
On a Mac the Dock, the menu bar and Cmd+Tab show the app's own icon and name, followed by the instance's name. An app
seen for the first time gets its icon after its first frame. A downloaded release that still carries macOS's quarantine
mark (the Homebrew cask keeps it) shows as `java` instead, with one line that says so.

`start` opens the device's window on a Mac, in front of the others but without taking the keyboard (`--window nofocus`);
another [`--window` mode](../website/docs/devices-and-launch-options.md) can be named: `canvas` waits in the menu bar.
Windows open together are stepped right and down, and one that closes leaves its place to the next.

The display is the device's and stays so. Dragging an edge scales the picture and keeps the device's shape; the
resolution and density the app reads do not change. In full screen the display is centred on black. After a rotation or a
fold the window has the new shape. (A plain `apksim app.apk` resizes the display instead, as a freeform window does;
`--lock-display` gives it this behaviour.)

## adb and the Android CLI
An open instance is an adb device of its own, so `adb` and Google's Android CLI can drive several at once, each by its
serial:

```bash
apksim instance start i3f09c1d2ab i52c7e90a14
apksim instance list                     # ... Test A  [pid 4242, emulator-5584]
android layout --device=emulator-5584 --pretty
android screen capture --device=emulator-5582 -o b.png
adb -s emulator-5584 shell input tap 400 900
```

A script finds the serial of an instance by its name:

```bash
apksim instance list --json | python3 -c 'import json, sys
for i in json.load(sys.stdin):
    if i.get("name") == "Test A": print(i["adbSerial"] or "")'
```

**It has no password.** The adb device listens on loopback only, but adb has no authentication here: while an instance
is open, every process on this Mac, of any user, can read its screen and its app's data, type into it and run commands
in it. That includes an app in another instance, which may connect to loopback like any program: switch adb off for the
instances an app you do not trust runs beside. `create --no-adb`, or `set ID --adb off` from its next start, opens it without the adb device. (The control port
that `list` shows is another way in, for processes on this Mac too.)

**The app can tell.** With adb on, an app reads USB debugging as on (`Settings.Global.ADB_ENABLED`), as on a phone, and
some refuse to run then. With `--adb off` it reads as off.

**The serial stays the same** as far as it can. An instance takes a place among the sixteen adb has for emulators
(`emulator-5554` to `emulator-5584`) at its first start and asks for that one each time (`instances/ID/adb`). Places are
given from 5584 down, because a real emulator takes the lowest free one, and none in use is ever taken: when something
else has the place, the instance uses another for that launch. From the seventeenth instance on, two or more have the
same place, and the serial is the same each time only while the others with it are closed. So read the serial from `list` rather than assume it.

**The sixteen places are shared** with every emulator on the Mac. With all of them taken, an instance uses an ordinary
port and asks the adb server to connect to it: its serial is then `localhost:PORT`, another each time, and `adb emu`
does not reach it. If `adb devices` does not list it, type `adb connect localhost:PORT`. It disconnects itself when it
closes; one ended by `kill -9` leaves an `offline` line, which `adb disconnect localhost:PORT` removes. A real emulator
started when instances have all the places finds none: close one first.

## Android emulator instances
Some apps do not run in apksim: they check their own code while it runs, and close when it is not what they
shipped. For such an app an instance can be Google's own Android emulator instead, which runs the APK unmodified on
Android's own system image:

```bash
apksim instance create app.apk --emulator --name "Large app"
apksim instance start ID                 # the emulator's window; --headless for none
apksim instance backup ID                # its whole device, while it is closed
apksim instance restore ID --yes         # that backup back, in the same instance
```

`list`, `set`, `stop`, `delete`, `events` and the manager treat it as they do the others.

**What it needs.** The emulator, `platform-tools` and the system image
`system-images;android-36.1;google_apis_playstore;arm64-v8a` of the Android SDK in `ANDROID_HOME`, `ANDROID_SDK_ROOT` or
the usual folder. Nothing is installed or upgraded there: when a part is missing, `create` and `start` say which. An
instance takes 2.5 to 4.2 GB of memory and 5 GB of disk, which grows with what the app keeps (its data partition ends at
12 GB). Two can be open at a time.

**What the app sees.** An emulator, and nothing hides that: the model is `sdk_gphone64_arm64`, with the emulator's own
build. Only the display has the size and density of `galaxy-a56` (1080x2340, 450 dpi); no other `--device` is taken. The
language and time zone are set in the device's own Settings, so `--locale` and `--timezone` are refused. An app that
refuses emulators refuses this one.

**The first start** installs the app and opens it (34 seconds for the test app, 41 for a large one). Terms, an age question or a sign-in are left for
you, in the window. A later start boots Android again (no snapshots are used), and installs again only after the APK
changed.

**When Android refuses the APK**, it stays on without opening the app, and `list` says why: the app in the emulator is signed with
another key or is a newer version, or the APK is marked `testOnly`. Nothing is uninstalled and no data is deleted for you.
To go on with the APK, uninstall the app in the emulator, which deletes its data, then `stop` and `start` the instance. For
a `testOnly` APK, which Android Studio's Run makes, `stop` the instance, give it one from Build APK or Gradle's `assemble`
with `set ID --apk APK`, and `start` it.

**Its serial** is `emulator-5680` or a lower even number, kept from one start to the next while nobody else has it. Those
ports are above the sixteen that adb looks at by itself, so other emulators and ordinary instances keep theirs. adb
cannot be switched off for it.

**What it goes without.** Bluetooth, UWB and Wi-Fi between emulators: they need `netsimd`, one process shared by every
emulator of the Mac, and an emulator that loses it crashes. The internet works as usual. There is no camera and no
microphone.

**Backup** copies the device, app and data, to the instance's folder in under a second on APFS, which shares the blocks
until they change. There is one per instance; a new one takes its place (the manager asks first and shows the old one's
date, the command does not ask). It goes back into the same instance only: a second device made of it would be the same
phone twice, so there is no clone. `delete` removes it with the rest.

A device that is damaged is not copied, and a damaged backup is not put back, as far as the files show it: `config.ini`
missing or without its contents, a data disk that is empty or does not begin as one, or one missing that the other side
has. The refusal says that the other side stays as it is. Damage further inside a disk is not seen, and such a device does
take the backup's place: when an app or Android stops working, restore before you back up again.

`start` refuses such a device too when there is a backup with data, and says to restore it: the emulator would make an
empty disk in the place of one that is gone, and the next backup would be of an empty phone. When that backup cannot be put
back either, it says to create a new instance. Without a backup there is nothing to lose, and the emulator does open with an
empty disk.

A device that was never opened has no data disks yet and can be backed up, but that backup is not put over the device once
it was opened: for an empty phone, create a new instance. Such a backup keeps no `start` from opening the device.

**A proxy** is not used here either, and `start` refuses such an instance ([below](#a-proxy-is-kept-but-not-used-yet)). Nor can
`APKSIM_BROWSER_PROXY` reach Android's browser and WebViews: `start` refuses with that variable set.

**Stop** turns Android off as its power button does, so that the app's data is written (4 to 6 seconds; `--wait` is 60
here). `stop` and `delete` act on nothing but what the instance opened: right before each step the process must be the
one it started, with its virtual device's name and its port on the command line, and what answers on the port must give
the same name. When a process id was used again by something else, the command refuses. The adb server is never stopped.

**When `stop` cuts it off.** An Android that does not turn off is cut off (`adb emu kill`), and what its apps had not
written yet is lost. That happens 20 seconds after it was asked at the earliest, and not before 60% of `--wait`: after 36
seconds with the usual 60. With a `--wait` of 20 or less it never does: `stop` then says that the instance is still open.
`--force` ends the process once the wait is over. While Android still boots, installs or opens the app, `stop` ends
the emulator at once, without turning Android off.

**Not solved.** On the emulator, some videos in one large app were green; why is not known. Not tried: a proxy, and an
app that Google Play in the emulator updates (the instance goes on with its own copy of the APK).

## Pictures and videos
```bash
apksim instance push ID photo.jpg clip.mp4      # prints where each went: /sdcard/Pictures/photo.jpg
```

Videos (`mp4`, `mov`, `m4v`, `webm`, `mkv`, `3gp`) go to the instance's `/sdcard/Movies`, pictures (`jpg`, `jpeg`, `png`,
`webp`, `heic`, `heif`, `gif`) to `/sdcard/Pictures`, where the app finds them through MediaStore. A name that is taken
gets a number (`clip (1).mp4`): nothing is written over. A file is under a name MediaStore leaves out until it is whole, so
an app never lists half a video. It is marked as copied in from outside the app, as `adb push` marks one: an app without
the media permission does not see it, as on a device. Other files are refused; the rest of a list is still copied, and the status is then 1. `--json`
answers one row for each file: `file`, `ok`, `to`, `error`.

In the manager, pictures and videos dropped on an instance's screen or icon go to that instance. Dropped together with an
app, only the app is added and the form says that the pictures and videos were not copied: drop them by themselves.

An instance that apksim runs takes them open or closed, once it has been opened at least once. An open app sees a new
file at its next look at MediaStore, though a list it has drawn already may wait until the screen is opened again. An
Android emulator takes them only while it is on.

`push` is refused while an apksim instance is backed up or restored, or after a restore that was cut short until it is
opened once; a backup or restore asked for during a push waits for it. `delete` waits a few seconds for a push and then
refuses, so that the push does not leave files behind a deleted instance. A `start` or `backup` that meets a `delete` is
refused with `no instance ID`. A `delete` that was cut short (Control-C, a signal) leaves the instance either whole or gone from the list; run the same
`delete ID` again and it takes what is left, the data included. A file in the data or the instance's folder that is locked
(Finder's Get Info, `chflags uchg`) or that an access control list keeps from being deleted stays, the rest is removed, and
the message names it: unlock it and run the same `delete` again. apksim takes off no lock of yours, and follows no link
out of the folders it deletes. An instance whose `instance.json` is missing while it
still has data or a backup is not deleted: the message names the folders, and what becomes of them is up to you. Where a folder that the instance, its data or its browser's folder has to leave cannot be written (it is read-only, or locked with `chflags uchg`), or the instance's own folder cannot, nothing is deleted and the message names that folder. What a cut short delete left under an id that has an instance again is not finished by another instance's delete: that data is the instance's, and its own delete takes the leftover with it. The app may change its own storage while this runs, so `push` follows no link from apksim's state folder down: a
`Pictures` or `Movies` that is a link or a file is refused, and so is a state folder whose `cache` or `cache/data` is a
link (move the whole folder with `APKSIM_HOME` instead). In the manager, drag the files onto the instance's screen
or icon, or use "Chọn file…" in its details.

## The APK
An instance becomes visible to `list` only once its description is complete. If creation stops midway through
a batch, some complete instances may already be listed. Check the list before retrying the batch.

`create` copies the APK into the state folder, and the instance runs from that copy: the file it was made from can be moved
or deleted. On APFS the copy is a clone, which takes no space until the original changes; from another disk it is an
ordinary copy. A set of splits is copied as it is, neither merged nor signed again; of a folder, the APKs in it are, and
none if one of them is a link to a file that is not there.
Instances with the same APK share one copy, whatever the file was called or wherever it was. The copy stays after the last
instance that uses it, in [the library](#the-library), until you delete it there.

**A newer build** of the app is given to an instance with

```bash
apksim instance set i3f09c1d2ab --apk app-2.apk
```

while it is closed. The app's data stays, as when an app is updated on a phone, and the instance's Android emulator, if it is one,
installs the APK at its next start. The APK of another app (another package) is refused. A build written over the
original file does not change the instance: say `set --apk` again, or run `apksim app.apk` while you develop.

**An instance from an older apksim** names the original file and has no copy (`kept` is `false` in `list --json`). It gets
one at its next `start`, or from `set ID --apk` with that same file, and is not installed or read as a new app for it. When the copy cannot be made,
for lack of room say, `start` prints why and opens the instance from the original, as before. When the original is gone,
`start` refuses (`its APK is gone`) and deletes nothing: `set ID --apk APK` with the app's file from wherever you have it
opens the instance again, with its data.

**While the copy is made**, which takes a while only from another disk, `set --apk` leaves the instance closed: `stop` answers at
once, and `start`, `delete`, `backup` and `restore` refuse (`its APK is being copied`). A `start` that has to copy first is
`opening` from the beginning, and a `stop` meanwhile keeps the app from being opened, unless the copying
takes longer than `stop` waits: it says then that the instance is still open, and the app opens. When the process that copies is
killed, the instance is closed as before, and can be opened.

**When something goes wrong**, no half copy is used. `create` refuses when the disk is full (`cannot keep a copy of the APK`)
and leaves neither an instance nor a copy; `set --apk` leaves the instance with the APK it had. What a cut-off copying left is
removed by the next `create`, `set --apk`, `add-apk` or `delete-apk`.

**The name of the file** it was made from stays with each instance (`app.file` in `list --json`), and the manager shows it. The
copy's own path does not always have it: instances with the same content share one copy, which has the first file's name. An
instance made before apksim kept the name has none until the next `set --apk`.

**A [backup](#backup)** has no APK in it. An Android emulator's does, as the app is installed in it. After a
restore, the next start installs the instance's present APK when it is not the one in the backup.

## Apps with settings of their own
Some apps do not open with the defaults, because one of their native libraries checks its own code in memory or keeps
values where macOS does not. Two settings are for them, both [launch options](../website/docs/devices-and-launch-options.md)
of the Mac: `--translate-library NAME` runs that library through a translator, its own code unchanged in memory, and
`--proc-maps` gives the app a `/proc/self/maps` with the process's real memory. Both are experimental, and slower.

apksim knows the few apps that need them by their package (`KNOWN_APPS` in `scripts/instance.py`), and an instance of one is
opened with what it needs without being told. Nothing of it is saved in the instance, so a later apksim can correct it,
and no other app ever gets it. An instance can have its own instead:

```bash
apksim instance set ID --translate-library libone.so --translate-library libtwo.so --proc-maps on
apksim instance set ID --translate-library none      # none, also when apksim knows the app
apksim instance set ID --translate-library default --proc-maps default   # what apksim knows of the app again
```

`create` takes them too. `list --json` has what a start will use as `native` (`translate`, `procMaps`). A plain
`apksim app.apk` looks nothing up: give it the options. An Android emulator has no use for them and refuses them.

## Backup
```bash
apksim instance backup ID           # its data as it is now, in place of the backup before
apksim instance restore ID --yes    # that backup back, in the same instance; what it holds now is lost
```

The instance has to be closed. A backup is the app's data slot, what the slot keeps of the device (`/sdcard`, Settings,
permissions, the `ANDROID_ID`, accounts) and the cookies of the instance's browser. The files keep their mode, time and
links, and every one is compared with the original. On APFS the copies share their blocks with the originals until one of
the two changes. The name, the labels, the phone and the APK are not in it: `restore` leaves them as they are.

- apksim's lock files at the top of those folders (`.lock`, `.lock-webview`) are not copied. A folder or a link of such a
  name is the app's and is, as is any other name.
- There is one backup for each instance, in its folder. It goes with the instance when that is deleted, and is not for
  another instance or another Mac.
- A failure leaves the backup there was. A backup whose files were changed is not put back.
- Ctrl-C, SIGTERM and SIGHUP stop a `backup` or a `restore`, also while it waits for a push to end. During the exchange
  a `restore` first puts the data back as it was.
- A cancel that arrives once the new backup is about to take its place, or a `restore` is about to be complete, comes too
  late: that one is finished, with its old files removed, and counts as done.
- Exit code 130 says that not everything asked for was done. The instances that were are named:
  `cancelled; already done: ID`. Every other one is as it was.
- A cancel that came too late for the last id leaves nothing to stop: the exit code and `--json` are those of a command
  that ran to its end (0 when all went well), and it says `the cancel came too late, all of it is done`.
- A `restore` exchanges what is in the data folders and holds the slot's locks where they are, so that
  `apksim --data-slot ID`, typed by hand, cannot open the data halfway.
- A `restore` that is cut short is taken back at the next `start`, `backup` or `restore`: the instance then has the data from
  before it, with the folders' modes.
- An instance that was never opened has nothing to back up, and one without a backup nothing to restore (code `no-backup`).

[An Android emulator's backup](#android-emulator-instances) is its whole device.

## Bringing in data
An app that you ran with plain `apksim` has its data in the state folder of that launch, `work/` or the folder that
`APKSIM_HOME` named. `import` makes a new instance with a copy of it, which goes on as the same phone:

```bash
apksim instance import FOLDER --apk app.apk --name "Shop"     # FOLDER: the state folder; --slot NAME when not `default`
```

- **The source is only read.** Its files, times and rights stay as they are, and the app opens there as before. Do not use both
  from then on: a server sees one phone in two places.
- The app has to be closed there. `import` holds the slot's locks while it copies, so it cannot be opened meanwhile either.
- **It is the same phone**: the `ANDROID_ID`, the serial number, the simulated SIM and network and the app's keystore are the ones
  it had. They came from the slot's name there, which the instance keeps as `identitySeed`. The device is `phone`, as for a
  plain launch: say `--device`, `--locale` and `--timezone` when it was opened with those. The other options it was
  opened with, and saved defaults, are not known to `import` and are not taken over. It is [no adb device](#adb-and-the-android-cli)
  at first, as it was not one there.
- All files are compared with the source, and each SQLite database is opened, from a copy. A damaged one stops the import;
  `--keep-damaged` brings the data in as it is.
- A failure leaves no instance and no part of one, and nor does Ctrl-C, SIGTERM or SIGHUP. A process that was killed
  (SIGKILL) or a Mac that lost power while it copied can leave part of the data behind: the next `create`, `import`,
  `set --apk`, `add-apk` or `delete-apk` removes it. What cannot be removed is named on stderr, and tried again the time after.
- Importing the same data a second time works, with a warning (`sameDataAs` with `--json`): the two instances are one
  phone, so use only one of them.
- An app may have written the folder's own path into a file. Such files are brought in unchanged and counted, and `imported.json`
  in the instance's folder names them. When there are any, move the source elsewhere before you rely on the instance.
- A slot of a saved instance is refused, as its serial and phone are in its own `instance.json`.

## The library
The copies are the library: every APK an instance was made of, those of the instances you have now among them, to make
the next one from. In the manager it is "Kho APK" (Shift-Command-K), and the create forms and the command palette offer
what is in it.

```bash
apksim instance apks                          # each one: its id, size, last use, how many instances use it, what it is
apksim instance add-apk app.apk other.xapk    # puts APKs there without making an instance
apksim instance create "$(apksim instance apks --json | jq -r '.apks[0].apk')"   # from the one used last
apksim instance delete-apk 1f0c9a2b --yes     # the id, or its first 6 characters or more
```

- What is the same byte for byte is there once, whatever the files were called: `add-apk` says `already there`. Two versions
  of an app are two entries, and a set of splits is one. A file that is no APK, or a set without its base, is refused
  and leaves nothing.
- `delete-apk` refuses a copy that an instance uses (code `in-use`, with the instances' names), and every copy while some
  `instance.json` cannot be read, as that one may use it (`unknown-use`). Delete the instances first, or give them another
  APK. It needs `--yes`, since the file the copy was made from may be gone.
- Last use is when an instance was last made of it, given it or started with it.
- Commands at the same moment wait for each other: a lock is held from before a copy is looked for until the
  `instance.json` that names it is saved, and while a copy is deleted.
- What an entry says of itself (package, name, version, icon) is read from the APK once and kept beside the copies, in
  `instances/.apks/.info`. Deleting that folder loses nothing.
- Nothing is deleted by itself, so the library grows. On APFS a copy takes no space while the original is there and
  unchanged; after that it takes its size, which `apks` and the manager add up.

**An apksim from before the library** reads the same folder, but its `create`, `set --apk` and `delete` remove every copy
that no instance uses. If you run one on the same state folder, the APKs in use stay and the rest of the library goes.

## What is kept
`instances/ID/` in the state folder (`work/` in a checkout, `~/Library/Application Support/apksim` for a release), which
only you can read:

- `instance.json`: `id`, `name`, `app` (`package`, the path of the `apk`'s copy, and `file`, [what its own file was called](#the-apk)), `device`, `identity`, `slot`, `proxy`,
  `category`, `tags`, `note`, `created`, `schema` (1); optional `phone` ([the simulated phone](#the-simulated-phone), absent on instances made before it); and `adb`, only when it is `false`; `kind` (`emulator`), only for an Android emulator. An apksim from before `kind`, or
  from before `file`, lists an instance that has it as `broken` and does nothing with it. `native` ([its own settings for the app's
  libraries](#apps-with-settings-of-their-own)) and `identitySeed` (of [one that was brought in](#bringing-in-data)) are there only on instances that have them,
  and an older apksim lists those as `broken` too. An apksim from before `phone`
  lists an instance whose `instance.json` has `phone` as `broken` and does nothing with it; to downgrade, close the
  instance and remove `phone` from its `instance.json`.
- `adb`: the emulator place it asks for ([above](#adb-and-the-android-cli)).
- `log` and `log.1`: what the last launch and the one before it printed. `exit`: the last launch's status
  ([exit statuses](exit-statuses.md)). `run.lock` and `copy.lock`: held by the process that opens it or copies its APK;
  the kernel lets go of them when that process ends, however it ends.
- `backup`: its [backup](#backup). `imported.json`: what `import` copied, and from where.
- `avd` and `port`, for an [Android emulator](#android-emulator-instances) only: its virtual device, and the port it asks for.

`instances/.apks/` has the [copies of the APKs](#the-apk): `CONTENT/NAME`, where `CONTENT` is the SHA-256 of what is in the
APK and `NAME` what the first file with that content was called.

**Identity.** The serial number and `ANDROID_ID` are drawn at random when the instance is created and are never
changed; `create` does not accept them. `--locale` and `--timezone` are given as well when they were set.

**Data.** The app's data is in the [data slot](internals/storage-and-device.md) named after the id
(`cache/data/PACKAGE/ID`). The launch takes that slot or ends (`--data-slot`), so it never runs on another instance's data.

**The APK** is the instance's own [copy](#the-apk). The package, label and icon of a set of splits are the base APK's.

On a Mac an app cannot write `instances/`: a launch's sandbox refuses it (there is none on Linux, or with
`--no-sandbox`). An app that a website opened (`apksim beam`) cannot read it either.

An instance is opened with these options alone. Saved defaults (`apksim config`), a default device profile
(`~/.config/apksim/device.json`) and `APKSIM_` variables of the shell do not apply to it, but for `APKSIM_BROWSER_PROXY`, which is [used or
refused](#a-proxy-for-the-browser-and-webviews-of-one-launch).

## Runtime permissions

As on a phone, what you allow or deny stays with the instance's data: after a stop and a start the app has the same
permissions, and one denied twice is not asked for again. Delete (or `permission reset`) forgets them. What a launch
option grants (`--permissions grant`) lasts only for that launch. An Android emulator instance keeps its own, and its
backup carries them.

## Stop and delete touch one instance
- The process to stop is the one that holds the instance's data slot, as the kernel says it, not a number kept in a
  file. It is asked to quit only after its control port has answered with that process id and that slot. `stop --force`
  ends the process after the wait, when it still holds the slot and is apksim's. A launch whose app has not started yet is
  ended by its process group, when that process still is this instance's launch.
- `delete` refuses an open instance, and one that files are still being pushed into after a short wait. It removes the slot, what the slot keeps of the device (`ID.device`), the cookies
  of [its own browser](internals/browser.md) (`browser/PACKAGE/ID`) and the instance's folder, and follows no link.
- An id is `i` and ten hexadecimal digits: nothing else is made into a path. An `instance.json` that says something
  impossible (another instance's slot, a path for a package) makes the instance `broken`: it is listed with the reason,
  and nothing is done with it.

## A proxy is kept but not used yet
A description given to `create --json` can hold a `proxy` (`scheme` `socks5` or `http`, `host`, `port`, and `secret`,
the name of a Keychain item as `keychain:NAME`; a password is refused). Give a host name, a full dotted decimal
IPv4 address or an IPv6 address. An older instance with a misspelled proxy stays in the list, still blocked.
apksim has no `--proxy` yet, so `start`
**refuses** such an instance: it would use the Mac's own connection. (`apksim --data-slot ID app.apk`, typed by hand, is
an ordinary launch: it knows nothing of `instance.json`.)

## A proxy for the browser and WebViews of one launch

```bash
APKSIM_BROWSER_PROXY=http://HOST:PORT apksim instance start ID
```

What the instance's [browser window](internals/browser.md) and its WebView pages ask for goes through that proxy (`http`, `https` or
`socks5`), and when the proxy does not answer the page is an error: nothing goes around it. **The app's own connections do
not go through it** and use this Mac's own, which `start` says each time. It is for that launch, also when the app starts itself over or
a new build is installed with adb; the next `start` without the variable has none, and `instance.json` and the log do not keep it.

`start` never leaves the variable out without a word. It refuses:

- a value that is not `SCHEME://HOST:PORT`, or has a user name or password in it. Use a host name, all four decimal
  numbers of an IPv4 address without leading zeros, or an IPv6 address in square brackets. The message does not repeat the value.
- [an Android emulator](#android-emulator-instances), whose browser and WebViews are Android's own.
- an instance with a proxy of its own, as above.

An empty variable (`APKSIM_BROWSER_PROXY=`) counts as not set: the browser and WebViews then use this Mac's own connection.

A manager opened from a shell with the variable hands it on to every instance it opens, and a notice in its window says that the
app's own connections do not go through it.

## For a program
`create --json` reads one description or a list of up to 200 from stdin and creates all of them or none:

```bash
echo '[{"apk": "app.apk", "device": "phone", "name": "A", "tags": ["smoke"]}, {"apk": "app.apk", "device": "tablet"}]' |
  apksim instance create --json
```

`list --json` gives what `instance.json` has and the state now:

| Field | Meaning |
|---|---|
| `state` | `opening` (until the first frame), `running`, `stopping`, `stopped`, `failed` (the last launch ended by itself with a status other than 0), `broken` (then only `id` and `error`) |
| `pid`, `port` | the app's process and its [control port](internals/control-commands.md), while it is open |
| `adb` | whether it is opened as an adb device: `true` unless it was switched off |
| `adbSerial` | the serial for `adb -s` and `android --device=`, while it is open: `emulator-N` or `localhost:PORT` |
| `firstFrameMs` | how long the launch took to its first frame |
| `exit` | `code` and `reason` of the last launch, once it ended. The reason is empty when something outside ended the process (`kill -9`): apksim had no time to say one |
| `opened`, `created` | seconds since 1970 |
| `log`, `data` | paths |
| `blocked` | `proxy` when it cannot be opened |
| `app` | `package`, `apk` (the path it runs from) and `file`, [what its own file was called](#the-apk); `null` for one made before apksim kept that |
| `phone` | the simulated phone profile (the same fields as `instance.json`'s `phone`), absent on an old instance without one and on an Android emulator |
| `kept` | whether it runs from [its own copy of the APK](#the-apk); `false` for one from an older apksim until it gets one |
| `native` | [how the app's libraries run](#apps-with-settings-of-their-own): `translate` and `procMaps`, only when there is one |
| `backup` | when it was backed up, or null |
| `kind` | `emulator`, only for an Android emulator, whose row also has the next three (`stage` is in an apksim instance's row too, while its data is copied). Its `port` is null |
| `stage` | what it is doing before its app is open (`copying`, its APK; `booting`, `installing`, `starting`) or with its backup (`backup`, `restore`; also in an apksim instance's row, only then, with `state` `stopped` and no `pid`, and `stop` refuses it), `refused` when Android runs and did not install the APK, `unopened` when Android runs and the app stopped by itself, else null |
| `refusal` | why Android did not install the APK, while `stage` is `refused`, else null |
| `windowed` | whether the emulator has a window; null while it is closed |

`inspect APK... --json` says what is in APKs or sets without creating anything: `[{"apk", "package", "label", "icon",
"error"}]`, in the order given. `icon` is `{"type", "data"}` (a media type such as `image/png` or `image/svg+xml`, and
base64) or null; an APK that cannot be read has only `apk` and `error`, and the status is then 1.

`apks --json` is `{"apks", "bytes", "unknown"}`: the entries of [the library](#the-library), the last used first, their size
together, and the instances whose `instance.json` cannot be read. An entry has `id`, `apk` (the copy's path, for
`create` and `set --apk`), `file` (what the first file with this content was called), `used` (seconds since 1970), `instances`
(ids), `bytes`, `files` (how many APKs it is), `package`, `label`, `version`, `versionCode`, `icon` (a file's path, or null) and `error`:
when that is not null, the APK cannot be read and what it says of itself is missing.

`start`, `stop`, `delete`, `backup` and `restore` answer `[{"id", "ok", "error"}]`. A `start` that gave the browser and WebViews the proxy of
`APKSIM_BROWSER_PROXY` has `"browserProxy": true` too. A refusal that a program may want to
explain in its own words has a `code` too: `no-apk` (the file is gone), `other-app` (the APK is of another package),
`no-space` (for the APK's copy), `open`, `copying` (its APK, for a `set --apk`, or a backup or restore), `no-backup`, and of an Android emulator `no-sdk`, `no-image`, `limit` (two are open) and
`no-port`. `add-apk` and `delete-apk` answer `[{"apk", "ok", "error"}]`, with the `id` when it went well (and `new` of what was
added), and the codes `no-apk` (none with that id), `in-use` and `unknown-use`. `create --json` and `set --json` then print `{"error", "code"}`. In a description, `"kind": "emulator"` is
`--emulator`, `"native": {"translate": ["libone.so"], "procMaps": true}` is `--translate-library` and `--proc-maps`, and `"phone": {...}` is the simulated phone profile (refused for an emulator, and with unknown or invalid
fields).

`events` prints one JSON object a line until its reader goes away: first `snapshot` (`instances`, all of them), then
`changed` (`instance`), `deleted` (`id`) and a `tick` when 10 s passed without another. With `--stats SEC` also `stats`:
the `memoryMB` and `cpuMs` (CPU time so far) of those running. Each has `at`, in milliseconds. Nothing keeps running
for it: the state is read twice a second from the files and the kernel, so a program that is closed and opened again
sees the instances that kept running.

Checked by `scripts/instance-check.py` (CI, with a stand-in for the launcher, its catalogue too; `--real APK` on a Mac opens five devices)
and, in the Linux image, by one instance in `scripts/ci-smoke.sh`'s app leg. Android emulator instances: `scripts/android-emulator-check.py` (CI, with a stand-in for the emulator and adb). The simulated phone on Mac instances: `scripts/phone-identity-check.py`.
