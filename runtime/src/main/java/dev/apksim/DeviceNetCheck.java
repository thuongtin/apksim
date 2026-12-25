package dev.apksim;

import java.net.DatagramPacket;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.util.HashSet;
import java.util.List;

/**
 * Checks on a plain JVM of what the app is told about its network on hosts other than the one at hand
 * (scripts/check-device-net.sh): one whose resolver is on loopback, as a local DNS proxy's is, or IPv6, and Linux, where Wi-Fi and
 * mobile data are both the container's interface. DeviceNetTest checks the rest in an app.
 */
final class DeviceNetCheck {
  private DeviceNetCheck() {}

  private static int failures;

  public static void main(String[] args) throws Exception {
    InetAddress loopback = InetAddress.ofLiteral("127.0.0.1");
    VirtualNetwork.table = VirtualNetwork.read(false, loopback);
    InetAddress dns = VirtualNetwork.primary().dns();
    SocketAddress asked = new InetSocketAddress(dns, 53), answers = new InetSocketAddress(loopback, 53);
    check("a question goes to the resolver on loopback", answers, DeviceNet.toHost(asked));
    check("its answer is the virtual server's", asked, DeviceNet.peer(answers));
    check("so is a packet's", dns, DeviceNet.getAddress(new DatagramPacket(new byte[1], 1, loopback, 53)));
    answersComeBack(loopback);
    check("another port of loopback is loopback", loopback, DeviceNet.peer(loopback, 5353));
    DatagramPacket question = new DatagramPacket(new byte[1], 1, dns, 53);
    for (int i = 0; i < 2; i++) check("a packet's question, asked again", loopback, DeviceNet.toHost(question).getAddress());
    check("the packet still names the virtual server", dns, question.getAddress());
    check("and its answer is that one's", asked, DeviceNet.peer(answers));
    check("asked by its own address", answers, DeviceNet.toHost(answers));
    check("it answers by that", answers, DeviceNet.peer(answers));

    InetAddress six = InetAddress.ofLiteral("2001:db8::53");
    VirtualNetwork.table = VirtualNetwork.read(false, six);
    DeviceNet.realDns = false;  // asked above
    for (VirtualNetwork.Kind kind : new VirtualNetwork.Kind[] {VirtualNetwork.Kind.WIFI, VirtualNetwork.Kind.CELLULAR}) {
      InetAddress server = VirtualNetwork.table.of(kind).dns();
      check(kind + ": an IPv6 resolver's stand-in is IPv6", true, server instanceof Inet6Address && !server.equals(six));
    }
    answersComeBack(six);

    VirtualNetwork.table = VirtualNetwork.read(true, loopback);
    VirtualNetwork.Link wifi = VirtualNetwork.table.of(VirtualNetwork.Kind.WIFI);
    if (wifi.host() == null) throw new IllegalStateException("this machine has no network interface to show, so Linux's part cannot be checked");
    NetworkInterface shown = wifi.shown();
    check("mobile data is the same interface", shown, VirtualNetwork.table.of(VirtualNetwork.Kind.CELLULAR).shown());
    for (boolean[] radios : new boolean[][] {{true, false}, {false, true}, {true, true}, {false, false}}) {
      Radios.wifi = radios[0];
      Radios.cellular = radios[1];
      boolean up = radios[0] || radios[1];
      String with = "Wi-Fi " + radios[0] + ", mobile data " + radios[1] + ": ";
      List<NetworkInterface> all = DeviceNet.networkInterfaces().toList();
      check(with + "listed", up, all.contains(shown));
      check(with + "once each", new HashSet<>(all).size(), all.size());
      check(with + "up", up, DeviceNet.isUp(shown));
    }
    if (failures > 0) System.exit(1);
    System.out.println("device network check: ok");
  }

  /** Whichever network's name server the app asks, and whichever network is the default one, that server answers. */
  private static void answersComeBack(InetAddress resolver) {
    for (boolean wifi : new boolean[] {false, true}) {
      Radios.wifi = wifi;
      Radios.cellular = true;
      for (VirtualNetwork.Kind kind : new VirtualNetwork.Kind[] {VirtualNetwork.Kind.WIFI, VirtualNetwork.Kind.CELLULAR}) {
        InetAddress server = VirtualNetwork.table.of(kind).dns();
        String with = kind + "'s name server, Wi-Fi " + wifi + ", " + resolver + ": ";
        check(with + "asked", resolver, DeviceNet.toHost(server, 53));
        check(with + "answers", server, DeviceNet.peer(resolver, 53));
      }
    }
    Radios.cellular = false;
  }

  private static void check(String what, Object want, Object got) {
    if (want.equals(got)) return;
    failures++;
    System.out.println("FAIL " + what + ": expected " + want + ", got " + got);
  }
}
