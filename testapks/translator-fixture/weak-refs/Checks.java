package fixture;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;

/** What only a weak reference holds stays while the app launches, until the app itself asks for a collection. */
public class Checks {
  static final class Tagged extends WeakReference<Object> {
    final String tag;

    Tagged(Object o, ReferenceQueue<Object> q, String tag) {
      super(o, q);
      this.tag = tag;
    }
  }

  static WeakReference<?>[] make(ReferenceQueue<Object> q) {
    return new WeakReference<?>[] {
      new WeakReference<>(new Object()), new WeakReference<>(new Object(), q), new Tagged(new Object(), q, "t"),
      new WeakReference<>(null)
    };
  }

  static String state(WeakReference<?>[] refs) {
    StringBuilder s = new StringBuilder();
    for (WeakReference<?> r : refs) s.append(r.get() == null ? '-' : '+');
    return s.toString();
  }

  /** A collection the app did not ask for: this call is not in translated code. */
  static void collect() throws Exception {
    Object bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getMemoryMXBean").invoke(null);
    Class.forName("java.lang.management.MemoryMXBean").getMethod("gc").invoke(bean);
  }

  /** dev.apksim.LaunchRefs, by reflection: the host's part of a launch, which no translated call makes. */
  static void launch(String method, Object... now) throws Exception {
    java.lang.reflect.Method m = Class.forName("dev.apksim.LaunchRefs")
        .getDeclaredMethod(method, now.length == 0 ? new Class<?>[0] : new Class<?>[] {long.class});
    m.setAccessible(true);
    m.invoke(null, now);
  }

  static String check(boolean runtime) throws Exception {
    launch("start");
    ReferenceQueue<Object> q = new ReferenceQueue<>();
    WeakReference<?>[] refs = make(q);
    collect();
    if (!state(refs).equals("+++-")) return "after the JVM's own collection: " + state(refs) + ", expected +++-\n";
    if (runtime) Runtime.getRuntime().gc();
    else System.gc();
    if (!state(refs).equals("----")) return "after the app's collection: " + state(refs) + ", expected ----\n";
    if (q.remove(2000) == null || q.remove(2000) == null) return "the queue did not get both references\n";
    // The launch goes on after the app's collection: what is referred to from here on is held again.
    refs = make(null);
    collect();
    return state(refs).equals("+++-") ? "" : "made after the app's collection: " + state(refs) + ", expected +++-\n";
  }

  /** The launch ends with its time (60 s, 10 s after the first frame), and then nothing is held. */
  static String over(boolean firstFrame) throws Exception {
    launch("start");
    WeakReference<?>[] refs = make(null);
    if (firstFrame) launch("firstFrame");
    long seconds = firstFrame ? 9 : 59;
    launch("tick", System.nanoTime() + seconds * 1_000_000_000L);
    collect();
    if (!state(refs).equals("+++-")) return "before the launch's time is up: " + state(refs) + ", expected +++-\n";
    launch("tick", System.nanoTime() + (seconds + 2) * 1_000_000_000L);
    WeakReference<?> later = make(null)[0]; // Made in its own frame, so no register here keeps it alive.
    collect();
    if (!state(refs).equals("----")) return "after the launch: " + state(refs) + ", expected ----\n";
    return later.get() == null ? "" : "a reference made after the launch was held\n";
  }

  /** Past its bound a launch holds no more, and keeps what it has. */
  static String full() throws Exception {
    launch("start");
    WeakReference<?> first = make(null)[0];
    Object same = new Object();
    for (int i = 0; i < 1 << 16; i++) new WeakReference<>(same);
    WeakReference<?> past = make(null)[0];
    collect();
    launch("release");
    if (first.get() == null) return "the first reference went with a launch that was full\n";
    return past.get() != null ? "a reference past the bound was held\n" : "";
  }

  public static String run() throws Exception {
    return check(false) + check(true) + over(false) + over(true) + full();
  }
}
