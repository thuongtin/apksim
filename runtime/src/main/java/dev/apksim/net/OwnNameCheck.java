package dev.apksim.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Checks what an app under --no-network gets for InetAddress.getLocalHost() (scripts/check-no-network.sh runs it in the
 * launcher's own profile, preloads and flags): loopback, as on a device, and an address a server and its client in the
 * app can meet at. Prints no address and no name. Exits 1 if any check fails.
 */
public final class OwnNameCheck {
  public static void main(String[] args) throws Exception {
    InetAddress own = InetAddress.getLocalHost();
    boolean ok = check("getLocalHost is loopback", own.isLoopbackAddress());
    boolean met = false;
    try (ServerSocket server = new ServerSocket(0, 1, own); Socket client = new Socket()) {
      client.connect(new InetSocketAddress(own, server.getLocalPort()), 3000);
      met = true;
    } catch (java.io.IOException e) {
      System.out.println("  " + e.getClass().getSimpleName());
    }
    ok &= check("a server on getLocalHost is reached", met);
    System.exit(ok ? 0 : 1);
  }

  private static boolean check(String what, boolean ok) {
    System.out.println((ok ? "ok   " : "FAIL ") + what);
    return ok;
  }
}
