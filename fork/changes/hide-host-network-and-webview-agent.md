# An app sees a phone's network and an Android WebView's User-Agent, not the Mac's

- PR: #113
- Why: `LinkProperties`, `WifiInfo`, `DhcpInfo` and `NetworkInterface` gave an app the Mac's `en1`, `utun` and `bridge100`
  interfaces, its LAN address, router and name server, and `InetAddress.getLocalHost()` the Mac's name. The Wi-Fi was the
  emulator's `AndroidWifi`. A WebView's User-Agent said `Macintosh` and `HeadlessChrome` with a version that was not
  the announced WebView package's.
- Behavior to keep:
  - On a Mac an app sees `lo`, `wlan0`, `rmnet_data0` while mobile data is on, and a `tunN` for each VPN of the Mac:
    in `NetworkInterface`, ConnectivityManager, WifiManager, `getifaddrs`, `if_nameindex`, the interface `ioctl`s and
    the netlink dump, all the same (libwebrtc drops an interface that ConnectivityManager does not name).
  - Its addresses, router, name server, SSID and BSSID are made up from the data slot's seed, and stay for a slot. No interface name,
    address or name of the Mac's is in them. The BSSID is locally administered and does not start with `02:`.
  - Its sockets work with those addresses, in Java and native code: bound, connected and sent to, they use the Mac's
    interface behind them, and are reported at the virtual address. So do sockets of a platform `SocketFactory` or `ServerSocketFactory` and URLs; a factory of the app's own is handed the
    virtual address. A question to the virtual name server is answered by the Mac's, a resolver on loopback or an IPv6 one too, and the answer comes from the virtual one.
    Wi-Fi and mobile data name the same virtual server: two could not be told apart in an answer.
    Real addresses of the LAN stay reachable: the made-up subnet is one the Mac is not on.
  - A packet the app sent or received holds the virtual address, not the Mac's, and can be sent again. A `DatagramSocket`
    subclass of the app's that inherits `send` reaches the same addresses. A link-local address works
    written out with its interface, `fe80::...%wlan0`, in `getByName`, `InetSocketAddress`, a socket's host, a URL and `getaddrinfo`.
  - The text of a socket, a server socket and a `SocketChannel`, and the message of a connection that failed under `network offline`,
    `network latency` or a change of either, name the virtual address.
  - `getLocalHost()` is `localhost/127.0.0.1`, and a reverse lookup of an address of the Mac's or the app's gives no name.
  - `libandroid`'s `android_res_n*` answer "no such name", asking nobody, for `.local`, the link-local reverse zones and
    the reverse name of an address of the Mac's or the app's.
  - MAC addresses are null, or `02:00:00:00:00:00` for a target below 30. SSID and BSSID need the location permission.
  - The interfaces go and come with `network offline`, `network wifi` and `network cellular`, for native code too.
  - On Linux the app sees the container's interfaces, each once, as its native code asks the kernel. The access point and `getLocalHost()` are made up there too.
  - `WebSettings.getDefaultUserAgent()`, a new WebView's settings, the header and `navigator.userAgent` say
    `Mozilla/5.0 (Linux; Android VERSION; MODEL Build/ID; wv) ... Version/4.0 Chrome/N Mobile Safari/537.36` in both
    engines, N being the announced WebView package's version. The client hints agree. An app's own string is sent as it is.
  - The instance's browser window keeps its engine's own User-Agent.
- Touches:
  - Upstream files changed:
    - `runtime/src/main/java/dev/apksim/HostNetworks.java`: the networks are of `VirtualNetwork`'s links
    - `runtime/src/main/java/dev/apksim/NetConnectivity.java`: `VirtualNetwork.reset` and `changed`
    - `runtime/src/main/java/dev/apksim/SimWifi.java`: the access point and the lease
    - `runtime/src/main/java/dev/apksim/ElfLoader.java`, `native/jnibridge.c`: `nativeSetInterfaces`
    - `runtime/src/main/java/dev/apksim/dex/MethodTranslator.java`: the lines that call `DeviceNetCalls.write` and `beforeText`
    - `runtime/src/main/java/dev/apksim/net/Net.java`: `connect`, `createSocket` and `openConnection` take the app's own address, and errors name it
    - `runtime/src/main/java/dev/apksim/net/NetEngine.java`: so does the engine
    - `scripts/run-quick-checks.py`: the device network check
    - `runtime/src/main/java/dev/apksim/net/NetResolver.java`: no reverse lookup of an own address
    - `native/bionic_net.c`: `getifaddrs`, netlink and the interface `ioctl`s moved to `bionic_ifaces.c`; the socket calls convert addresses, and `names_private` (`bionic_names.c`) answers the names above
    - `testapks/loader-fixture/dnsfallback.c`, `scripts/native-loader-check.sh`: the cases for them
    - `scripts/build-native.sh`: `bionic_ifaces.c`
    - `scripts/native-census.tsv`, `native/native_census.h`: the `if_*` rows
    - `scripts/native-loader-check.sh`: `DeviceNetTest`
    - `scripts/ci-changes.sh`: the files that check needs
    - `runtime/src/main/java/dev/apksim/webview/SimWebView.java`, `runtime/src/main/java/dev/apksim/webview/WebViewShadows.java`: the User-Agent of `WebViewAgent`
    - `testapks/loader-fixture/build.sh`: `netfixture.c`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/SystemSourcesTest.kt`: the access point
    - `docs/network.md`, `docs/internals/network.md`, `docs/internals/media.md`, `docs/internals/native.md`: the virtual network
    - `docs/internals/translator-and-caches.md`, `docs/internals/instrumentation-tests.md`, `docs/internals/webview.md`: the calls, the fixture and the User-Agent
    - `website/pages/limitations.md`: what a page sees
  - New files of the fork:
    - `runtime/src/main/java/dev/apksim/VirtualNetwork.java`
    - `runtime/src/main/java/dev/apksim/DeviceNet.java`
    - `runtime/src/main/java/dev/apksim/dex/DeviceNetCalls.java`
    - `runtime/src/main/java/dev/apksim/DeviceNetCheck.java`
    - `scripts/check-device-net.sh`
    - `runtime/src/main/java/dev/apksim/webview/WebViewAgent.java`
    - `native/bionic_ifaces.c`
    - `native/bionic_ifaces.h`
    - `testapks/loader-fixture/netfixture.c`
    - `testapks/composeapp/app/src/main/kotlin/dev/apksim/composeapp/NetFixture.kt`
    - `testapks/composeapp/app/src/main/jniLibs/arm64-v8a/libnetfixture.so`
    - `testapks/composeapp/app/src/main/jniLibs/x86_64/libnetfixture.so`
    - `testapks/composeapp/app/src/androidTest/kotlin/dev/apksim/composeapp/DeviceNetTest.kt`
- Proof: on a Mac, after `scripts/build.sh`, `scripts/build-native.sh`, the test app's build and `./apksim browser install webview`:

  ```bash
  scripts/native-loader-check.sh
  scripts/check-device-net.sh
  scripts/webview-engine-check.sh
  scripts/instrument.py APP.apk TEST.apk -e class dev.apksim.composeapp.DeviceNetTest,dev.apksim.composeapp.SystemSourcesTest,dev.apksim.composeapp.NetworkDetailsTest
  ```
- On upstream sync: when upstream changes `HostNetworks`, keep that it names `VirtualNetwork`'s links. A new socket or
  interface call in `native/bionic_net.c` needs its addresses converted, and a new `java.net` API that takes or returns an own
  address needs its row in `DeviceNetCalls`. Drop this change when upstream hides the host's network in Java and native code and
  the proof passes.
- Depends on: `simulated-phone-identity.md` (`PhoneProfile.seed`) and `webview-engine.md`, whose files it changes further:
  `runtime/src/main/java/dev/apksim/web/WebPage.java`, `WebPageSettings.java` and `WebProvider.java`, `testapks/webview-fixture/Main.java` and
  `scripts/webview-engine-check.py`.
