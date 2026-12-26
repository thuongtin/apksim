package dev.apksim.launchrefs;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.lang.ref.WeakReference;

/**
 * An object that only a WeakReference reaches, made as the app starts: it stays through the launch's collections, also
 * after the still screen's idle trim, and goes once the launch is over and the screen still; one made after the launch
 * goes as usual. Allocations force the young collections; the app never asks for one. The check of the early one after the
 * launch allocates nothing: it is in the old generation, so only a full collection of the host's own clears it.
 */
public class Main extends Activity {
  private static volatile Object sink;

  private static WeakReference<Object> make() {
    return new WeakReference<>(new Object());
  }

  private static void report(String when, WeakReference<Object> ref) {
    for (int i = 0; i < 4096; i++) sink = new byte[64 * 1024];
    Log.i("launchrefs", when + ": " + (ref.get() != null ? "held" : "gone"));
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    WeakReference<Object> early = make();
    Handler main = new Handler(Looper.getMainLooper());
    main.postDelayed(() -> report("at 1 s", early), 1000);
    main.postDelayed(() -> report("after the idle trim", early), 7000);
    main.postDelayed(() -> {
      Log.i("launchrefs", "the early one after the launch: " + (early.get() != null ? "held" : "gone"));
      report("one made after the launch", make());
      System.exit(0);
    }, 18000);
  }
}
