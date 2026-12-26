package dev.apksim.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Checks what Java code of an app gets for this Mac's own names (HostNames; scripts/native-loader-check.sh runs it with
 * the flags the launcher gives an app's JVM). Prints what kind of name each check asked, never the name or an address.
 * Exits 1 if any check fails.
 */
public final class HostNamesCheck {
  private static boolean ok = true;

  public static void main(String[] args) throws Exception {
    String host = command("hostname"), brief = command("scutil", "--get", "LocalHostName");
    String first = host.split("\\.")[0];
    for (String[] n : new String[][] {{"first label", first}, {"Bonjour name", brief}, {".local", brief + ".local"},
        {"another .local", "apksim-check.local"}}) {
      if (n[1].equalsIgnoreCase(host)) continue;
      check(n[0] + " does not exist", unknown(n[1]));
    }
    // Spellings the Mac's resolver normalizes (fullwidth, a soft hyphen, a zero width space), and Unicode's dots.
    for (String[] n : new String[][] {{"fullwidth local", brief + ".\uff4c\uff4f\uff43\uff41\uff4c"},
        {"local with a soft hyphen", brief + ".lo\u00adcal"}, {"local with a zero width space", brief + ".lo\u200bcal"},
        {"an ideographic full stop", brief + "\u3002local"}, {"a fullwidth full stop", brief + "\uff0elocal"},
        {"a halfwidth ideographic full stop", brief + "\uff61local"}}) {
      check(n[0] + " does not exist", unknown(n[1]));
    }
    for (String domain : searchDomains()) {
      check("the name under a search domain, with a soft hyphen, does not exist",
          unknown(brief.substring(0, 1) + "\u00ad" + brief.substring(1) + "." + domain));
    }
    // The host name is localhost, asked before and after getLocalHost(): the JDK caches both under the one name.
    check("host name is loopback", loopback(InetAddress.getAllByName(host)));
    InetAddress own = InetAddress.getLocalHost();
    check("getLocalHost is loopback", own.isLoopbackAddress());
    check("getLocalHost is not named after the Mac", !own.getHostName().toLowerCase(Locale.ROOT)
        .startsWith(brief.toLowerCase(Locale.ROOT)) && !own.getHostName().equalsIgnoreCase(host));
    check("localhost resolves", loopback(InetAddress.getAllByName("localhost")));
    InetAddress[] one = InetAddress.getAllByName("broadcasthost");  // one label, in /etc/hosts
    check("a name of one label resolves, under the name asked", one.length > 0 && one[0].getHostName().equals("broadcasthost"));
    check("a literal is taken as it is", InetAddress.getByName("192.0.2.7").getHostAddress().equals("192.0.2.7"));

    boolean quiet = true;
    for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
      for (InetAddress a : Collections.list(i.getInetAddresses())) {
        if (a.isLoopbackAddress()) continue;
        InetAddress bare = InetAddress.getByAddress(a.getAddress());
        String name = bare.getCanonicalHostName().toLowerCase(Locale.ROOT);
        quiet &= !name.startsWith(first.toLowerCase(Locale.ROOT)) && !name.startsWith(brief.toLowerCase(Locale.ROOT));
      }
    }
    check("reverse lookups of the Mac's addresses name nobody", quiet);

    // A host the person who launched named (--network-host's target) is theirs to look up.
    Net.hostMap.put("api.example.test", InetSocketAddress.createUnresolved(brief + ".LOCAL", 80));
    check("a --network-host target is looked up", HostNames.kind(brief + ".local") == HostNames.Kind.OPEN
        && HostNames.asked(brief).equals(brief + "."));
    System.exit(ok ? 0 : 1);
  }

  private static String command(String... command) throws Exception {
    return new String(new ProcessBuilder(command).start().getInputStream().readAllBytes()).trim();
  }

  private static List<String> searchDomains() throws Exception {
    return Files.readAllLines(Path.of("/etc/resolv.conf")).stream()
        .filter(l -> l.startsWith("search ") || l.startsWith("domain "))
        .flatMap(l -> Arrays.stream(l.split("\\s+")).skip(1)).toList();
  }

  private static boolean unknown(String name) {
    try {
      InetAddress.getAllByName(name);
      return false;
    } catch (UnknownHostException e) {
      return true;
    }
  }

  private static boolean loopback(InetAddress[] addresses) {
    return addresses.length > 0 && Arrays.stream(addresses).allMatch(InetAddress::isLoopbackAddress);
  }

  private static void check(String what, boolean passed) {
    System.out.println((passed ? "ok   " : "FAIL ") + what);
    ok &= passed;
  }
}
