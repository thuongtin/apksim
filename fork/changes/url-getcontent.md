# URL.getContent goes the way URL.openStream does

- PR: #185, on thuongtin/apksim
- Why: on the default engine `URL.getContent` opened the address inside the library. It looked the host up itself, so a
  `--network-host` name ended in `ConnectException: Operation timed out`, and no condition, rule or recording reached it.
- Behavior to keep: both `URL.getContent` calls of an app go through `Net`, as `openConnection` and `openStream` do.
- Touches:
  - Upstream files changed: `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`,
    `runtime/src/main/java/dev/apksim/net/Net.java`, `scripts/check-device-identity.py`,
    `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`, `docs/internals/network.md`
  - New files of the fork: none
- Proof: after `scripts/build.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-device-identity.py --defaults-only
  ```
- Not done: an XML parser given an address (`DocumentBuilder.parse(String)`) still opens it inside the library.
- On upstream sync: if upstream rewrites `URL.getContent` itself, take upstream's and keep the check.
- Depends on: none
