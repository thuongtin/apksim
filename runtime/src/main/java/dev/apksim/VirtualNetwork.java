package dev.apksim;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The network interfaces the app is shown: wlan0, rmnet_data0 and a tunN for each VPN of the host, with addresses, a
 * router and a Wi-Fi access point made up from the data slot, in place of the Mac's (en1, utun3, bridge100, its LAN
 * address, router and DNS server). HostNetworks names them to ConnectivityManager, {@link DeviceNet} to the app's
 * java.net calls and {@link #onChange} to its native code, so all three agree, as libwebrtc needs. The app's bytes still
 * go through the host's interface: DeviceNet and native/bionic_ifaces.c put its address in place of the virtual one
 * where a socket is bound or connected, and back where one is read.
 */
public final class VirtualNetwork {
  private VirtualNetwork() {}

  enum Kind { LOOPBACK, WIFI, TUNNEL, CELLULAR }

  /**
   * One interface: `host` is the machine's interface behind it (null when there is none), `shown` what the app is
   * handed. A question to `dns` goes to {@link Table#hostDns}. Only WIFI and CELLULAR have a gateway.
   */
  record Link(Kind kind, String name, NetworkInterface host, NetworkInterface shown, Inet4Address address, int prefix,
      Inet6Address linkLocal, Inet6Address global, Inet4Address gateway, InetAddress dns) {}

  /** The interfaces, the host's own addresses with what stands for each, and the host's name server. */
  record Table(List<Link> links, Map<InetAddress, Link> byHost, InetAddress hostDns) {
    Link of(Kind kind) {
      for (Link l : links) if (l.kind() == kind) return l;
      return null;
    }

    List<Link> tunnels() {
      return links.stream().filter(l -> l.kind() == Kind.TUNNEL).toList();
    }
  }

  static volatile Table table;  // DeviceNetCheck puts its own here
  private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

  /** Before each Application: the slot may be another one's, as in a warm launch, whose JVM booted without one. */
  static void reset() {
    table = null;
  }

  /** Whether anybody has been told of these interfaces yet. */
  static boolean known() {
    return table != null;
  }

  static Table table() {
    Table t = table;
    return t != null ? t : refresh();
  }

  /** Reads the host's interfaces again: at the install of the networks, and when a socket has an address not seen before. */
  static synchronized Table refresh() {
    try {
      Table t = read(!HostOs.MAC, BeamSandbox.ON ? null : hostDns());
      table = t;
      changed();
      return t;
    } catch (SocketException | UnknownHostException | ReflectiveOperationException e) {
      throw new IllegalStateException("the host's network interfaces", e);
    }
  }

  /** Calls `l` when what {@link #visible} says may be different. */
  static void onChange(Runnable l) {
    listeners.add(l);
  }

  static void changed() {
    for (Runnable l : listeners) l.run();
  }

  /** The interfaces that are up now: loopback alone offline, Wi-Fi's (and the VPNs over it) and mobile data's as Radios has them. */
  static List<Link> visible() {
    boolean offline = dev.apksim.net.Net.offline();
    List<Link> up = new ArrayList<>();
    for (Link l : table().links()) {
      boolean on = switch (l.kind()) {
        case LOOPBACK -> true;
        case WIFI, TUNNEL -> !offline && Radios.wifi && l.host() != null;
        case CELLULAR -> !offline && Radios.cellular && l.host() != null;
      };
      if (on) up.add(l);
    }
    return up;
  }

  /** The interface the default network is on: mobile data's when Wi-Fi is off. */
  static Link primary() {
    return table().of(!Radios.wifi && Radios.cellular ? Kind.CELLULAR : Kind.WIFI);
  }

  /**
   * The interfaces for native/bionic_ifaces.c, a `struct row` each: two names of 16 bytes, four addresses (own,
   * link-local, global, name server) of 16 with IPv4 as ::ffff:a.b.c.d and zeros for none, then six ints.
   */
  static byte[] rows() {
    List<Link> links = table().links(), up = visible();
    Link primary = primary();
    ByteBuffer b = ByteBuffer.allocate(links.size() * 120).order(ByteOrder.nativeOrder());
    for (Link l : links) {
      name(b, l.name());
      name(b, l.host() == null ? "" : l.host().getName());
      for (InetAddress a : new InetAddress[] {l.address(), l.linkLocal(), l.global(), l.dns()}) b.put(mapped(a));
      b.putInt(l.shown().getIndex()).putInt(l.host() == null ? 0 : l.host().getIndex()).putInt(l.kind().ordinal());
      b.putInt(l.prefix()).putInt(l == primary ? 1 : 0).putInt(up.contains(l) ? 1 : 0);
    }
    return b.array();
  }

  private static void name(ByteBuffer b, String name) {
    b.put(Arrays.copyOf(name.getBytes(StandardCharsets.UTF_8), 15)).put((byte) 0);
  }

  static byte[] mapped(InetAddress a) {
    byte[] own = a == null ? new byte[16] : a.getAddress();
    if (own.length == 16) return own;
    return new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, own[0], own[1], own[2], own[3]};
  }

  /** `asIs`: the host's interfaces themselves, as on Linux ({@link #asIs(Kind, NetworkInterface, InetAddress)}). */
  static Table read(boolean asIs, InetAddress hostDns) throws SocketException, UnknownHostException, ReflectiveOperationException {
    List<NetworkInterface> host = Collections.list(NetworkInterface.getNetworkInterfaces());
    NetworkInterface loopback = null, direct = null;
    List<NetworkInterface> tunnels = new ArrayList<>();
    for (NetworkInterface ni : host) {
      if (!ni.isUp()) continue;
      if (ni.isLoopback()) loopback = loopback == null ? ni : loopback;
      else if (!hasIpv4(ni)) continue;
      else if (isTunnel(ni)) tunnels.add(ni);
      // Bridges and virtual adapters are not the way out. The first of the others is: a phone has one Wi-Fi.
      else if (direct == null && isDirect(ni)) direct = ni;
    }
    byte[] lan = digest("lan"), carrier = digest("carrier"), v6 = digest("ipv6");
    List<Link> links = new ArrayList<>();
    links.add(loopback(loopback));

    // A carrier gives its phone two addresses of a /30: its own and the router's, which is its name server. Wi-Fi's is the
    // same one, as when the carrier is at home too: an answer of the host's then has one server it can be from.
    int cell = 10 << 24 | (carrier[0] & 255) << 16 | (carrier[1] & 255) << 8 | carrier[2] & 252;
    Inet4Address carriers = ipv4(cell | 1);
    InetAddress dns = nameServer(carriers, hostDns, carrier);

    int subnet = subnet(lan, host);
    Inet4Address router = ipv4(subnet | 1);
    Inet4Address address = ipv4(subnet | 20 + (lan[4] & 255) % 200);
    byte[] ll = new byte[16];
    ll[0] = (byte) 0xfe;
    ll[1] = (byte) 0x80;
    System.arraycopy(v6, 0, ll, 8, 8);  // as a phone's: a random interface identifier, not one made from the MAC
    byte[] ula = null;
    if (direct != null && hasGlobalIpv6(direct)) {
      ula = new byte[16];
      ula[0] = (byte) 0xfd;
      System.arraycopy(v6, 8, ula, 1, 5);
      System.arraycopy(v6, 13, ula, 8, 8);
    }
    links.add(asIs && direct != null ? asIs(Kind.WIFI, direct, hostDns)
        : link(Kind.WIFI, "wlan0", direct, index(direct, 0), address, 24, ll, ula, router, dns));
    links.add(asIs && direct != null ? asIs(Kind.CELLULAR, direct, hostDns)
        : link(Kind.CELLULAR, "rmnet_data0", direct, index(direct, 1), ipv4(cell | 2), 30, null, null, carriers, dns));

    for (int i = 0; i < tunnels.size(); i++) {
      byte[] vpn = digest("vpn" + i);
      Inet4Address own = ipv4(10 << 24 | (vpn[0] & 255) << 16 | (vpn[1] & 255) << 8 | 2 + (vpn[2] & 127));
      links.add(asIs ? asIs(Kind.TUNNEL, tunnels.get(i), hostDns)
          : link(Kind.TUNNEL, "tun" + i, tunnels.get(i), index(tunnels.get(i), 0), own, 32, null, null, null, null));
    }

    Map<InetAddress, Link> byHost = new HashMap<>();
    for (NetworkInterface ni : host) {
      if (ni.isLoopback()) continue;
      Link shown = null;
      for (Link l : links) if (l.kind() == Kind.TUNNEL && ni.equals(l.host())) shown = l;
      for (InetAddress a : Collections.list(ni.getInetAddresses())) byHost.put(a, shown);  // null: the default network's
    }
    return new Table(List.copyOf(links), Collections.unmodifiableMap(byHost), hostDns);
  }

  /**
   * The router; for a host with an IPv6 name server alone, an IPv6 address too, in the fd00::/8 network of
   * five of the seed's bytes: the app's socket is of the address's family, and cannot send to one of the other.
   */
  private static InetAddress nameServer(Inet4Address router, InetAddress hostDns, byte[] seed) throws UnknownHostException {
    if (!(hostDns instanceof Inet6Address)) return router;
    byte[] server = new byte[16];
    server[0] = (byte) 0xfd;
    System.arraycopy(seed, 3, server, 1, 5);
    server[15] = 1;
    return InetAddress.getByAddress(server);
  }

  /** Indexes are the host's, which scope ids and multicast options name; mobile data's is apart from Wi-Fi's. */
  private static int index(NetworkInterface host, int nth) {
    return (host == null ? 20 : host.getIndex()) + nth * 100;
  }

  private static Link loopback(NetworkInterface host) throws UnknownHostException, ReflectiveOperationException {
    Inet4Address v4 = ipv4(127 << 24 | 1);
    Inet6Address v6 = (Inet6Address) InetAddress.getByAddress(new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1});
    NetworkInterface lo = shown("lo", 1, List.of(v4, v6), new int[] {8, 128});
    return new Link(Kind.LOOPBACK, "lo", host, lo, v4, 8, null, null, null, null);
  }

  private static Link link(Kind kind, String name, NetworkInterface host, int index, Inet4Address v4, int prefix,
      byte[] linkLocal, byte[] global, Inet4Address gateway, InetAddress dns) throws UnknownHostException, ReflectiveOperationException {
    Inet6Address ll = linkLocal == null ? null : scoped(name, index, linkLocal);
    Inet6Address g = global == null ? null : (Inet6Address) InetAddress.getByAddress(global);
    List<InetAddress> addresses = new ArrayList<>();
    if (ll != null) addresses.add(ll);
    if (g != null) addresses.add(g);
    addresses.add(v4);
    int[] prefixes = new int[addresses.size()];
    Arrays.fill(prefixes, 64);
    prefixes[prefixes.length - 1] = prefix;
    return new Link(kind, name, host, shown(name, index, addresses, prefixes), v4, prefix, ll, g, gateway, dns);
  }

  /**
   * On Linux the app's native code asks the kernel about interfaces itself (native/bionic_ifaces.c is the Mac's shim), and
   * libwebrtc drops an interface that ConnectivityManager does not name: the app is shown the container's own there.
   */
  private static Link asIs(Kind kind, NetworkInterface ni, InetAddress hostDns) throws UnknownHostException, ReflectiveOperationException {
    Inet4Address v4 = null;
    int prefix = 0;
    byte[] linkLocal = null, global = null;
    for (InterfaceAddress b : ni.getInterfaceAddresses()) {
      InetAddress a = b.getAddress();
      if (a instanceof Inet4Address four && v4 == null && !a.isLinkLocalAddress()) {
        v4 = four;
        prefix = b.getNetworkPrefixLength();
      } else if (a instanceof Inet6Address && a.isLinkLocalAddress()) {
        linkLocal = linkLocal == null ? a.getAddress() : linkLocal;
      } else if (a instanceof Inet6Address) {
        global = global == null ? a.getAddress() : global;
      }
    }
    Inet4Address router = null;  // the subnet's first address that is not this machine's: the routing table is not asked
    if (kind != Kind.TUNNEL && prefix > 0 && prefix <= 30) {
      int own = bits(v4.getAddress()), first = (own & -1 << 32 - prefix) + 1;
      router = ipv4(first == own ? first + 1 : first);
    }
    InetAddress dns = router == null || BeamSandbox.ON ? router : hostDns;
    return link(kind, ni.getName(), ni, ni.getIndex(), v4, prefix, linkLocal, global, router, dns);
  }

  /** A link-local address that prints as Android's do, fe80::...%wlan0. */
  private static Inet6Address scoped(String name, int index, byte[] address) throws UnknownHostException, ReflectiveOperationException {
    InetAddress plain = InetAddress.getByAddress(address);
    return Inet6Address.getByAddress(null, address, shown(name, index, List.of(plain), new int[] {64}));
  }

  /** The address on the app's interface `l`, whose name it prints. */
  static InetAddress scoped(Link l, InetAddress a) throws UnknownHostException {
    if (!a.isLinkLocalAddress()) return a;
    try {
      return scoped(l.name(), l.shown().getIndex(), a.getAddress());
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);  // the table was made the same way
    }
  }

  /** The JDK makes these only of the host's interfaces: its fields are set instead (--add-opens java.net). */
  private static NetworkInterface shown(String name, int index, List<InetAddress> addresses, int[] prefixes)
      throws UnknownHostException, ReflectiveOperationException {
    Constructor<InterfaceAddress> binding = InterfaceAddress.class.getDeclaredConstructor();
    binding.setAccessible(true);
    InterfaceAddress[] bindings = new InterfaceAddress[prefixes.length];
    for (int i = 0; i < prefixes.length; i++) {
      InetAddress a = addresses.get(i);
      bindings[i] = binding.newInstance();
      set(InterfaceAddress.class, bindings[i], "address", a);
      set(InterfaceAddress.class, bindings[i], "maskLength", (short) prefixes[i]);
      if (a instanceof Inet4Address && !a.isLoopbackAddress() && prefixes[i] < 31) {
        set(InterfaceAddress.class, bindings[i], "broadcast", ipv4(bits(a.getAddress()) | -1 >>> prefixes[i]));
      }
    }
    Constructor<NetworkInterface> make =
        NetworkInterface.class.getDeclaredConstructor(String.class, int.class, InetAddress[].class);
    make.setAccessible(true);
    NetworkInterface ni = make.newInstance(name, index, addresses.toArray(new InetAddress[0]));
    set(NetworkInterface.class, ni, "displayName", name);
    set(NetworkInterface.class, ni, "bindings", bindings);
    set(NetworkInterface.class, ni, "childs", new NetworkInterface[0]);
    return ni;
  }

  private static void set(Class<?> c, Object o, String field, Object value) throws ReflectiveOperationException {
    Field f = c.getDeclaredField(field);
    f.setAccessible(true);
    f.set(o, value);
  }

  /** A home network's /24 that no interface of the host is on: an app's connection to a real machine there still goes to it. */
  private static int subnet(byte[] seed, List<NetworkInterface> host) {
    for (int i = 0; i < 512; i++) {
      int third = 1 + ((seed[0] & 255) + i) % 254;
      int net = i < 254 ? 192 << 24 | 168 << 16 | third << 8 : 10 << 24 | (seed[1] & 255) << 16 | third << 8;
      if (!overlaps(net, host)) return net;
    }
    return 192 << 24 | 168 << 16 | (1 + (seed[0] & 255) % 254) << 8;
  }

  private static boolean overlaps(int net, List<NetworkInterface> host) {
    for (NetworkInterface ni : host) {
      for (InterfaceAddress a : ni.getInterfaceAddresses()) {
        if (!(a.getAddress() instanceof Inet4Address)) continue;
        int prefix = Math.max(1, Math.min(24, a.getNetworkPrefixLength()));
        if (((net ^ bits(a.getAddress().getAddress())) & -1 << 32 - prefix) == 0) return true;
      }
    }
    return false;
  }

  /** The access point's name: a made-up one, as a home router's owner might leave it. */
  static String ssid() {
    byte[] d = digest("ssid");
    String[] names = {"Lakeside", "Maple House", "Sunrise", "Riverbend", "Hillcrest", "Juniper", "Harbor View", "Willow"};
    return names[(d[0] & 255) % names.length] + " " + String.format("%04d", ((d[1] & 255) << 8 | d[2] & 255) % 10000);
  }

  /** Its address: a locally administered one, so no maker's and no real access point's. */
  static String bssid() {
    byte[] d = digest("bssid");
    int first = d[0] & 0xfc | 2;
    if (first == 2) first = 0x5a;  // 02:... is what an emulator's and a redacted address begin with
    return String.format("%02x:%02x:%02x:%02x:%02x:%02x", first, d[1], d[2], d[3], d[4], d[5]);
  }

  private static byte[] digest(String field) {
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest(("apksim-net-v1:" + PhoneProfile.seed() + ":" + field).getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);  // every JDK has it
    }
  }

  private static Inet4Address ipv4(int bits) throws UnknownHostException {
    return (Inet4Address) InetAddress.getByAddress(
        new byte[] {(byte) (bits >> 24), (byte) (bits >> 16), (byte) (bits >> 8), (byte) bits});
  }

  private static int bits(byte[] b) {
    return (b[0] & 255) << 24 | (b[1] & 255) << 16 | (b[2] & 255) << 8 | b[3] & 255;
  }

  private static boolean isTunnel(NetworkInterface ni) throws SocketException {
    return ni.getName().startsWith("utun") || ni.isPointToPoint();
  }

  /** Ethernet is en* on macOS and eth* on Linux (a container's eth0: without it the app saw no network at all there). */
  private static boolean isDirect(NetworkInterface ni) {
    return ni.getName().startsWith("en") || ni.getName().startsWith("eth");
  }

  private static boolean hasIpv4(NetworkInterface ni) {
    return ni.inetAddresses().anyMatch(a -> a instanceof Inet4Address && !a.isLinkLocalAddress());
  }

  private static boolean hasGlobalIpv6(NetworkInterface ni) {
    return ni.inetAddresses().anyMatch(a -> a instanceof Inet6Address && !a.isLinkLocalAddress() && !a.isLoopbackAddress());
  }

  /**
   * The first name server the host asks (/etc/resolv.conf, an IPv4 one if it has any), or null. A packet the app sends
   * to its virtual one goes there, not to the host's router: a Docker bridge's answers no DNS, nor do many offices'. A
   * beamed app's goes nowhere: the host's resolver is not a web site's to know. Names looked up through the system
   * resolve as ever.
   */
  private static InetAddress hostDns() {
    InetAddress found = null;
    try {
      for (String line : Files.readAllLines(Path.of("/etc/resolv.conf"), StandardCharsets.ISO_8859_1)) {
        String[] w = line.trim().split("\\s+");
        if (w.length < 2 || !w[0].equals("nameserver")) continue;
        InetAddress a;
        try {
          a = InetAddress.ofLiteral(w[1]);
        } catch (IllegalArgumentException e) {
          continue;
        }
        if (a instanceof Inet4Address) return a;
        if (found == null && !a.isLinkLocalAddress()) found = a;
      }
    } catch (IOException e) {
      // a host without one: the virtual server answers nothing
    }
    return found;
  }
}
