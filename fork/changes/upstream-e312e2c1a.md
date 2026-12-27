# Bring in upstream through e312e2c1a without losing the fork's JNI names and translator cases

- PR: #150 on thuongtin/apksim
- Why: upstream's 14 commits move the two JNI bridges' binding code into one header, where the fork had changed it, and
  add cases to the translator check, its fixtures and the CI image loader beside the fork's.
- Behavior to keep:
  - `nativeBind` reads the method's name and signature through `jni_orig` (HotSpot's form), on the Mac and Linux: the
    change is now in `native/jnibind.h`, which both bridges include.
  - The translator check still fails when a class's cache hash misses the class its constructor call is found on, and
    checks upstream's advice parameters, self loop and two-chunk `fill-array-data`.
  - `ci-load-image.sh --image` removes its temporary folder in the fork's subshell, with a trap of its own
    (checks-temp-files), inside upstream's new cleanup of the image container and the `testapp` download. Upstream's
    `trap` in the function is not taken.
  - `check-skins.sh`, new from upstream, runs its JVM through `java-check.sh`, so its temporary files go with it.
- Touches:
  - Upstream files changed:
    - `native/jnibind.h`: `Java_dev_apksim_ElfLoader_nativeBind`
    - `native/jnibridge.c`, `native/linux/jnibridge_linux.c`: the include of `jnibind.h`
    - `runtime/src/main/java/dev/apksim/dex/TranslatorCheck.java`: both sides' checks
    - `testapks/translator-fixture/build.sh`: both sides' fixtures
    - `scripts/ci-load-image.sh`: the fork's `classes` subshell in upstream's script
    - `scripts/check-skins.sh`: `java_check`
  - New files of the fork: none
- Proof:
  `python3 scripts/run-quick-checks.py -j 4`, `scripts/check-translator.sh`, `scripts/native-loader-check.sh`,
  `python3 scripts/ci-load-image-check.py`, `scripts/check-skins.sh`, `python3 scripts/check-temp-files.py`.
- On upstream sync: keep the `jni_orig` read in `jnibind.h`. Drop it from this list once upstream's header reads the
  names that way (jni-strings).
- Depends on: jni-strings, constructor-reads, inherited-constructor-call, checks-temp-files.
