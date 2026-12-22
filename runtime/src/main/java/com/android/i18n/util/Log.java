package com.android.i18n.util;

/**
 * apksim's copy of the i18n module's Log (ahead of the framework's on the class path): the framework's writes to liblog
 * with a native of its own that is not here, so a warning was an UnsatisfiedLinkError. This one writes to logcat, under
 * the tag the native uses.
 */
public class Log {
  private static final String TAG = "Log";

  private Log() {}

  public static void e(String msg, Throwable e) {
    log(android.util.Log.ERROR, msg, e);
  }

  public static void w(String msg) {
    w(msg, null);
  }

  public static void w(String msg, Throwable e) {
    log(android.util.Log.WARN, msg, e);
  }

  private static void log(int priority, String msg, Throwable th) {
    if (msg == null) throw new NullPointerException("Log needs a message");
    android.util.Log.println(priority, TAG, msg);
    if (th != null) android.util.Log.println(priority, TAG, android.util.Log.getStackTraceString(th));
  }
}
