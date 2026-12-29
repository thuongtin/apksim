# An app's other processes (`dev.apksim.AppProcesses`, issue 877)

With `--processes declared`, each process an app's manifest names with `android:process` is an apksim instance of its own:
headless, with no activity, started the first time something calls into it. Off by default: then each hook is one check
of a flag of `AppProcesses`, and it starts no thread, process or connection. The class and the `PendingIntent` shadow are still loaded.

**How a process starts.** The launch's instance is the app's default process. `AppProcesses.start` runs the launcher again
with `--process FILE`, the options that say what the device is (`SHARED`; a new option of that kind goes there) and the
APK it runs itself. Saved options and the default device profile are left out (`--no-defaults`): a saved `--fresh` would
empty the data under the running app, and what they say of the device is in `SHARED` already. FILE, in its scratch
folder and deleted once read, holds the process's name, the data slot, the clock's offset, the app's uid, its splits, the permissions it holds and the
default process's binder endpoint, whose key must not be on a command line. The fork passes the phone options and
browser proxy in the same file, not the environment (a standby's is its own). What `--env` (or `APKSIM_PASS_ENV`, or
beam's `config env`) passed is every process's (the fork's): `AppProcesses.start` sets each as `APKSIM_APP_ENV_NAME` in
the child's environment, never on a command line, the child's launcher lets that prefix through, and `OsEnv` gives the app
`NAME`. Such a child is always launched cold, as `-Dapksim.env.given` is not among the switches a standby takes (a
standby's environment is fixed when it boots, so it must stay that way). Nothing else of the computer's is added. The child still starts with
`--no-network` when the parent does, independently of the proxy. On a Mac the launch is taken by a standby when
there is one. Its output is printed with the process's name in front (`[:remote] ...`).

**What differs in it.** `Storage.dataDir` answers the default process's slot without taking its lock, and `SlotDevice` reads
the slot's settings but never writes them, the cookies or Health Connect's records. It uses the default
process's published Android ID even if the settings file differs. It skips app data seeds and does not
publish the identity or boot checkpoint, including the direct checkpoint from the host loop. The same ownership check
in `Health.changed` keeps a child's stale copy out of the asynchronous writer, which runs without a slot flush. `SimKeyStore` reads the keys again
when another process has saved some, and changes them under a file lock. The uid and the process name are set in `ShadowSimProcess.starting`, before any
code of the app's, and `ShadowSimActivityThread` supplies that name before `mBoundApplication` exists and corrects
`mBoundApplication.processName` before `AppComponentFactory` and `Application`'s constructor run (`ShadowSimActivityManager`
does the same for the initial `getRunningAppProcesses` entry), so `Application.getProcessName()`,
`ActivityThread.currentProcessName()`, `ActivityThread.getProcessName()`, `Process.myProcessName()` and
`getRunningAppProcesses()` all report the process's name before `attachBaseContext`. `AppInfo` lists only the manifest receivers of this process, and `InstallState.installProviders` makes only
its providers, after the others' are registered as remote: one's onCreate may ask for another process's. Once they are up, before `Application.onCreate`, it calls the default process (`ready`), as a device
publishes providers then: a service asked for waits for the main thread, and so for onCreate. When the default process ends,
so does it.

**Slot ownership in the fork.** The early locale lookup and `AppDataSlot` use the parent's directory even for a
named slot. The child passes that slot to `Storage.inheritSlot` before locale selection, so the slot code need
not load Android binder classes on the plain JVM of `scripts/check-slot-lock.sh`. Only the parent locks or wipes it. Its slot name seeds the serial, ANDROID_ID and phone profile.
The parent's permission snapshot applies before attach, including changes made since launch; live changes still
travel over the binder. The process fixture compares the Android ID, model, SIM state and camera permission seen
at attach and checks the live grant and revoke separately. Repeated `--peer` paths travel in the same private
file, before `InstallState` registers the packages. Each process checks that both queried peers are visible in
`Application.onCreate`; the script also checks the count so two empty lists cannot pass.

**Calls.** Each process hands out one binder (`Node`, over `RemoteBinders`): bind, start and stop a service, a provider's
binder, a broadcast. Each refuses a caller whose uid is not the app's: another app (`--peer`) shares the connection. The default process also keeps the list of processes, routes broadcasts and starts activities.
Processes then call each other directly.

- Services: `away` finds the ones another process runs, in `ShadowSimContextImpl`'s start, stop, bind and unbind. The
  service's process binds it as any service (`BoundServices`) and calls the client's `Bound` back. A process that ends
  gives onServiceDisconnected, and a binding with BIND_AUTO_CREATE starts it again after a second, as ActiveServices does,
  unless it ended four times within a minute. One without the flag starts nothing: it is made when the process comes up
  (`bindIfWaiting`), and ended with onBindingDied when the service is destroyed under it. The bindings of one connection
  share what it was last given (`Bound.active`), so a second one calls nothing back. stopService goes the way of the starts before it, and waits for its answer.
- Providers: `RemoteProviders.Remote`, as for another app's, without the checks between apps. A provider with
  `android:multiprocess="true"` is made in each process that asks for it.
- Broadcasts: to every running process, and to a manifest receiver's, which is started for an explicit broadcast (for any,
  below target 26; for any of `am broadcast`'s and `--broadcast`'s, which stand for the system). An implicit one with an
  action under `android.` stays in the process that sends it, as each instance sends its own. `ShadowSimPendingIntent`
  routes a broadcast PendingIntent (alarms, a notification's buttons), which Robolectric gives to this process alone.
  Match a receiver by its manifest class name, not the class of its lazy wrapper (`ManifestReceivers.className`).
  Another app's (`system broadcast`) comes to the default process, which hands it to the others' exported manifest receivers (`fromPeer`).
- Notifications and channels are the app's, whichever process makes them (`ProcessNotifications`): a change goes to the default
  process, which shows them, and from there to the others; a process that starts is given those there are before `Application.onCreate`.
  When two change the same one at once, the default process's order counts: a process keeps its own change until that is acknowledged: as it attaches, for one the default process had by then. The foreground
  services' notifications of a process that ends go with it.
  A change that arrives before its process has attached (posted from a provider's `onCreate`) is acknowledged in the
  reply to the attach, ahead of what there is: without that the process ignored every later change of that
  notification. What was removed meanwhile (a cancel, a deleted channel or group) is replayed there too, as what there
  is cannot say it. `app-processes-check.sh` has both cases.
- The device (`ProcessDevice`): a control command or `settings put` that changes it in the default process is given to each other
  one, with a `toggle` resolved, and done there as a control command. A process that starts later gets the last of each kind: in
  the file it starts from for settings and where a launch option says the same (they win over the launch's own), else as commands once it is
  attached. A new command that changes the device goes in `forOthers`.
- `ContentResolver.notifyChange` reaches the observers in every process (`ShadowSimContentResolver`), through the default one.
  Not for `content://settings`: each process keeps settings of its own and tells its observers itself.
- Jobs: the process that schedules one keeps it, and when it is due it runs in the process its service declares, started for it
  (`BackgroundWork.run`, `AppProcesses.runJob`), which is told the job's namespace too, as a JobInfo does not carry it. One whose process ends first, or that throws as it starts there, runs again after its backoff. A `jobFinished` called in onStartJob counts there as in the default process (control-commands.md "Background work"). `jobs`, `services` and
  `alarms` answer for every running process, each other one's after its name (`[:remote] 77: ...`), and `jobs run ID` finds the job. A service that answers with a `JobServiceEngine` runs there too (the fork's, fork/changes/job-service-engine.md). One exception: a job with work enqueued by `JobScheduler.enqueue` runs in the process that enqueued it, which holds the work (`ShadowSimJobScheduler.hasWork`).
- A PendingIntent in a Parcel takes its intents, kind, code and flags along, and the process that reads it makes it again
  (`ShadowSimPendingIntent`). Robolectric writes only its number in a list of the writing process's. A mark comes first, so
  that an app without the option (`--peer`) skips what it does not use and gets null, and one with it knows a PendingIntent that has none, which is null to it: its number is of another process's list.
- What a process asked of the others before it ends itself goes out first (`sendPending`).
- `Process.killProcess` of another of the app's processes, `getRunningAppProcesses` (preserving each peer's reported
  importance and process state: the default process's current `Host.processState()` — republished when the default
  process hides, locks, resumes or empties/populates its activity stack — and `PROCESS_STATE_SERVICE` /
  `IMPORTANCE_SERVICE` for declared child processes, matching `getMyMemoryState` in each), and permissions granted or
  revoked while it runs (`Permissions`).

**Checked.** `scripts/app-processes-check.sh` (ci-smoke's device leg) with `testapks/process-fixture`: what a device
guarantees across processes, with a third process of a full name, early process-name checks in `Application`'s static
initializer, constructor and `attachBaseContext`, sibling importances in `getRunningAppProcesses` / `getMyMemoryState`
(including `home`, child reattach while behind home, `resume`, `lock` and `unlock` transitions),
a kill, the device changed while they run and before one starts, and no process left behind.
The fixture requests `ACCESS_NETWORK_STATE` for the call to `getActiveNetworkInfo()` in
`App.device` at startup. `scripts/art-check.py` also checks its first frame offline in the
single-process interpreter, where an undeclared permission fails at that call.
Not covered there: the limit of four ends within
a minute, cookies, Health Connect and `--network replay`. In the same leg, `scripts/vpn-live-check.sh` checks
that `SHARED` carries `apksim.vpn=false` to the `vpn-fixture` app's `:vpn` service. Without it the child starts a real
tunnel even when the launch disabled VPN support.

**Cost.** With the option off, 12 interleaved cold launches of the test app on Linux took as long as main's in the same
259 MB, and on a Mac mini M4 warm launches took 256 ms as main's did. Its cold launches took about 5 ms more of 675 (48
interleaved rounds, 95% interval 1 to 10 ms). Another process is a JVM: 400 to 490 ms to start on that Mac, about 70 ms
from a standby; 1 s and 190 MB resident in a 4-core x86-64 Linux container without a startup cache. The pages it shares
with the first are counted in both.

**Not done.**
- An activity declared in another process runs in the default one, and so does any that a service there starts. Its screen
  would have to come from that process, as `apksim os` shows an app's.
- Alarms and jobs belong to the process that makes them: they end with it, another process's JobScheduler does not list or
  cancel them, and two processes that schedule the same id have a job each. Cancelling a PendingIntent, or
  changing its extras, does not reach the copies other processes were given, and an old copy sent back brings the old extras.
- A notification detached from its foreground service (`STOP_FOREGROUND_DETACH`) still goes when the service's process ends. One
  over 8 MB as a Parcel stays in its process, with a line in the log.
- Changes to the device that do not go through the default process's commands: another display (`device`, `size`, `rotate`,
  `fold`), `mic`, `watch`, `ble`, `health`, network rules, `screenreader`, `memory`, a setting or radio the app itself
  changes (`Settings.System.putInt`, `BluetoothAdapter.disable()`).
- `Application.onConfigurationChanged` and a service's: apksim calls neither in any process, only the activities'. The
  resources have the new configuration. The launch's theme, locale and font scale come after `Application.onCreate`, also in
  the default process.
- Ordered broadcasts (they arrive as plain ones).
- A provider of another process that is asked for in `attachBaseContext`, before any is registered, is made in the asking one.
- Cookies and Health Connect records a process other than the default one writes are lost when it ends.
  `scripts/health-store-check.py` gives only the fixture's children a control port through a temporary launcher.
  A stale child changes its snapshot after the parent has saved a second weight. The file must stay byte-identical
  both while the child runs and after quit.
- `--network replay` works in each, but answers repeated requests in order per process. `--network record` and
  `--network-unmatched fetch:` are refused, as each would write the file.
- The data folder's path differs between the processes (each has a link to the slot in its own scratch folder). Either
  path opens the same files.
- `isolatedProcess` runs in the declared process, not isolated. Control commands and `logcat` over adb are the default
  process's.
- A `--plugin`'s service is found from the default process only.
- Another app's broadcast to a receiver that another process registered while it runs, and the URI grants of one: they stay in the
  default process. The others know no other app, so such a receiver cannot answer it.
- Test runs (`--instrument`), beamed instances, `apksim os` (it starts its apps with `--processes one`) and `--record*` options.
