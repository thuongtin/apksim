package dev.apksim.net;

import dev.apksim.HostOs;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.net.IDN;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Java's side of the rule for this Mac's names (native/bionic_names.c, which native lookups follow too): in a JVM that
 * runs an app on a Mac, NetResolver refuses those names and asks a name of one label as it is. A host the person who
 * launched named (--network-host's target, a proxy property) is theirs to look up.
 */
final class HostNames {
  /** The launcher sets it for the JVM that runs an app, not for its other commands (beam, serve). */
  private static final boolean ON = Boolean.getBoolean("apksim.hideHostNames") && HostOs.MAC;

  enum Kind { OPEN, HIDDEN, HOST_NAME }

  /**
   * The name to classify and then look up. One written outside ASCII goes in its xn-- form, as Android's
   * HttpURLConnection (OkHttp) sends it, where the JDK's client hands it on as written: so the Mac's resolver never sees
   * the spelling, which it might read as one of its own names. A name with no such form does not exist.
   */
  static String ascii(String host) throws UnknownHostException {
    if (!ON || configured(host) || host.chars().allMatch(c -> c < 128)) return host;
    try {
      return IDN.toASCII(host);
    } catch (IllegalArgumentException e) {
      throw new UnknownHostException(host);
    }
  }

  /** HOST_NAME is the one InetAddress.getLocalHost() looks up, which has to be answered (NetResolver). */
  static Kind kind(String host) {
    if (!ON || configured(host)) return Kind.OPEN;
    return Kind.values()[privateName(host)];
  }

  /** The name to hand the Mac's resolver: with a dot after a single label, so that it adds no search domain. */
  static String asked(String host) {
    if (!ON || configured(host) || host.indexOf('.') >= 0 || host.indexOf(':') >= 0
        || host.chars().noneMatch(Character::isLetter)) {
      return host;
    }
    return host + ".";
  }

  /** A link-local address's reverse name is asked of multicast DNS, where the Mac itself answers. */
  static boolean noReverse(java.net.InetAddress a) {
    return ON && a.isLinkLocalAddress();
  }

  private static boolean configured(String host) {
    String h = host.toLowerCase(Locale.ROOT);
    for (InetSocketAddress to : Net.hostMap.values()) if (to.getHostString().toLowerCase(Locale.ROOT).equals(h)) return true;
    for (String p : new String[] {"http.proxyHost", "https.proxyHost", "socksProxyHost"}) {
      if (h.equals(System.getProperty(p, "").toLowerCase(Locale.ROOT))) return true;
    }
    return false;
  }

  private static int privateName(String host) {
    try (Arena a = Arena.ofConfined()) {
      return (int) Native.PRIVATE.invokeExact(a.allocateFrom(host));
    } catch (Throwable e) {
      throw new IllegalStateException("[apksim] cannot check a host name (work/runtime/libelfloader)", e);
    }
  }

  /** Bound on the first lookup, not at startup. */
  private static final class Native {
    static final MethodHandle PRIVATE = Linker.nativeLinker().downcallHandle(
        SymbolLookup.libraryLookup(HostOs.runtimeLib("libelfloader"), Arena.global()).find("apksim_private_name").orElseThrow(),
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
  }
}
