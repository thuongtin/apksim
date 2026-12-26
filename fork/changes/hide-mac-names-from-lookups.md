# Name lookups no longer give an app the Mac's LAN address or search domain

- PR: #126
- Why: what #113 hid from the network APIs, name lookups still told. Native `gethostbyname`, `res_query` and
  `res_search` went to the Mac's resolver unchanged, and so did `getaddrinfo`, `android_res_nquery` and Java's
  `InetAddress` for the Mac's own names: an app that knew or guessed them got the Mac's LAN address, and from the native
  calls its search domain. `res_query` and `res_search` also asked a reverse name of the Mac's LAN address.
- Behavior to keep:
  - All of this is on a Mac, for an app's native code and its Java.
  - The Mac's host name and Bonjour name (bare, with the rest of the host name or a search domain, and in
    `_service._tcp.` names under those), `.local`, the link-local reverse zones and the reverse name of an address of the
    Mac's or the app's are "no such name": `EAI_NONAME`, `HOST_NOT_FOUND`, rcode 3. Nothing is asked of anybody.
  - In Java the host name itself is loopback, so that `InetAddress.getLocalHost()` works, asked in either order.
  - The Mac's resolver reads fullwidth letters as the plain ones and drops a soft hyphen or a zero width space, so such
    a spelling reached the Mac's own names: it is never handed a name outside ASCII.
    - A native lookup of one, written as it is or as `\DDD`, is "no such name". A device's `getaddrinfo` and
      `gethostbyname` answer nothing for it either (`res_hnok` in DnsResolver); its `res_query` calls would send it.
    - Java converts it with `IDN.toASCII` first, then applies the rule and looks up the result, so the JDK's
      `HttpURLConnection` reaches an internationalized domain as Android's (OkHttp) does. `InetAddress.getByName` answers
      for one too, which a device's does not: the JDK does not say who asks.
  - The Bonjour name is read at each lookup it could matter to, so renaming the Mac while an app runs is followed.
  - `res_query` and `res_search` call libsystem's `res_query`, not libresolv's `res_9_query` that `<resolv.h>` renames
    it to, which fails for `localhost` and passes over mDNSResponder's split DNS.
  - A name of one label is asked with a dot after it: no search domain of the Mac's is added.
  - `localhost`, loopback, names on the Internet, names in `/etc/hosts` and a `--network-host` or proxy property's target
    resolve as before. `--no-network` answers as it did; `res_query`, `gethostbyname` and `gethostbyaddr` follow it.
  - Looking up a name that is not the Mac's stays as fast: the rule calls neither `res_ninit` nor, for such a name,
    `SCDynamicStoreCopyLocalHostName`, each of which slows every later `getaddrinfo` of the process.
- Touches:
  - Upstream files changed:
    - `native/bionic_net.c`: the rule in `getaddrinfo`, `getnameinfo` and `android_res_n*`; `gethostbyname`,
      `gethostbyname2`, `gethostbyaddr`, `gethostent`, `res_query` and `res_search` are shims now
    - `scripts/native-census.tsv`, `native/native_census.h`: those six rows are `shim` on the Mac
    - `scripts/build-native.sh`: `bionic_names.c` and its frameworks
    - `apksim`: `-Dapksim.hideHostNames=true` for the JVM that runs an app
    - `runtime/src/main/java/dev/apksim/net/NetResolver.java`: Java's lookups follow the rule
    - `testapks/loader-fixture/dnsfallback.c`, `scripts/native-loader-check.sh`: the cases
    - `docs/network.md`, `docs/internals/network.md`, `docs/internals/native.md`, `website/pages/limitations.md`
  - New files of the fork:
    - `native/bionic_names.c`, `native/bionic_names.h`: the rule
    - `runtime/src/main/java/dev/apksim/net/HostNames.java`, `HostNamesCheck.java`
    - `testapks/loader-fixture/hostnames.c`
- Proof: on a Mac, after `scripts/build.sh`, `scripts/build-native.sh` and the test app's build:

  ```bash
  scripts/native-loader-check.sh
  scripts/check-no-network.sh
  scripts/check-device-net.sh
  ```
- On upstream sync: a new shim in `native/bionic_net.c` that hands a name or an address to the Mac's resolver asks
  `names_private` or `names_private_address` first. A census row that would bind a resolver function `host-same` needs a
  shim instead. Drop this change when upstream keeps the Mac's names from both and the proof passes.
- Depends on: `hide-host-network-and-webview-agent.md` (`ifaces_own`, `NetResolver`'s reverse lookups).
