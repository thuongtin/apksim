# A Java Looper made after the thread's ALooper runs its callbacks

- PR: none yet, on thuongtin/apksim
- Why: on a device `Looper.prepare()` takes the native looper the thread already has, so fds added with `ALooper_addFd`
  before it are watched while `Looper.loop` runs. Here the two were apart and those callbacks never ran: a
  cross-platform UI engine's JavaScript thread took no task, and a large creator app's pages stayed at their loading mark.
- Behavior to keep:
  - The Java Looper backs the ALooper the thread has; a thread without one is as before, at the cost of one field read.
  - The watcher does not run or drop fds that were added without a callback.
- Touches:
  - Upstream files changed:
    - `native/alooper.c`: `looper_back`, `adopt`
    - `runtime/src/main/java/dev/apksim/NativeLoopers.java`: `made`
    - `scripts/relocate-libs.java`: `patchShadowPausedLooper`
    - `testapks/loader-fixture/loaderfixture.c` and its libraries, `LoaderFixture.kt`, `NativeLoaderTest.kt`
    - `scripts/choreographer-check.c`: the two JNI calls `alooper_init` makes now
    - `docs/internals/native.md`, `robolectric-overrides.md`
- Proof: `NativeLoaderTest.aJavaLooperMadeAfterTheNativeOneRunsItsFdCallbacks`
- On upstream sync: at a Robolectric upgrade the build fails if the shadow's constructor is no longer found.
- Depends on: none.
