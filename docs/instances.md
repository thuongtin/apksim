# Saved instances: `apksim instance`

An instance is an app with a device, an identity and data of its own, under an id that stays the same. It is opened,
closed and opened again as the same phone. Several of one APK run at once without sharing anything.

On a Mac, a checkout can also build a window for these commands: `manager/scripts/build-app.sh` prints the path of the app.

```bash
apksim instance create app.apk --device galaxy-a56 --name "Test A"    # prints the id: i3f09c1d2ab
apksim instance start i3f09c1d2ab        # its window opens; --headless for none
apksim instance list
apksim instance stop i3f09c1d2ab         # asks the app to quit and waits (--wait SEC, 15)
apksim instance delete i3f09c1d2ab --yes # the instance and the app's data, for good
```

The app is an APK, or one delivered as [splits](internals/translator-and-caches.md#split-apks): an `.xapk`, `.apks` or
`.apkm` file or a folder of APKs. Without `--name` an instance gets the app's own label and the end of its id.

`create` also takes `--locale`, `--timezone`, `--category`, `--tag` (again for each) and `--note`. `set ID` changes the
name, category, tags (`--no-tags` clears them), note and [adb](#adb-and-the-android-cli) (`--adb on|off`). `start`, `stop` and `delete` take several ids. Every command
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

## The window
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

## What is kept
`instances/ID/` in the state folder (`work/` in a checkout, `~/Library/Application Support/apksim` for a release), which
only you can read:

- `instance.json`: `id`, `name`, `app` (`package` and the `apk`'s path), `device`, `identity`, `slot`, `proxy`,
  `category`, `tags`, `note`, `created`, `schema` (1); and `adb`, only when it is `false`.
- `adb`: the emulator place it asks for ([above](#adb-and-the-android-cli)).
- `log` and `log.1`: what the last launch and the one before it printed. `exit`: the last launch's status
  ([exit statuses](exit-statuses.md)).

**Identity.** The serial number and `ANDROID_ID` are drawn at random when the instance is created and are never
changed; `create` does not accept them. `--locale` and `--timezone` are given as well when they were set.

**Data.** The app's data is in the [data slot](internals/storage-and-device.md) named after the id
(`cache/data/PACKAGE/ID`). The launch takes that slot or ends (`--data-slot`), so it never runs on another instance's data.

**The APK** is not copied: a launch uses the file at the path as it is then. A newer build is
fine; a file that became another app (another package) is refused. A set of splits is given to the launch as it is, neither
merged nor signed again; its package, label and icon are the base APK's.

On a Mac an app cannot write `instances/`: a launch's sandbox refuses it (there is none on Linux, or with
`--no-sandbox`). An app that a website opened (`apksim beam`) cannot read it either.

An instance is opened with these options alone. Saved defaults (`apksim config`), a default device profile
(`~/.config/apksim/device.json`) and `APKSIM_` variables of the shell do not apply to it.

## Stop and delete touch one instance
- The process to stop is the one that holds the instance's data slot, as the kernel says it, not a number kept in a
  file. It is asked to quit only after its control port has answered with that process id and that slot. `stop --force`
  ends the process after the wait, when it still holds the slot and is apksim's. A launch whose app has not started yet is
  ended by its process group, when that process still is this instance's launch.
- `delete` refuses an open instance. It removes the slot, what the slot keeps of the device (`ID.device`), the cookies
  of [its own browser](internals/browser.md) (`browser/PACKAGE/ID`) and the instance's folder, and follows no link.
- An id is `i` and ten hexadecimal digits: nothing else is made into a path. An `instance.json` that says something
  impossible (another instance's slot, a path for a package) makes the instance `broken`: it is listed with the reason,
  and nothing is done with it.

## A proxy is kept but not used yet
A description given to `create --json` can hold a `proxy` (`scheme` `socks5` or `http`, `host`, `port`, and `secret`,
the name of a Keychain item as `keychain:NAME`; a password is refused). apksim has no `--proxy` yet, so `start`
**refuses** such an instance: it would use the Mac's own connection. (`apksim --data-slot ID app.apk`, typed by hand, is
an ordinary launch: it knows nothing of `instance.json`.)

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

`inspect APK... --json` says what is in APKs or sets without creating anything: `[{"apk", "package", "label", "icon",
"error"}]`, in the order given. `icon` is `{"type", "data"}` (a media type such as `image/png` or `image/svg+xml`, and
base64) or null; an APK that cannot be read has only `apk` and `error`, and the status is then 1.

`start`, `stop` and `delete` answer `[{"id", "ok", "error"}]`.

`events` prints one JSON object a line until its reader goes away: first `snapshot` (`instances`, all of them), then
`changed` (`instance`), `deleted` (`id`) and a `tick` when 10 s passed without another. With `--stats SEC` also `stats`:
the `memoryMB` and `cpuMs` (CPU time so far) of those running. Each has `at`, in milliseconds. Nothing keeps running
for it: the state is read twice a second from the files and the kernel, so a program that is closed and opened again
sees the instances that kept running.

Checked by `scripts/instance-check.py` (CI, with a stand-in for the launcher, its catalogue too; `--real APK` on a Mac opens five devices)
and, in the Linux image, by one instance in `scripts/ci-smoke.sh`'s app leg.
