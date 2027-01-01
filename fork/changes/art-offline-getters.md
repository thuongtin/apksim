# ART: HttpURLConnection's getters that declare no exception throw none for a request that cannot be made

- PR: #185, on thuongtin/apksim
- Why: offline, `getHeaderField`, `getContentType` and `getContentLength` threw `UnknownHostException`, which they do not
  declare, so an app that has no `catch` for it there crashed. Android answers null and -1.
- Behavior to keep: on ART `getHeaderField` (both), `getHeaderFieldKey`, `getHeaderFields`, `getHeaderFieldInt`,
  `getHeaderFieldDate`, `getContentType`, `getContentLength`, `getContentLengthLong` and `getErrorStream` answer a request
  that cannot be made with nothing. `getResponseCode`, `connect` and the streams still throw.
- Touches:
  - Upstream files changed: `art/src/dev/apksim/art/GuestNet.java`, `scripts/check-device-identity.py`,
    `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/DeviceProbe.kt`, `docs/internals/network.md`
  - New files of the fork: none
- Proof: after `scripts/build.sh`, `scripts/build-art.sh` and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`:

  ```bash
  python3 scripts/check-device-identity.py --defaults-only
  ```
- On upstream sync: upstream at b5c5db619 still throws from these; its `GuestNet.op` has the same block.
- Depends on: `web-and-http-device.md`
