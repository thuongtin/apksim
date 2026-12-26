package dev.apksim.net;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Name lookups for the whole JVM (META-INF/services), so the JDK's own HttpURLConnection and every library see the
 * network as Net has it: offline, a lookup fails as on a device in airplane mode; replaying, a recorded host needs no
 * DNS (it gets a placeholder address in 198.18.0.0/15, the benchmarking range, which Net.connect maps back); a host
 * --network-host sends elsewhere resolves the same way. This Mac's own names are not the app's
 * to look up (HostNames); under --no-network its host name is loopback. Otherwise, inactive, it is the JDK's resolver.
 */
public final class NetResolver extends InetAddressResolverProvider {
  private static final Map<String, String> hostByAddress = new ConcurrentHashMap<>();
  private static final Map<String, InetAddress> addressByHost = new ConcurrentHashMap<>();

  @Override
  public InetAddressResolver get(Configuration configuration) {
    InetAddressResolver builtin = configuration.builtinResolver();
    system = builtin;
    return over(builtin);
  }

  /** The lookups over a given resolver (HostNamesCheck gives one that only notes what it is asked). */
  static InetAddressResolver over(InetAddressResolver builtin) {
    return new InetAddressResolver() {
      @Override
      public Stream<InetAddress> lookupByName(String host, LookupPolicy policy) throws UnknownHostException {
        if (TabRelay.on && TabRelay.isHost(host)) {  // the tab relay's host (docs/beam.md): an address of its own, never a lookup
          if ((policy.characteristics() & LookupPolicy.IPV4) == 0 && (policy.characteristics() & LookupPolicy.IPV6) != 0) {
            throw new UnknownHostException(host);
          }
          return Stream.of(placeholder(host.toLowerCase(Locale.ROOT)));
        }
        if (local(host)) return builtin.lookupByName(host, policy);
        if (!Net.active) {
          try {
            return lookup(builtin, host, policy);
          } catch (UnknownHostException e) {
            NetFailures.note("DNS lookup of " + host + " failed: " + e.getMessage());
            throw e;
          }
        }
        if (Net.conditions.offline()) {
          NetFailures.note("DNS lookup of " + host + " failed: offline");
          throw new UnknownHostException("Unable to resolve host \"" + host + "\": No address associated with hostname");
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (Net.mode == Net.Mode.REPLAY || Net.hostMap.containsKey(h)) {
          // IPv4 placeholders only: a caller asking for IPv6 alone gets none, which no app here does.
          if ((policy.characteristics() & LookupPolicy.IPV4) == 0 && (policy.characteristics() & LookupPolicy.IPV6) != 0) {
            throw new UnknownHostException(host);
          }
          return Stream.of(placeholder(h));
        }
        try {
          Stream<InetAddress> found = lookup(builtin, host, policy);
          unresolved.remove(h);
          return found;
        } catch (UnknownHostException e) {
          NetFailures.note("DNS lookup of " + host + " failed: " + e.getMessage());
          if (!Inspector.on) throw e;
          unresolved.add(h);
          // The network inspector (docs/pr-preview.md): the failed lookup is a row, and while a rule answers requests the host
          // gets a placeholder like a replayed one, so a rule can stand in for a server that is not there (yet).
          Inspector.failure(host, 0, "DNS lookup failed: " + e.getMessage());
          if (!Inspector.answers(h)) throw e;
          return Stream.of(placeholder(h));
        }
      }

      @Override
      public String lookupByAddress(byte[] addr) throws UnknownHostException {
        // Offline or replaying, a reverse lookup (getCanonicalHostName) of anything but loopback would ask a DNS
        // server: a placeholder answers locally, anything else fails.
        if (Net.active && (Net.conditions.offline() || Net.mode == Net.Mode.REPLAY)) {
          InetAddress a = InetAddress.getByAddress(addr);
          if (!a.isLoopbackAddress()) {
            String host = hostByAddress.get(a.getHostAddress());
            if (host != null) return host;
            throw new UnknownHostException(a.getHostAddress());
          }
        }
        // The Mac's name is not the app's to know, and its virtual addresses are in nobody's DNS.
        InetAddress asked = InetAddress.getByAddress(addr);
        if (dev.apksim.DeviceNet.own(addr) || HostNames.noReverse(asked)) throw new UnknownHostException(asked.getHostAddress());
        return builtin.lookupByAddress(addr);
      }
    };
  }

  @Override
  public String name() {
    return "apksim";
  }

  /** --no-network leaves the app loopback alone, and no name lookups (the launcher sets it with the sandbox that does). */
  private static final boolean LOOPBACK_ONLY = Boolean.getBoolean("apksim.loopbackOnly");

  /**
   * The JDK's answer, except for this Mac's own names. Under --no-network, its own name (InetAddress.getLocalHost()) is
   * loopback: with no resolver to ask, the JDK answers with the addresses of the Mac's interfaces, which are refused
   * there. A device's name is localhost, so the app gets that. Otherwise HostNames' names do not exist, but for the host
   * name itself, which is localhost too: getLocalHost() looks it up, and the JDK and libraries need an answer. It is
   * decided by the name and not by the caller because the JDK caches one answer for both.
   */
  private static Stream<InetAddress> lookup(InetAddressResolver builtin, String host, InetAddressResolver.LookupPolicy policy)
      throws UnknownHostException {
    if (!LOOPBACK_ONLY) {
      String name = HostNames.ascii(host);
      switch (HostNames.kind(name)) {
        case HIDDEN -> throw new UnknownHostException(host);
        case HOST_NAME -> {
          if (!name.equals(host)) throw new UnknownHostException(host);  // another spelling of the Mac's host name
          return builtin.lookupByName("localhost", policy);
        }
        case OPEN -> { }
      }
      String asked = HostNames.asked(name);
      Stream<InetAddress> found = builtin.lookupByName(asked, policy);
      return asked.equals(host) ? found : found.map(a -> named(host, a));
    }
    List<InetAddress> addresses = builtin.lookupByName(host, policy).toList();
    for (InetAddress a : addresses) {
      if (!a.isLoopbackAddress() && ownAddress(a)) return builtin.lookupByName("localhost", policy);
    }
    return addresses.stream();
  }

  /** The address under the name the caller gave, not the one HostNames had looked up. */
  private static InetAddress named(String host, InetAddress a) {
    try {
      return InetAddress.getByAddress(host, a.getAddress());
    } catch (UnknownHostException e) {
      throw new IllegalStateException(e);  // the length is that of an address
    }
  }

  private static boolean ownAddress(InetAddress a) {
    try {
      return NetworkInterface.getByInetAddress(a) != null;
    } catch (SocketException e) {
      return false;
    }
  }

  private static boolean local(String host) {
    String h = host.toLowerCase(Locale.ROOT);
    return h.equals("localhost") || h.endsWith(".localhost") || h.equals(InetAddress.getLoopbackAddress().getHostName());
  }

  /** The next placeholder: 198.18.0.1 on, one per host, never two hosts on one address. */
  private static final java.util.concurrent.atomic.AtomicInteger nextPlaceholder = new java.util.concurrent.atomic.AtomicInteger(1);

  private static InetAddress placeholder(String host) {
    return addressByHost.computeIfAbsent(host, h -> {
      int n = nextPlaceholder.getAndIncrement() & 0x1ffff;  // 198.18.0.0/15: 131072 addresses
      byte[] ip = {(byte) 198, (byte) (18 + (n >> 16)), (byte) (n >> 8), (byte) n};
      try {
        InetAddress a = InetAddress.getByAddress(h, ip);
        hostByAddress.put(a.getHostAddress(), h);
        return a;
      } catch (UnknownHostException e) {
        throw new IllegalStateException(e);
      }
    });
  }

  /** Hosts whose last lookup failed and got a placeholder (the inspector), not a replay's or a mapped host's. */
  private static final java.util.Set<String> unresolved = java.util.concurrent.ConcurrentHashMap.newKeySet();

  /** Whether the destination is a placeholder given to a host whose lookup failed: there is no server to connect to. */
  static boolean lookupFailed(String host, String address) {
    if (unresolved.isEmpty() || host == null) return false;
    String h = host.toLowerCase(Locale.ROOT);
    if (Net.hostMap.containsKey(h)) return false;
    if (address == null) return unresolved.contains(h);
    String stands = hostByAddress.get(address);
    return stands != null && unresolved.contains(stands);
  }

  /** The JDK's own resolver, past everything above (set when the JVM first asks for a resolver). */
  private static volatile InetAddressResolver system;

  /**
   * The host's real addresses, as the system's DNS has them, whatever replaying would answer (placeholders): what a request
   * the recording lacks is fetched from (--network-unmatched fetch:FILE).
   */
  static InetAddress[] systemLookup(String host) throws UnknownHostException {
    InetAddressResolver r = system;
    if (r == null) {
      try {
        InetAddress.getByName("localhost");  // the first lookup makes the JDK load its resolver, and so this provider
      } catch (UnknownHostException ignored) {
        // still none: the JDK's lookup below
      }
      r = system;
    }
    if (r == null) return InetAddress.getAllByName(host);
    return r.lookupByName(host, InetAddressResolver.LookupPolicy.of(InetAddressResolver.LookupPolicy.IPV4 | InetAddressResolver.LookupPolicy.IPV6))
        .toArray(InetAddress[]::new);
  }

  /** The host a placeholder address stands for, or null. */
  static String hostFor(String address) {
    return hostByAddress.get(address);
  }
}
