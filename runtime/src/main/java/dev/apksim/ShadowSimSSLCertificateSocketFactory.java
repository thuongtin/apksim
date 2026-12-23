package dev.apksim;

import android.net.SSLCertificateSocketFactory;
import android.net.SSLSessionCache;
import android.util.Log;
import dev.apksim.net.Net;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.util.reflector.Accessor;
import org.robolectric.util.reflector.ForType;
import org.robolectric.util.reflector.Reflector;

/**
 * android.net.SSLCertificateSocketFactory over the JDK's TLS. The framework's makes its sockets with Conscrypt's context
 * and casts each to Conscrypt's class: here no provider has that context's name, so the app's trust and key managers were
 * dropped for the default factory's, and every createSocket ended in ClassCastException. The app's settings are the
 * framework's own fields; this makes the sockets, with the same checks: a secure factory's socket made for a host name
 * has shaken hands and had the name checked when it is returned, one made for an address, or not connected, has not.
 */
@Implements(SSLCertificateSocketFactory.class)
public class ShadowSimSSLCertificateSocketFactory {
  private static final String TAG = "SSLCertificateSocketFactory";

  @RealObject private SSLCertificateSocketFactory real;

  private Fields fields() {
    return Reflector.reflector(Fields.class, real);
  }

  @Implementation
  protected SSLSocketFactory makeSocketFactory(KeyManager[] keyManagers, TrustManager[] trustManagers) {
    try {
      SSLContext context = SSLContext.getInstance("TLS");
      context.init(keyManagers, fields().getSecure() ? trustManagers : new TrustManager[] {new TrustAll()}, null);
      return context.getSocketFactory();
    } catch (GeneralSecurityException e) {
      Log.wtf(TAG, e);
      return (SSLSocketFactory) SSLSocketFactory.getDefault();  // as the framework's
    }
  }

  @Implementation
  protected Socket createSocket(Socket k, String host, int port, boolean close) throws IOException {
    return named(fields().getDelegate().createSocket(k, host, port, close), host);
  }

  @Implementation
  protected Socket createSocket() throws IOException {
    return configured(fields().getDelegate().createSocket());
  }

  @Implementation
  protected Socket createSocket(InetAddress addr, int port, InetAddress localAddr, int localPort) throws IOException {
    return configured(fields().getDelegate().createSocket(addr, port, localAddr, localPort));
  }

  @Implementation
  protected Socket createSocket(InetAddress addr, int port) throws IOException {
    return configured(fields().getDelegate().createSocket(addr, port));
  }

  @Implementation
  protected Socket createSocket(String host, int port, InetAddress localAddr, int localPort) throws IOException {
    return named(fields().getDelegate().createSocket(host, port, localAddr, localPort), host);
  }

  @Implementation
  protected Socket createSocket(String host, int port) throws IOException {
    return named(fields().getDelegate().createSocket(host, port), host);
  }

  /** What the factory was told, on a socket that has not shaken hands. NPN and channel ids are not in the JDK's TLS. */
  private SSLSocket configured(Socket made) {
    SSLSocket s = (SSLSocket) made;
    byte[] alpn = fields().getAlpnProtocols();
    if (alpn != null) {
      SSLParameters p = s.getSSLParameters();
      p.setApplicationProtocols(names(alpn));
      s.setSSLParameters(p);
    }
    return s;
  }

  private Socket named(Socket made, String host) throws IOException {
    SSLSocket s = configured(made);
    if (!fields().getSecure()) return s;
    int timeout = fields().getHandshakeTimeoutMillis();
    int before = s.getSoTimeout();
    try {
      if (timeout > 0) s.setSoTimeout(timeout);
      Net.startHandshake(s);
    } catch (IOException e) {
      try {
        s.close();  // as Conscrypt's does, and the caller has no socket to close; the JDK's stays open after a timeout
      } catch (IOException closing) {
        e.addSuppressed(closing);
      }
      throw e;
    }
    verifyHostname(s, host);  // a wrong name leaves it open, as the framework's does
    if (timeout > 0) s.setSoTimeout(before);
    return s;
  }

  /** The protocols of a list in which each has its length before it. */
  private static String[] names(byte[] list) {
    List<String> names = new ArrayList<>();
    for (int i = 0; i < list.length; i += 1 + (list[i] & 0xff)) {
      names.add(new String(list, i + 1, list[i] & 0xff, StandardCharsets.ISO_8859_1));  // the JDK's charset for them
    }
    return names.toArray(new String[0]);
  }

  @Implementation
  protected static void verifyHostname(Socket socket, String hostname) throws IOException {
    if (!(socket instanceof SSLSocket)) throw new IllegalArgumentException("Attempt to verify non-SSL socket");
    SSLSocket ssl = (SSLSocket) socket;
    Net.startHandshake(ssl);
    SSLSession session = ssl.getSession();
    if (session == null) throw new SSLException("Cannot verify SSL socket without session");
    if (!verified(hostname, session)) throw new SSLPeerUnverifiedException("Cannot verify hostname: " + hostname);
  }

  /** The app's default verifier, else Android's: the JDK's own default refuses every name, as it is asked only after a mismatch. */
  private static boolean verified(String host, SSLSession session) {
    HostnameVerifier v = HttpsURLConnection.getDefaultHostnameVerifier();
    return v.getClass().getName().equals("javax.net.ssl.HttpsURLConnection$DefaultHostnameVerifier")
        ? com.android.okhttp.internal.tls.OkHostnameVerifier.INSTANCE.verify(Net.nameInCertificate(host), session) : v.verify(host, session);
  }

  private static SSLSocket own(Socket socket) {
    if (socket instanceof SSLSocket) return (SSLSocket) socket;
    throw new IllegalArgumentException("Socket not created by this factory: " + socket);
  }

  @Implementation
  protected byte[] getNpnSelectedProtocol(Socket socket) {
    own(socket);
    return null;  // as Conscrypt's, which no longer has NPN
  }

  @Implementation
  protected byte[] getAlpnSelectedProtocol(Socket socket) {
    String chosen = own(socket).getApplicationProtocol();
    return chosen == null || chosen.isEmpty() ? null : chosen.getBytes(StandardCharsets.ISO_8859_1);
  }

  @Implementation
  protected void setUseSessionTickets(Socket socket, boolean useSessionTickets) {
    own(socket);  // the JDK's client asks for tickets by itself (ShadowSimSSLSockets)
  }

  /** The name the handshake sends (SNI). An address is no such name, and Conscrypt sends none for it either. */
  @Implementation
  protected void setHostname(Socket socket, String hostName) {
    SSLSocket s = own(socket);
    List<SNIServerName> names = List.of();
    try {
      if (hostName != null && hostName.indexOf('.') > 0 && !android.net.InetAddresses.isNumericAddress(hostName)) {
        names = List.of(new SNIHostName(hostName));
      }
    } catch (IllegalArgumentException e) {
      // not a host name
    }
    SSLParameters p = s.getSSLParameters();
    p.setServerNames(names);
    s.setSSLParameters(p);
  }

  @Implementation
  protected void setSoWriteTimeout(Socket socket, int writeTimeoutMilliseconds) throws SocketException {
    own(socket);  // the JDK's sockets have none
  }

  /**
   * getInsecure's: trusts every chain. An extended one, as the JDK adds checks of its own to a plain X509TrustManager. Such a
   * one is left the name to check when the socket's user asked for that: HttpsURLConnection does, and Android's checks it.
   */
  private static final class TrustAll extends X509ExtendedTrustManager {
    @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    @Override public void checkClientTrusted(X509Certificate[] chain, String type) {}
    @Override public void checkServerTrusted(X509Certificate[] chain, String type) {}
    @Override public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket) {}
    @Override public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket) throws CertificateException {
      if (socket instanceof SSLSocket s) checkName(chain, s.getSSLParameters(), s.getHandshakeSession());
    }
    @Override public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine) {}
    @Override public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine) throws CertificateException {
      checkName(chain, engine.getSSLParameters(), engine.getHandshakeSession());
    }

    private static void checkName(X509Certificate[] chain, SSLParameters asked, SSLSession session) throws CertificateException {
      if (!"HTTPS".equalsIgnoreCase(asked.getEndpointIdentificationAlgorithm())) return;
      String host = session.getPeerHost();
      if (host == null || !com.android.okhttp.internal.tls.OkHostnameVerifier.INSTANCE.verify(Net.nameInCertificate(Net.ascii(host)), chain[0])) {
        throw new CertificateException("Hostname " + host + " not verified");
      }
    }
  }

  @ForType(SSLCertificateSocketFactory.class)
  interface Fields {
    SSLSocketFactory getDelegate();

    @Accessor("mSecure")
    boolean getSecure();

    @Accessor("mAlpnProtocols")
    byte[] getAlpnProtocols();

    @Accessor("mHandshakeTimeoutMillis")
    int getHandshakeTimeoutMillis();
  }

  /**
   * SSLSessionCache.install gives a context's sessions a file to outlive the process in. It refuses a context that is not
   * Conscrypt's, which every one is on a device and none is here. The JDK's sessions live as long as the process.
   */
  @Implements(SSLSessionCache.class)
  public static class ShadowSimSSLSessionCache {
    @Implementation
    protected static void install(SSLSessionCache cache, SSLContext context) {
      context.getClientSessionContext();  // null throws, as there
    }
  }
}
