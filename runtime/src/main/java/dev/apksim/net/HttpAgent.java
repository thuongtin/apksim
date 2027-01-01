package dev.apksim.net;

import dev.apksim.AppProperties;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URLConnection;

/**
 * The name an app's HttpURLConnection gives itself: {@code http.agent}, as Android's does, where the JDK's says
 * {@code Java/24.0.2}. docs/internals/network.md "HttpURLConnection's User-Agent".
 */
final class HttpAgent {
  private HttpAgent() {}

  /**
   * What the JDK's client sends for a request without a User-Agent, set once, by the first connection: it is no request
   * property then, so an app does not find one it did not set, and one it adds is the only one.
   */
  private static final String DEFAULT = write(agent());

  static URLConnection named(URLConnection c) {
    if (!(c instanceof HttpURLConnection)) return c;
    if (!platform(c)) return c;  // a class of the app's, which names itself
    String agent = agent();
    if (agent != null && !agent.equals(DEFAULT)) c.setRequestProperty("User-Agent", agent);  // the app set another
    return c;
  }

  /** Whether C is the JDK's connection or apksim's, not one of a class the app brings. */
  static boolean platform(URLConnection c) {
    String type = c.getClass().getName();
    return type.startsWith("sun.net.") || type.startsWith("dev.apksim.net.");
  }

  /** Null in a JVM without Android's classes, as the network checks run this package in: there the JDK's own name is sent. */
  private static String agent() {
    try {
      return AppProperties.getProperty("http.agent");
    } catch (NoClassDefFoundError noAndroid) {
      return null;
    }
  }

  /** AGENT, or null where the JDK does not let it be written: then every connection has the property. */
  private static String write(String agent) {
    if (agent == null) return null;
    try {
      // A static final field, which only the JDK's own Unsafe writes; java.lang is open to apksim (dex/ArtFields).
      Method open = Module.class.getDeclaredMethod("implAddOpensToAllUnnamed", String.class);
      open.setAccessible(true);
      open.invoke(Object.class.getModule(), "jdk.internal.misc");
      Class<?> type = Class.forName("jdk.internal.misc.Unsafe");
      Object unsafe = type.getMethod("getUnsafe").invoke(null);
      Field field = Class.forName("sun.net.www.protocol.http.HttpURLConnection").getDeclaredField("userAgent");  // and initialized
      Object base = type.getMethod("staticFieldBase", Field.class).invoke(unsafe, field);
      long offset = (long) type.getMethod("staticFieldOffset", Field.class).invoke(unsafe, field);
      type.getMethod("putReferenceVolatile", Object.class, long.class, Object.class).invoke(unsafe, base, offset, agent);
      return agent;
    } catch (ReflectiveOperationException | RuntimeException e) {
      return null;
    }
  }
}
