# A manifest receiver is made when a broadcast reaches it

- PR: #17, on thuongtin/apksim
- Why: a device makes a new object of a `<receiver>` for each broadcast it gets. Robolectric made one of each before
  `Application.onCreate`, so an app with a receiver whose class cannot load here (its superclass is on some devices only)
  did not launch, and every receiver's constructor was part of the launch.
- Behavior to keep:
  - No manifest receiver's class is loaded before a broadcast for it arrives, and each broadcast gets an object of its own.
  - Explicit broadcasts, ordered results, `abortBroadcast()`, `goAsync()` and broadcasts from another app still reach it.
  - A receiver that cannot be made ends the app when its broadcast arrives, not at launch.
  - Broadcasts for registered receivers only, and CONNECTIVITY_ACTION since Android 7, do not reach the manifest's.
- Touches:
  - Upstream files changed:
    - `scripts/relocate-libs.java`: `patchAndroidTestEnvironment` and the new `patchShadowInstrumentation`
    - `runtime/src/main/java/dev/apksim/RemoteBroadcasts.java`: asks for the class a receiver stands for
    - `runtime/src/main/java/dev/apksim/ShadowSimBroadcastReceiver.java`: the same, where upstream keeps an explicit
      broadcast to its component
    - `testapks/composeapp/app/src/main/AndroidManifest.xml`: the test's two receivers
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ComposeAppComponentFactory.kt`: notes the receivers it is asked for
    - `docs/internals/instrumentation-tests.md`: the entry about it
    - `docs/internals/launch.md`: no longer listed as not done
    - `docs/internals/open-work.md`: no longer listed as left
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ManifestReceivers.java`: the stand-in
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/ManifestReceivers.kt`: the test's receivers
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/ManifestReceiverTest.kt`: the test
- Proof: after `scripts/build.sh` and building the test app:

  ```bash
  ./apksim --headless --instrument testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.ManifestReceiverTest testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: drop this change when upstream passes the proof without it (the test and its receivers stay).
  e325e7cb's "An explicit broadcast reaches only its component" compared the receiver's own class, so every explicit
  broadcast skipped the manifest's stand-in; it now asks `ManifestReceivers.className`.
- Depends on: none (stacked on #13 only because #23 needs both).
  The sync to 7f473e098 adds the same lookup in `AppProcesses.receive` for a broadcast from another process.
  `scripts/app-processes-check.sh` exercises an explicit broadcast and a PendingIntent across that boundary.
  The sync to 2fc0d4ede applies it in upstream's new branch there too, which hands another app's (`--peer`) broadcast
  to the other processes.
