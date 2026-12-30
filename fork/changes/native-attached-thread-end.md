# A native thread the app attached ends as on Android

- PR: #173 on thuongtin/apksim
- Why: a library attaches its thread and detaches it in a pthread key's destructor, as Android's guide to JNI has it. On
  macOS that destructor ran after HotSpot's thread-local storage was gone: the detach did nothing, so a Java thread stayed
  for each native one, and a destructor that made a Java object could end the process.
- Behavior to keep:
  - The destructors of the app's keys run while the thread is still Java's, with or without an NDK call, whether the
    app attached it before or after it set the key, once or many times, or only in the destructor.
  - Each value is destroyed once, in at most four rounds.
  - The app's `JavaVM` is HotSpot's own, untouched. A thread the app attached is not detached for it.
- Touches:
  - Upstream files changed: `native/bionic.c` (`s_setspecific`), `native/jnigraphics.c` (a comment),
    `scripts/native-loader-check.sh`, `docs/internals/native.md`
- Choice: registered at the first `pthread_setspecific` of a key with a destructor, not by wrapping `AttachCurrentThread`:
  the app can get the `JavaVM` in many ways, compare it and swap it, and a wrapped table would have to follow each. All of
  the app's destructors now come before the host's own, so its looper, signals and GL context are still there for them. A
  thread the app forgets to detach stays a Java thread, as before, where ART aborts the app. Linux has no such trouble and
  is unchanged.
- Proof: `NdkThreadsTest`, whose new cases failed or crashed before; `scripts/native-loader-check.sh` runs it translated too.
- On upstream sync: if upstream wraps the `JavaVM` or runs the destructors of `thread_local` objects on a Mac, settle the
  order again: on Android those come before the keys' destructors.
- Depends on: native-thread-detach.md.
