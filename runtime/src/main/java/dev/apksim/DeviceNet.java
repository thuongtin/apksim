package dev.apksim;

import dev.apksim.VirtualNetwork.Kind;
import dev.apksim.VirtualNetwork.Link;
import dev.apksim.VirtualNetwork.Table;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.robolectric.RuntimeEnvironment;

/**
 * What the app's java.net calls about interfaces and its own address answer: {@link VirtualNetwork}'s, not the Mac's
 * (dex/DeviceNetCalls puts these in the app's code). {@link #toHost} is for what the app gives a socket, {@link #local}
 * and {@link #peer} for what a socket gives the app. apksim's own code calls the JDK, and sees the host.
 */
public final class DeviceNet {
  private DeviceNet() {}

  /** The app has sent to the host's name server by its real address, so an answer from that address is what it expects. */
  private static volatile boolean realDns;

  // NetworkInterface and InetAddress: the app's calls, by the same names.

  public static Enumeration<NetworkInterface> getNetworkInterfaces() {
    return Collections.enumeration(shown());
  }

  public static Stream<NetworkInterface> networkInterfaces() {
    return shown().stream();
  }

  private static List<NetworkInterface> shown() {
    return VirtualNetwork.visible().stream().map(Link::shown).toList();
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
  public static InetAddress getLocalHost() throws java.net.UnknownHostException {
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

  private static Link link(NetworkInterface ni) {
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
    } catch (java.net.UnknownHostException e) {
      throw new IllegalStateException(e);  // zeros of either length are an address
    }
  }

  /** As {@link #toHost(InetAddress)}, and the host's name server for a DNS port of the virtual one. */
  public static SocketAddress toHost(SocketAddress a) {
    if (!(a instanceof InetSocketAddress isa) || isa.isUnresolved()) return a;
    InetAddress to = toHost(isa.getAddress());
    if (isa.getPort() == 53) to = nameServer(to);
    return to == isa.getAddress() ? a : new InetSocketAddress(to, isa.getPort());
  }

  /**
   * The same for the network layer, which also runs with no app (its own checks do): until the interfaces have been
   * read, nobody has an address of theirs to connect to.
   */
  public static SocketAddress toHostIfKnown(SocketAddress a) {
    return VirtualNetwork.known() ? toHost(a) : a;
  }

  private static InetAddress nameServer(InetAddress a) {
    Table t = VirtualNetwork.table();
    if (t.hostDns() == null) return a;
    for (Link l : t.links()) if (a.equals(l.dns())) return t.hostDns();
    if (a.equals(t.hostDns())) realDns = true;
    return a;
  }

  /** The packet about to be sent, to the host's address behind the virtual one it names. */
  public static DatagramPacket toHost(DatagramPacket p) {
    if (p == null || p.getAddress() == null) return p;
    InetAddress to = toHost(p.getAddress());
    if (p.getPort() == 53) to = nameServer(to);
    if (to != p.getAddress()) p.setAddress(to);
    return p;
  }

  /** The port says whether it is the name server's. */
  public static void connect(DatagramSocket s, InetAddress a, int port) {
    InetAddress to = toHost(a);
    s.connect(port == 53 && to != null ? nameServer(to) : to, port);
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
    if (a == null || a.isLoopbackAddress()) return a;
    Table t = VirtualNetwork.table();
    if (port == 53 && !realDns && a.equals(t.hostDns())) return VirtualNetwork.primary().dns();
    return t.byHost().containsKey(a) ? shown(t, a) : a;
  }

  public static SocketAddress peer(SocketAddress a) {
    if (!(a instanceof InetSocketAddress isa) || isa.isUnresolved()) return a;
    InetAddress shown = peer(isa.getAddress(), isa.getPort());
    if (shown == isa.getAddress()) return a;
    return new InetSocketAddress(shown, isa.getPort());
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
  public static boolean own(byte[] address) throws java.net.UnknownHostException {
    InetAddress a = InetAddress.getByAddress(address);
    if (a.isLoopbackAddress()) return false;
    Table t = VirtualNetwork.table();
    if (t.byHost().containsKey(a)) return true;
    for (Link l : t.links()) if (a.equals(l.address()) || a.equals(l.linkLocal()) || a.equals(l.global()) || a.equals(l.gateway())) return true;
    return false;
  }
}
