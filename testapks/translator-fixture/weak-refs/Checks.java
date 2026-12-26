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

  static String check(boolean runtime) throws Exception {
    ReferenceQueue<Object> q = new ReferenceQueue<>();
    WeakReference<?>[] refs = make(q);
    if (!runtime) {
      collect();
      if (!state(refs).equals("+++-")) return "after the JVM's own collection: " + state(refs) + ", expected +++-\n";
    }
    if (runtime) Runtime.getRuntime().gc();
    else System.gc();
    if (!state(refs).equals("----")) return "after the app's collection: " + state(refs) + ", expected ----\n";
    return q.remove(2000) == null || q.remove(2000) == null ? "the queue did not get both references\n" : "";
  }

  public static String run() throws Exception {
    return check(false) + check(true);
  }
}
