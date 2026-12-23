# android.net.SSLCertificateSocketFactory makes sockets

- PR: #71 and #83, on thuongtin/apksim
- Why: every `createSocket` of the platform's old TLS socket factory ended in a ClassCastException, because it casts the JDK's
  socket to Conscrypt's class, and the app's trust and key managers were dropped. `SSLSessionCache.install` refused every
  context. A large social app's own HTTP client uses the factory: it said "Connection lost" and showed no screen after its splash.
- Behavior to keep: the factory's sockets use the app's managers and ALPN; one made for a host name has shaken hands, within
  the factory's timeout, and had the name checked when it is returned; a handshake that fails closes the socket;
  `getInsecure`'s accepts every chain and name, except that `HttpsURLConnection` still checks the name; a session cache is
  accepted by any context. `startHandshake()` on any socket that has shaken hands does nothing, as Conscrypt's: the JDK's
  negotiated again, which a TLS 1.2 server may refuse, and that ended the connection. A server of another name is refused
  also when an app's factory has shaken hands by itself or returns its own socket class (`Net.startHandshake(socket, host,
  named)`), on every path: `HttpsURLConnection` direct and through a proxy, the network engine, `--network-unmatched fetch:`.
  What was refused through the app's proxy is not tried again without it. A host is accepted as Android does it also when the
  JDK makes no server name of it (a dot at its end, an IPv6 address, an underscore), and an international one by its ASCII form,
  which is also what the app's own factory is given.
- Not done: while the network engine carries a connection, an app's factory gets an international host as typed, a secure
  factory's socket for an address has the address checked as its name, and the ALPN, protocols and cipher suites the engine
  sets come after the factory's handshake. A call through a variable of the type SSLCertificateSocketFactory does not reach
  the engine. A second `startHandshake()` made by reflection or from native code still negotiates again. A host with an
  underscore is still refused ("Illegal given domain name") where the JDK's socket checks the name itself: on the network
  engine's own connection and `--network-unmatched fetch:`, unless an app's factory has shaken hands already, and after a
  redirect from another host. A redirect from another host to one with a dot at its end or to an IPv6 address fails in the
  JDK only when the socket is wrapped. Parameters set on the engine's own socket after its handshake do not check the name again.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: two rows of shadows
    - `testapks/composeapp/app/build.gradle.kts`: okhttp-tls in the instrumented tests, for a certificate made in the test
    - `docs/internals/robolectric-overrides.md`: how, and what is not done
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: `SSLSocket.startHandshake` in `NET_HOOKS`
    - `runtime/src/main/java/dev/apksim/net/Net.java`: `startHandshake`, `shaken`, the name check, a wrapped socket for the
      JDK's HTTPS client (loopback too), and no second connection
    - `runtime/src/main/java/dev/apksim/net/NetEngine.java`, `FakeTlsSocket.java`, `TapSslSocket.java`, `Tap.java`: they ask through it
    - `runtime/src/main/java/dev/apksim/net/TapCheck.java`, `scripts/check-net-tap.sh`: early handshakes, recording and fetching
    - `runtime/src/main/java/dev/apksim/net/H2TunnelCheck.java`: a certificate with its name, and what compares it
    - `docs/network.md`, `docs/internals/network.md`: the hook
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ShadowSimSSLCertificateSocketFactory.java`: the factory and the session cache
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/SslCertificateSocketFactoryTest.kt`: the tests
- Proof: `SslCertificateSocketFactoryTest` in the test app, against a TLS server of its own on the loopback:

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.SslCertificateSocketFactoryTest
  scripts/check-net-tap.sh
  ```
- On upstream sync: when upstream brings Conscrypt or its own shadow of the factory, keep upstream's if the proof still
  passes. At a framework upgrade compare the factory's private fields with the shadow's `Fields`.
