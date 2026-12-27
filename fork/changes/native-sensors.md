# ASensor*: native code has the app's sensors

- PR: #145 on thuongtin/apksim
- Why: every `ASensor*` function was a stub, `ASensorManager_getInstance` NULL. A video app's effects library, which follows the
  phone's tilt, got no sensor.
- Behavior to keep:
  - Native code sees the sensors, values and permissions Java's `SensorManager` gives, `sensor` command included.
  - Events reach the queue's `ALooper` by ident or callback, at the rate asked for, timed on `CLOCK_BOOTTIME`; none after disabling.
- Not done: direct channels, batches, additional info, dynamic sensors.
- Touches:
  - Upstream files changed: `native/bionic.c`, `native/linux/bionic_linux.c` (`bionic_lookup`), `native/jnigraphics.c`
    (the call of `sensors_init`), `native/elfloader.h`,
    `runtime/src/main/java/dev/apksim/Sensors.java` (`registered`),
    `scripts/build-native.sh`, `docker/Dockerfile`,
    `scripts/ci-changes.sh`, `native-census.tsv`, `native-loader-check.sh`, `docs/internals/native.md`,
    `testapks/loader-fixture/build.sh`,
    `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/SensorsTest.kt`
  - New files of the fork: `native/sensors.c`, `native/javathread.h` (shared with OpenSL ES), `runtime/src/main/java/dev/apksim/NativeSensors.java`,
    `testapks/loader-fixture/sensorfixture.c`,
    `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/SensorFixture.kt`,
    `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libsensorfixture.so`
- Proof: `SensorsTest#nativeCodeHasTheSensors`.
- On upstream sync: if upstream gets an `ASensor*` of its own, take it when that test passes with it.
- Depends on: nothing.
