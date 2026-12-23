# android.net.SSLCertificateSocketFactory makes sockets

- PR: #71, on thuongtin/apksim
- Why: every `createSocket` of the platform's old TLS socket factory ended in a ClassCastException, because it casts the JDK's
  socket to Conscrypt's class, and the app's trust and key managers were dropped. `SSLSessionCache.install` refused every
  context. A large social app's own HTTP client uses the factory: it said "Connection lost" and showed no screen after its splash.
- Behavior to keep: the factory's sockets use the app's managers and ALPN; one made for a host name has shaken hands, within
  the factory's timeout, and had the name checked when it is returned; `getInsecure`'s accepts every chain and name; a session cache
  is accepted by any context.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/SimRunner.java`: two rows of shadows
    - `testapks/composeapp/app/build.gradle.kts`: okhttp-tls in the instrumented tests, for a certificate made in the test
    - `docs/internals/robolectric-overrides.md`: how, and what is not done
    - `docs/api-levels.md`: the class in the table of shadows whose signatures differ
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/ShadowSimSSLCertificateSocketFactory.java`: the factory and the session cache
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/SslCertificateSocketFactoryTest.kt`: the tests
- Proof: `SslCertificateSocketFactoryTest` in the test app, against a TLS server of its own on the loopback:

  ```bash
  python3 scripts/instrument.py testapks/composeapp/app/build/outputs/apk/debug/app-debug.apk \
    testapks/composeapp/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    -e class dev.apksim.composeapp.SslCertificateSocketFactoryTest
  ```
- On upstream sync: when upstream brings Conscrypt or its own shadow of the factory, keep upstream's if the proof still
  passes. At a framework upgrade compare the factory's private fields with the shadow's `Fields`.
