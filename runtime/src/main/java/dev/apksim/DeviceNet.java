package dev.apksim;

import dev.apksim.VirtualNetwork.Kind;
import dev.apksim.VirtualNetwork.Link;
import dev.apksim.VirtualNetwork.Table;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.channels.NetworkChannel;
import java.nio.channels.SocketChannel;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import org.robolectric.RuntimeEnvironment;

/**
 * What the app's java.net calls about interfaces and its own address answer: {@link VirtualNetwork}'s, not the Mac's
 * (dex/DeviceNetCalls puts these in the app's code). {@link #toHost} is for what the app gives a socket, {@link #local}
 * and {@link #peer} for what a socket gives the app. apksim's own code calls the JDK, and sees the host.
 */
public final class DeviceNet {
  private DeviceNet() {}

  /** The app has sent to the host's name server by its real address, so an answer from that address is what it expects. */
  static volatile boolean realDns;

  // NetworkInterface and InetAddress: the app's calls, by the same names.

  public static Enumeration<NetworkInterface> getNetworkInterfaces() {
    return Collections.enumeration(shown());
  }

  public static Stream<NetworkInterface> networkInterfaces() {
    return shown().stream();
  }

  private static List<NetworkInterface> shown() {
    return VirtualNetwork.visible().stream().map(Link::shown).distinct().toList();
  }

  public static NetworkInterface getByName(String name) {
    Objects.requireNonNull(name);
    for (NetworkInterface ni : shown()) if (ni.getName().equals(name)) return ni;
    return null;
  }

  public static NetworkInterface getByIndex(int index) {
    if (index < 0) throw new IllegalArgumentException("Interface index can't be negative");
    for (NetworkInterface ni : shown()) if (ni.getIndex() == index) return ni;
    return null;
  }

  public static NetworkInterface getByInetAddress(InetAddress address) {
    Objects.requireNonNull(address);
    for (NetworkInterface ni : shown()) {
      if (ni.inetAddresses().anyMatch(address::equals)) return ni;
    }
    return null;
  }

  /** A device's host name is localhost; the JDK gives the Mac's name and its LAN address. */
  public static InetAddress getLocalHost() throws UnknownHostException {
    return InetAddress.getByAddress("localhost", new byte[] {127, 0, 0, 1});
  }

  public static boolean isUp(NetworkInterface ni) throws SocketException {
    Link l = link(ni);
    return l == null ? ni.isUp() : VirtualNetwork.visible().contains(l);
  }

  public static boolean isLoopback(NetworkInterface ni) throws SocketException {
    Link l = link(ni);
    return l == null ? ni.isLoopback() : l.kind() == Kind.LOOPBACK;
  }

  public static boolean isPointToPoint(NetworkInterface ni) throws SocketException {
    Link l = link(ni);
    return l == null ? ni.isPointToPoint() : l.kind() == Kind.TUNNEL;
  }

  public static boolean supportsMulticast(NetworkInterface ni) throws SocketException {
    Link l = link(ni);
    return l == null ? ni.supportsMulticast() : l.kind() == Kind.WIFI;
  }

  public static int getMTU(NetworkInterface ni) throws SocketException {
    Link l = link(ni);
    if (l == null) return ni.getMTU();
    return l.kind() == Kind.LOOPBACK ? 65536 : 1500;
  }

  /** Android tells no app the address: 02:00:00:00:00:00 before target SDK 30, null since. */
  public static byte[] getHardwareAddress(NetworkInterface ni) {
    if ("lo".equals(ni.getName())) return null;
    var app = RuntimeEnvironment.application;
    return app == null || app.getApplicationInfo().targetSdkVersion >= 30 ? null : new byte[] {2, 0, 0, 0, 0, 0};
  }

  /** One that is up first: on Linux Wi-Fi and mobile data are the same interface of the container's. */
  private static Link link(NetworkInterface ni) {
    for (Link l : VirtualNetwork.visible()) if (l.shown().equals(ni)) return l;
    for (Link l : VirtualNetwork.table().links()) if (l.shown().equals(ni)) return l;
    return null;
  }

  // What the app gives a socket.

  /** The host's address behind one of the app's own, as the interface has it now; any other as it is. */
  public static InetAddress toHost(InetAddress a) {
    if (a == null || a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isMulticastAddress()) return a;
    for (Link l : VirtualNetwork.table().links()) {
      if (a.equals(l.address())) return host(l, a);
      if (a.equals(l.linkLocal()) || a.equals(l.global())) return host(l, a);
    }
    return a;
  }

  private static InetAddress host(Link l, InetAddress shown) {
    InetAddress any = wildcard(shown instanceof Inet4Address);
    if (l.host() == null) return any;
    try {
      NetworkInterface now = NetworkInterface.getByName(l.host().getName());
      if (now == null) return any;
      return now.inetAddresses()
          .filter(a -> a instanceof Inet4Address == shown instanceof Inet4Address && a.isLinkLocalAddress() == shown.isLinkLocalAddress())
          .findFirst().orElse(any);
    } catch (SocketException e) {
      return any;
    }
  }

  private static InetAddress wildcard(boolean v4) {
    try {
      return InetAddress.getByAddress(new byte[v4 ? 4 : 16]);
    } catch (UnknownHostException e) {
      throw new IllegalStateException(e);  // zeros of either length are an address
    }
  }

  /** As {@link #toHost(InetAddress)}, and the host's name server for a DNS port of the virtual one. */
  public static SocketAddress toHost(SocketAddress a) {
    if (!(a instanceof InetSocketAddress isa) || isa.isUnresolved()) return a;
    InetAddress to = toHost(isa.getAddress(), isa.getPort());
    return to == isa.getAddress() ? a : new InetSocketAddress(to, isa.getPort());
  }

  /** As {@link #toHost(SocketAddress)}, for a call that takes the address and the port apart. */
  public static InetAddress toHost(InetAddress a, int port) {
    InetAddress to = toHost(a);
    return port == 53 && to != null ? nameServer(to) : to;
  }

  /** The same for a host the app names: its own address may be written out, and no name is looked up. */
  public static String toHost(String host, int port) {
    if (host == null) return null;
    String numbered = numbered(host);
    InetAddress a;
    try {
      a = InetAddress.ofLiteral(numbered);
    } catch (IllegalArgumentException e) {
      return host;
    }
    InetAddress to = toHost(a, port);
    return to == a ? numbered : to.getHostAddress();
  }

  // An address written out with the interface it is on, fe80::...%wlan0: the JDK looks the name up among the host's.

  /** The interface's index in place of a virtual one's name; the index of Wi-Fi's is the host's too. */
  public static String numbered(String host) {
    Link l = zone(host);
    if (l == null) return host;
    int at = host.indexOf('%') + 1;
    return host.substring(0, at) + l.shown().getIndex() + host.substring(at + l.name().length());
  }

  /** The same for the network layer, as {@link #toHostIfKnown}: with no interfaces read, no name of theirs is out. */
  public static String numberedIfKnown(String host) {
    return VirtualNetwork.known() ? numbered(host) : host;
  }

  private static Link zone(String host) {
    int at = host == null ? -1 : host.indexOf('%');
    if (at < 0) return null;
    String name = host.substring(at + 1, host.endsWith("]") ? host.length() - 1 : host.length());
    for (Link l : VirtualNetwork.visible()) if (l.name().equals(name)) return l;
    return null;
  }

  /** InetAddress.getByName: NetworkInterface has one too. */
  public static InetAddress addressByName(String host) throws UnknownHostException {
    InetAddress a = InetAddress.getByName(numbered(host));
    Link l = zone(host);
    return l != null && a instanceof Inet6Address ? VirtualNetwork.scoped(l, a) : a;  // it prints the name, as it was given
  }

  public static InetAddress[] getAllByName(String host) throws UnknownHostException {
    return zone(host) == null ? InetAddress.getAllByName(host) : new InetAddress[] {addressByName(host)};
  }

  /**
   * Whether a call of this method runs the app's code, whose own calls are translated in their turn. A class of the app's
   * may inherit the platform's. The method alone is looked up: Class.getMethod resolves the types of all of them, and an
   * app may lack some.
   */
  private static boolean runsApp(Class<?> c, String method, MethodType type) {
    if (!AppCallbacks.fromApk(c)) return false;
    try {
      MethodHandles.Lookup in = MethodHandles.privateLookupIn(c, MethodHandles.lookup());
      return AppCallbacks.fromApk(in.revealDirect(in.findVirtual(c, method, type)).getDeclaringClass());
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);  // the platform's class has the method, public, so each subclass has
    }
  }

  private static final ClassValue<Boolean> SENDS_ITSELF = new ClassValue<>() {
    @Override protected Boolean computeValue(Class<?> c) {
      return runsApp(c, "send", MethodType.methodType(void.class, DatagramPacket.class));
    }
  };

  /** Whether what goes to this method of the factory's is to be the host's: the platform's connects as it is told. */
  private static boolean connects(SocketFactory f, Class<?> host, Class<?>... more) {
    return VirtualNetwork.known() && !runsApp(f.getClass(), "createSocket", MethodType.methodType(Socket.class, host, more));
  }

  /** `f.createSocket(host, port)`, for the network layer. */
  public static Socket connected(SocketFactory f, String host, int port) throws IOException {
    return f.createSocket(connects(f, String.class, int.class) ? toHost(host, port) : host, port);
  }

  public static Socket connected(SocketFactory f, InetAddress a, int port) throws IOException {
    return f.createSocket(connects(f, InetAddress.class, int.class) ? toHost(a, port) : a, port);
  }

  // The app's calls of a factory that say the socket's own address too.

  public static Socket createSocket(SocketFactory f, String host, int port, InetAddress local, int localPort) throws IOException {
    return connects(f, String.class, int.class, InetAddress.class, int.class)
        ? f.createSocket(toHost(host, port), port, toHost(local), localPort) : f.createSocket(host, port, local, localPort);
  }

  public static Socket createSocket(SocketFactory f, InetAddress a, int port, InetAddress local, int localPort) throws IOException {
    return connects(f, InetAddress.class, int.class, InetAddress.class, int.class)
        ? f.createSocket(toHost(a, port), port, toHost(local), localPort) : f.createSocket(a, port, local, localPort);
  }

  /** The one method of the server factory's that says an address: the interface to listen on. */
  public static ServerSocket createServerSocket(ServerSocketFactory f, int port, int backlog, InetAddress own) throws IOException {
    boolean apps = runsApp(f.getClass(), "createServerSocket", MethodType.methodType(ServerSocket.class, int.class, int.class, InetAddress.class));
    return f.createServerSocket(port, backlog, apps ? own : toHost(own));
  }

  /**
   * The same for the network layer, which also runs with no app (its own checks do): until the interfaces have been
   * read, nobody has an address of theirs to connect to.
   */
  public static SocketAddress toHostIfKnown(SocketAddress a) {
    return VirtualNetwork.known() ? toHost(a) : a;
  }

  /** Whether a URL's host is one of the app's own addresses, written out, with another of the host's behind it. */
  public static boolean isOwn(String host) {
    if (!VirtualNetwork.known()) return false;
    String literal = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    return !literal.equals(toHost(literal, 0));
  }

  private static InetAddress nameServer(InetAddress a) {
    Table t = VirtualNetwork.table();
    if (t.hostDns() == null) return a;
    for (Link l : t.links()) if (a.equals(l.dns())) return t.hostDns();
    if (a.equals(t.hostDns())) realDns = true;
    return a;
  }

  /** What to send for the app's packet: one to the host's address behind the virtual one it names. The app's keeps its own. */
  public static DatagramPacket toHost(DatagramPacket p) {
    if (p == null || p.getAddress() == null) return p;
    InetAddress to = toHost(p.getAddress(), p.getPort());
    return to == p.getAddress() ? p : new DatagramPacket(p.getData(), p.getOffset(), p.getLength(), to, p.getPort());
  }

  /** A connected socket fills in the address of a packet that has none. */
  public static void send(DatagramSocket s, DatagramPacket p) throws IOException {
    if (p == null || p.getAddress() != null) {
      s.send(SENDS_ITSELF.get(s.getClass()) ? p : toHost(p));  // an app's own send is translated itself
      return;
    }
    try {
      s.send(p);
    } finally {
      show(p);
    }
  }

  /** The sender is the app's to answer with the same packet. */
  public static void receive(DatagramSocket s, DatagramPacket p) throws IOException {
    s.receive(p);
    show(p);
  }

  private static void show(DatagramPacket p) {
    InetAddress a = p.getAddress(), shown = peer(a, p.getPort());
    if (shown != a) p.setAddress(shown);
  }

  /** The port says whether it is the name server's. */
  public static void connect(DatagramSocket s, InetAddress a, int port) {
    s.connect(toHost(a, port), port);
  }

  public static NetworkInterface toHost(NetworkInterface ni) throws SocketException {
    Link l = ni == null ? null : link(ni);
    if (l == null || l.host() == null) return ni;
    NetworkInterface now = NetworkInterface.getByName(l.host().getName());
    return now == null ? ni : now;
  }

  /** A socket option's value: the interface to send multicast through. */
  public static Object toHost(Object option) throws SocketException {
    return option instanceof NetworkInterface ni ? toHost(ni) : option;
  }

  // What a socket gives the app.

  /** The address a socket is bound to: whichever interface of the host has it, the app sees its own. */
  public static InetAddress local(InetAddress a) {
    if (a == null || a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isMulticastAddress() || !toHost(a).equals(a)) return a;
    Table t = VirtualNetwork.table();
    if (!t.byHost().containsKey(a)) t = VirtualNetwork.refresh();  // the host has changed networks since
    return shown(t, a);
  }

  private static InetAddress shown(Table t, InetAddress a) {
    Link l = t.byHost().get(a);
    if (l == null) l = VirtualNetwork.primary();
    if (a instanceof Inet4Address) return l.address();
    Inet6Address v6 = a.isLinkLocalAddress() ? l.linkLocal() : l.global();
    if (v6 == null) v6 = l.linkLocal();
    return v6 != null ? v6 : wildcard(false);  // mobile data and VPNs are IPv4
  }

  public static SocketAddress local(SocketAddress a) {
    if (!(a instanceof InetSocketAddress isa) || isa.isUnresolved()) return a;
    InetAddress shown = local(isa.getAddress());
    return shown == isa.getAddress() ? a : new InetSocketAddress(shown, isa.getPort());
  }

  /** The other end's address, or a sender's: another socket of this Mac's is one of the app's own device. */
  public static InetAddress peer(InetAddress a, int port) {
    if (a == null) return null;
    Table t = VirtualNetwork.table();
    // Before loopback: the host may ask a resolver of its own there.
    if (port == 53 && !realDns && a.equals(t.hostDns()) && VirtualNetwork.primary().dns() != null) return VirtualNetwork.primary().dns();
    if (a.isLoopbackAddress()) return a;
    return t.byHost().containsKey(a) ? shown(t, a) : a;
  }

  public static SocketAddress peer(SocketAddress a) {
    if (!(a instanceof InetSocketAddress isa) || isa.isUnresolved()) return a;
    InetAddress shown = peer(isa.getAddress(), isa.getPort());
    if (shown == isa.getAddress()) return a;
    return new InetSocketAddress(shown, isa.getPort());
  }

  /** Where a connection goes, for a message of the network layer's to the app. */
  public static SocketAddress peerIfKnown(SocketAddress a) {
    return VirtualNetwork.known() ? peer(a) : a;
  }

  public static InetAddress getInetAddress(Socket s) {
    return peer(s.getInetAddress(), s.getPort());
  }

  public static InetAddress getInetAddress(DatagramSocket s) {
    return peer(s.getInetAddress(), s.getPort());
  }

  public static InetAddress getAddress(DatagramPacket p) {
    return peer(p.getAddress(), p.getPort());
  }

  public static SocketAddress getSocketAddress(DatagramPacket p) {
    return peer(p.getSocketAddress());
  }

  // A socket's text, which the JDK writes with the host's addresses.

  public static String toString(Socket s) {
    String text = s.toString();
    InetAddress a = s.getInetAddress();
    return shown(text, "addr=|hostname=", a, peer(a, s.getPort()));
  }

  public static String toString(ServerSocket s) {
    String text = s.toString();
    InetAddress a = s.getInetAddress();
    return shown(text, "addr=", a, local(a));
  }

  public static String toString(NetworkChannel c) {
    String text = c.toString();
    if (!(c instanceof SocketChannel s)) return text;  // the JDK says no address of the others
    try {
      // One that is closed throws, and its text has no address.
      if (s.getLocalAddress() instanceof InetSocketAddress at) text = shown(text, "local=", at.getAddress(), local(at.getAddress()));
      if (s.getRemoteAddress() instanceof InetSocketAddress to) {
        text = shown(text, "remote=", to.getAddress(), peer(to.getAddress(), to.getPort()));
      }
      return text;
    } catch (IOException e) {
      return text;
    }
  }

  /** `text` with the address it has after `field` said as the app's; a host name before it, name/address, stays. */
  private static String shown(String text, String field, InetAddress host, InetAddress shown) {
    if (host == null || host.equals(shown)) return text;
    return Pattern.compile("((?:" + field + ")[^\\s,\\]]*?)(?<![\\w.:])" + Pattern.quote(host.getHostAddress()) + "(?![\\w.%])")
        .matcher(text).replaceAll("$1" + Matcher.quoteReplacement(shown.getHostAddress()));
  }

  /** What a call that makes text of any object is given for a socket: its text. Anything else as it is. */
  public static Object text(Object o) {
    return switch (o) {
      case Socket s -> toString(s);
      case ServerSocket s -> toString(s);
      case NetworkChannel c -> toString(c);
      case null, default -> o;
    };
  }

  /** The interface a socket sends multicast through. One nobody chose has no index: as it is. */
  public static NetworkInterface shown(NetworkInterface ni) {
    if (ni == null || ni.getIndex() <= 0 || link(ni) != null) return ni;
    for (Link l : VirtualNetwork.table().links()) {
      if (l.host() != null && l.host().getName().equals(ni.getName()) && l.kind() != Kind.CELLULAR) return l.shown();
    }
    return VirtualNetwork.primary().shown();
  }

  public static Object shown(Object option) {
    return option instanceof NetworkInterface ni ? shown(ni) : option;
  }

  /** Whether the address is one of this machine's or the app's: no reverse lookup may tell the app the Mac's name. */
  public static boolean own(byte[] address) throws UnknownHostException {
    InetAddress a = InetAddress.getByAddress(address);
    if (a.isLoopbackAddress()) return false;
    Table t = VirtualNetwork.table();
    if (t.byHost().containsKey(a)) return true;
    for (Link l : t.links()) if (a.equals(l.address()) || a.equals(l.linkLocal()) || a.equals(l.global()) || a.equals(l.gateway())) return true;
    return false;
  }
}
