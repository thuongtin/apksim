package dev.apksim;

import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.RouteInfo;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import org.robolectric.shadows.ShadowNetwork;
import org.robolectric.shadows.ShadowNetworkCapabilities;

/**
 * Shows the app the host's network interfaces as Android networks, by {@link VirtualNetwork}'s names and addresses. Robolectric's stand-ins have no
 * interface names or addresses, and libwebrtc ignores every interface that ConnectivityManager does not
 * name, so without this a WebRTC call only ever offered loopback candidates. The interface with the
 * default route becomes Wi-Fi; tunnel interfaces with an IPv4 address (WireGuard-style VPNs) become VPNs that also carry the
 * underlying Wi-Fi's transport, WifiInfo and signal, as a device's VPN network does (issue 347); VPN-only without one.
 */
final class HostNetworks {
  private HostNetworks() {}

  private static volatile Context pendingApp;

  /** Arms lazy installation on first ConnectivityManager/WifiManager lookup (avoids ~200 android.net/wifi classes when unused). */
  static void arm(Context app) {
    installed = false;
    pendingApp = app;
  }

  /** Installs the host's networks once if armed (safe to call re-entrantly while installing). */
  static void ensureInstalled() {
    Context app = pendingApp;
    if (app == null) return;
    synchronized (HostNetworks.class) {
      app = pendingApp;
      if (app == null) return;
      pendingApp = null;
      try {
        install(app);
        NetConnectivity.networksReplaced();
      } catch (Exception e) {
        System.err.println("[apksim] host networks: " + e);
      }
    }
  }

  static void install(Context context) throws Exception {
    pendingApp = null;
    ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
    var shadow = shadowOf(cm);
    shadow.clearAllNetworks();
    installed = true;
    installedDownKbps = downKbps();
    installedUpKbps = upKbps(false);
    int netId = 100;
    VirtualNetwork.Table shown = VirtualNetwork.refresh();
    // A device's VPN network carries the underlying network's transports too (WIFI|VPN), and an app classifying the
    // last callback's transports must see Wi-Fi there (issue 347).
    VirtualNetwork.Link wifi = shown.of(VirtualNetwork.Kind.WIFI);
    boolean underlying = wifi.host() != null || proxyOnly();
    List<VirtualNetwork.Link> links = new ArrayList<>();
    if (underlying) links.add(wifi);
    links.addAll(shown.tunnels());
    NetworkInfo active = null;
    NetworkCapabilities activeCaps = null;
    LinkProperties activeLinks = null;
    for (VirtualNetwork.Link link : links) {
      boolean tunnel = link.kind() == VirtualNetwork.Kind.TUNNEL;
      int type = tunnel ? ConnectivityManager.TYPE_VPN : ConnectivityManager.TYPE_WIFI;
      NetworkInfo info = NetInfos.connected(type);
      // Robolectric finds the active network by its type (getActiveNetwork looks netId TYPE_WIFI up), so the default
      // one gets that netId; otherwise the app was handed Robolectric's own stand-in, which has no capabilities but a
      // transport (no NET_CAPABILITY_INTERNET or VALIDATED, which apps check before going online).
      Network network = ShadowNetwork.newInstance(active == null && !tunnel ? type : netId++);
      shadow.addNetwork(network, info);

      NetworkCapabilities caps = ShadowNetworkCapabilities.newInstance();
      var capsShadow = shadowOf(caps);
      if (tunnel) capsShadow.addTransportType(NetworkCapabilities.TRANSPORT_VPN);
      if (!tunnel || underlying) capsShadow.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
      capsShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
      capsShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
      if (!tunnel) capsShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
      // What a device's Wi-Fi network also has, and a NetworkRequest asks for by default (NOT_RESTRICTED, TRUSTED,
      // NOT_VPN, NOT_VCN_MANAGED): without them no request matched the network (ShadowSimConnectivityManager).
      for (int c : new int[] {NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED, NetworkCapabilities.NET_CAPABILITY_TRUSTED,
          NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING, NetworkCapabilities.NET_CAPABILITY_NOT_CONGESTED,
          NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED, NetworkCapabilities.NET_CAPABILITY_FOREGROUND,
          NetworkCapabilities.NET_CAPABILITY_NOT_VCN_MANAGED}) {
        capsShadow.addCapability(c);
      }
      if (!tunnel || underlying) {
        capsShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        // As ConnectivityService shows a Wi-Fi network to an app: its WifiInfo (location fields redacted) and signal;
        // a VPN network over it shows the underlying network's.
        caps.setTransportInfo(SimWifi.connected(false, wifi.address()));
        caps.setSignalStrength(Radios.rssi);
      }
      caps.setLinkDownstreamBandwidthKbps(installedDownKbps);
      caps.setLinkUpstreamBandwidthKbps(installedUpKbps);
      shadow.setNetworkCapabilities(network, caps);

      LinkProperties lp = properties(link);
      shadow.setLinkProperties(network, lp);
      if (active == null && !tunnel) {
        active = info;
        activeCaps = caps;
        activeLinks = lp;
      }
      if (Boolean.getBoolean("apksim.verbose")) System.err.println("[apksim] network " + (link.host() == null ? "(proxy)" : link.host().getName()) + " as " + link.name() + ", " + info.getTypeName());
    }
    if (active != null) {
      shadow.setActiveNetworkInfo(active);
      // Robolectric's getActiveNetwork() answers with its own Network for the active type, not the one added above:
      // give that one the same capabilities (INTERNET, VALIDATED), as apps ask getNetworkCapabilities(activeNetwork).
      Network reported = cm.getActiveNetwork();
      if (reported != null) {
        shadow.setNetworkCapabilities(reported, activeCaps);
        shadow.setLinkProperties(reported, activeLinks);
      }
    }
    // Callbacks registered before (in Application.onCreate, when Host installs these after it) hear of them now, and
    // the sticky broadcasts say so. Not with --network-profile offline or the radios changed (--wifi off, --cellular on):
    // NetConnectivity.networksReplaced, next, shows what may show, then tells everyone (else they would hear connected,
    // then not).
    if (NetConnectivity.announcesInstall()) {
      ShadowSimConnectivityManager.rematch();
      SystemBroadcasts.network(context);
    }
  }

  /**
   * Requests leave through a proxy the JVM was given (`--jvm -Dhttps.proxyHost=...`) and there is no interface but the
   * loopback, as in a sandbox or container: the app is online there, and has to be told so (WorkManager runs nothing that
   * needs a network without one). Not a computer whose Wi-Fi is off, which has other interfaces up.
   */
  private static boolean proxyOnly() throws java.net.SocketException {
    if (List.of("https.proxyHost", "http.proxyHost", "socksProxyHost").stream().allMatch(p -> System.getProperty(p, "").isEmpty())) {
      return false;
    }
    try {
      return java.net.NetworkInterface.networkInterfaces().noneMatch(ni -> {
        try {
          return ni.isUp() && !ni.isLoopback();
        } catch (java.net.SocketException e) {
          return false;
        }
      });
    } catch (java.net.SocketException e) {
      return true;  // a sandbox whose loopback is down too, which the JDK throws for
    }
  }

  /**
   * A network's link as Android describes it: its address and the route to its subnet, and with a router the default
   * route and a DNS server that an app's own resolver can ask. Wi-Fi's come from DHCP, which a carrier's network has not.
   */
  static LinkProperties properties(VirtualNetwork.Link link) {
    LinkProperties lp = new LinkProperties();
    lp.setInterfaceName(link.name());
    if (link.global() != null) address(lp, link.global(), 64);
    address(lp, link.address(), link.prefix());
    if (link.gateway() == null) return lp;
    lp.addRoute(new RouteInfo((IpPrefix) null, link.gateway(), link.name()));
    if (link.dns() != null) lp.addDnsServer(link.dns());
    if (link.kind() == VirtualNetwork.Kind.WIFI) lp.setDhcpServerAddress(link.gateway());
    return lp;
  }

  private static void address(LinkProperties lp, InetAddress a, int prefix) {
    LinkAddress address = new LinkAddress(a, prefix);
    lp.addLinkAddress(address);
    lp.addRoute(new RouteInfo(address, null, lp.getInterfaceName()));
  }

  private static volatile boolean installed;
  /** The rates the installed networks were given: NetConnectivity replaces these, not ones a test set. */
  static int installedDownKbps, installedUpKbps;

  /** Whether the host's networks are in since the last {@link #arm}: before, a change has nothing to update. */
  static boolean installed() {
    return installed;
  }

  /**
   * ConnectivityService's estimate of a link: Android's defaults for Wi-Fi and LTE, or the rate `network 3g`, `lossy` or
   * `bandwidth KBPS` holds the app to when that is lower.
   */
  static int downKbps() {
    int held = dev.apksim.net.Net.downKbps();
    return held > 0 ? Math.min(held, 30_000) : 30_000;
  }

  static int upKbps(boolean cellular) {
    int held = dev.apksim.net.Net.upKbps(), link = cellular ? 15_000 : 12_000;
    return held > 0 ? Math.min(held, link) : link;
  }
}
