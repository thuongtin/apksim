# A request property set to null is ignored, as on a phone

- PR: #185, on thuongtin/apksim
- Why: on the default engine `setRequestProperty("User-Agent", null)` sent two `User-Agent` headers, an empty one and the
  device's, and any other header set to null went as a line with no value.
- Behavior to keep: `setRequestProperty` and `addRequestProperty` with a null value change nothing on the JDK's and
  apksim's connections; a value set before stays; once connected they still throw `IllegalStateException`. A connection
  class of the app's own gets the call as the app made it.
- Touches:
  - Upstream files changed: `runtime/src/main/java/dev/apksim/net/Net.java`, `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`,
    `scripts/check-device-identity.py`, `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`,
    `docs/internals/network.md`
  - New files of the fork: `runtime/src/main/java/dev/apksim/net/HttpAgent.java` (of `web-and-http-device.md`, gained `platform`)
- Proof: after `scripts/build.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-device-identity.py --defaults-only
  ```
- On upstream sync: ART gets the same from upstream's `JdkHttp` (b5c5db619), where the check can then ask `kept` and
  `unset` of ART too.
- Depends on: `web-and-http-device.md`
