# printf writes long numbers whole

- PR: #170 and #172, on thuongtin/apksim
- Why: a conversion of a number past 511 bytes was cut, and a precision of `INT_MAX` crashed with SIGBUS.
- Behavior to keep:
  - Every byte and the true length, narrow, wide and long double, as bionic; -1 with `ENOMEM` past `INT_MAX`. The short
    path is as fast as before.
  - `quad_print`'s text ends in a NUL, and `put_number` never searches past its length, so `%Lf`, `%Lg`, `%Le` and
    `%La` write nothing from the memory behind the text (#170 did: `sprintf` could crash or overwrite).
- Touches:
  - Upstream files changed:
    - `native/bionic.c`, `native/bionic_quad.c`, `native/elfloader.h`
    - `testapks/loader-fixture/libcfixture.c`, `testapks/composeapp/app/src/main/jniLibs/` (`libloaderfixture.so`)
    - `testapks/loader-fixture/longdouble.c`, `testapks/loader-fixture/dirtymalloc.c`, `scripts/native-loader-check.sh`
- Proof: `testapks/composeapp` `NativeLoaderTest#variadicFunctionsReadTheirArguments` through `scripts/instrument.py`, and
  "long double printf on memory that is not zero" in `scripts/native-loader-check.sh`.
- On upstream sync: drop this change when upstream passes the proof without it.
- Depends on: none.
