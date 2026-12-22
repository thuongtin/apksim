package dev.apksim;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.Predicate;

/**
 * Where the browser comes back to (RFC 8252 section 7.3): one address on this Mac's loopback, listening only while a
 * sign-in is in the browser. The answer goes to the sign-in only if it carries that visit's state.
 */
final class LoopbackRedirect implements AutoCloseable {
  private static final int WAIT_MILLIS = 10 * 60 * 1000;
  private static final int MAX_LINE = 16 << 10;

  private final ServerSocket socket;
  private final URI address;
  private final Semaphore room = new Semaphore(16);

  /** {@code registered}: the client's own addresses, the first with a free port; none registered takes any port. */
  LoopbackRedirect(List<URI> registered) throws IOException {
    InetAddress here = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    if (registered.isEmpty()) {
      socket = new ServerSocket(0, 16, here);
      socket.setSoTimeout(WAIT_MILLIS);
      address = URI.create("http://127.0.0.1:" + socket.getLocalPort() + "/");
      return;
    }
    ServerSocket s = null;
    URI at = null;
    for (URI u : registered) {
      try {
        s = new ServerSocket(u.getPort(), 16, here);
        at = u;
        break;
      } catch (IOException e) {
        // in use, by another instance's sign-in for one: the next
      }
    }
    if (s == null) throw new IOException("the ports of all redirect_uris are in use");
    socket = s;
    socket.setSoTimeout(WAIT_MILLIS);
    address = at;
  }

  String address() {
    return address.toString();
  }

  /**
   * {@code answer}: given each request's query, says whether it was the sign-in's; the first that is ends the listening.
   * {@code late}: nothing came for {@link #WAIT_MILLIS}, in the Mac's time, not the app's.
   */
  void listen(Predicate<Map<String, String>> answer, Runnable late) {
    Thread t = new Thread(() -> {
      while (!socket.isClosed()) {
        try {
          Socket c = socket.accept();
          if (!room.tryAcquire()) {
            c.close();
            continue;
          }
          // Each on its own: a browser opens connections ahead that never say anything.
          Thread one = new Thread(() -> {
            try (c) {
              serve(c, answer);
            } catch (IOException e) {
              // the browser went away
            } finally {
              room.release();
            }
          }, "apksim-google-redirect");
          one.setDaemon(true);
          one.start();
        } catch (SocketTimeoutException e) {
          close();
          late.run();
        } catch (IOException e) {
          // closed: the sign-in ended
        }
      }
    }, "apksim-google-redirect");
    t.setDaemon(true);
    t.start();
  }

  private void serve(Socket c, Predicate<Map<String, String>> answer) throws IOException {
    c.setSoTimeout(5000);
    BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1));
    String[] line = line(in).split(" ");
    String host = "";
    for (int i = 0; i < 100; i++) {
      String h = line(in);
      if (h.isEmpty()) break;
      if (h.regionMatches(true, 0, "Host:", 0, 5)) host = h.substring(5).trim();
    }
    String path = address.getRawPath().isEmpty() ? "/" : address.getRawPath();
    String target = line.length == 3 ? line[1] : "";
    int q = target.indexOf('?');
    boolean ours = line[0].equals("GET") && host.equals(address.getRawAuthority()) && q >= 0 && target.substring(0, q).equals(path);
    if (ours && answer.test(query(target.substring(q + 1)))) {
      reply(c, "200 OK", "Back to the app", "This part is done. Close this page and go back to the app.");
      close();
    } else {
      reply(c, "404 Not Found", "Nothing here", "This is not the answer to a sign-in that is waiting.");
    }
  }

  private static void reply(Socket c, String status, String title, String text) throws IOException {
    byte[] body = ("<!doctype html><meta charset=utf-8><title>" + title + "</title><p style=\"font:16px system-ui;margin:3em\">" + text)
        .getBytes(StandardCharsets.UTF_8);
    c.getOutputStream().write(("HTTP/1.1 " + status + "\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length
        + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    c.getOutputStream().write(body);
    c.getOutputStream().flush();
  }

  private static String line(BufferedReader in) throws IOException {
    StringBuilder b = new StringBuilder();
    for (int ch; (ch = in.read()) >= 0 && ch != '\n'; ) {
      if (b.length() >= MAX_LINE) throw new IOException("a line over " + MAX_LINE);
      if (ch != '\r') b.append((char) ch);
    }
    return b.toString();
  }

  static Map<String, String> query(String q) {
    Map<String, String> out = new HashMap<>();
    for (String p : q.split("&")) {
      int eq = p.indexOf('=');
      if (eq <= 0) continue;
      try {
        // The first of a name counts: a second one is not an answer Google gives.
        out.putIfAbsent(URLDecoder.decode(p.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(p.substring(eq + 1), StandardCharsets.UTF_8));
      } catch (IllegalArgumentException e) {
        // not an encoding: not an answer
      }
    }
    return out;
  }

  @Override
  public void close() {
    try {
      socket.close();
    } catch (IOException e) {
      // closed all the same
    }
  }
}
