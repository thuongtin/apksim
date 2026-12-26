# --no-network leaves an app loopback and nothing else

- PR: #3
- Why: under `--no-network` names were still looked up on the real network (a lookup alone carries data out), the
  sandbox's `localhost` also matched the Mac's own addresses on a network, and a UDP datagram whose address names
  another family than its socket's got past the sandbox's rule and left the Mac.
- Behavior to keep:
  - All of this is on macOS, the only place the option works, and in the sandbox: `--no-sandbox` turns it off too.
  - The app reaches loopback over TCP and UDP, IPv4 and IPv6, and Unix sockets, except the resolver's.
  - TCP and UDP to the Mac's own network addresses are refused with `EPERM`, whichever of `connect`, `connectx`,
    `sendto` and `sendmsg` asks, and so is a datagram with a mislabelled address.
  - No name reaches the Mac's resolver: a lookup fails with `UnknownHostException`. `localhost`, `--network-host` and
    replay still work.
  - `libandroid`'s `android_res_nquery` and `android_res_nsend` answer `-ENETUNREACH`, so that a resolver on loopback
    forwards nothing.
  - A program the app starts (`curl`, `nc`) has no network, not loopback either, except the ports that the owner of a
    beam agent opened (`apksim beam config allow-loopback`); an APK from a URL on loopback is downloaded by the JVM.
  - `InetAddress.getLocalHost()` is loopback.
  - Without `libloopback.dylib` the launch stops with status 2 and says why.
  - Upstream's WebKit (`-Dapksim.webview=webkit`, or an `--instrument` run) is not started there: the sandbox holds its
    `nsurlsessiond` lookup too, so it cannot run, and the view says why. With `--no-sandbox` beside it, it does.
  - All of that for a cold launch, a standby, a standby that a running instance starts, and a `java` that is a link. A
    beamed instance is held as much, and gets no loopback from this.
- Touches:
  - Upstream files changed:
    - `apksim`: the `NO_NET` rules of the sandbox profile (`RJAVA`, `network-outbound`), the resolver's rules after
      beam's, and the block that preloads `libloopback.dylib` and sets `apksim.noCurl` and `apksim.loopbackOnly`
    - `native/loopback.c`: `outside`, `loopback_connectx`, `loopback_sendto`, `loopback_sendmsg`, the first line of
      `loopback_connect`, and `interposers`, `apksim_loopback_only`
    - `native/bionic_net.c`: `dns_closed`, which reads it
    - `testapks/loader-fixture/dnsfallback.c`, `scripts/native-loader-check.sh`: the loopback-only run
    - `runtime/src/main/java/dev/apksim/net/NetResolver.java`: `LOOPBACK_ONLY`, `lookup`, `ownAddress`
    - `scripts/build-native.sh`: the comment on `libloopback`
    - `scripts/run-quick-checks.py`: the check's line
    - `.github/workflows/startup-gate.yml`: the "No network" step of the Mac job
    - `.github/workflows/release.yml`: the same step
    - `docs/internals/network.md`: "What `--no-network` holds"
    - `docs/internals/instrumentation-tests.md`: `--no-network`
    - `docs/internals/scripts-docs-ci.md`: the check's description
    - `docs/network.md`: `--no-network`
    - `docs/bug-to-pr.md`: `--no-network`
    - `website/docs/devices-and-launch-options.md`: `--no-network`
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/net/OwnNameCheck.java`
    - `scripts/check-no-network.sh`
    - `scripts/no-network-probe.c`
- Proof: on a Mac (elsewhere the first is skipped and says so), after `scripts/build.sh`, `scripts/build-native.sh`
  and `(cd testapks/composeapp && ./gradlew :app:assembleDebug)`; the first must not say `skip java`:

  ```bash
  scripts/native-loader-check.sh
  scripts/check-no-network.sh
  scripts/check-sandbox-writes.sh
  python3 scripts/beam-check.py --only loopback testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk
  ```
- On upstream sync: later sandbox rules win, so the resolver's rules stay after beam's, and a rule upstream adds must
  not allow `network-outbound` again after them. Keep `(deny network-outbound)` whole, not `(remote ip)` alone. A call
  that upstream interposes in `loopback.c` is added to the table beside these. A new way out gets a line in the list in
  `check-no-network.sh`. Drop this change when upstream closes the same ways out and the proof still passes.
- Depends on: none
