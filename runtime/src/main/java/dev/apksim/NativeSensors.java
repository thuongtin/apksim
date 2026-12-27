package dev.apksim;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.robolectric.RuntimeEnvironment;

/** The sensors of native code (native/sensors.c, libandroid's ASensor*): those of {@link Sensors}, by their handles. */
final class NativeSensors {
  private NativeSensors() {}

  private static final int BAD_VALUE = -22, PERMISSION_DENIED = -1;
  private static final Map<Long, Queue> QUEUES = new ConcurrentHashMap<>();
  private static Handler handler;

  /** An event of the queue `id`, `ageNs` old. */
  private static native void event(long id, int handle, int type, long ageNs, float[] values, int accuracy);

  private record Queue(long id) implements SensorEventListener {
    @Override
    public void onSensorChanged(SensorEvent e) {
      long age = Math.max(0, SystemClock.elapsedRealtimeNanos() - e.timestamp);
      event(id, e.sensor.getHandle(), e.sensor.getType(), age, e.values, e.accuracy);
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
  }

  private static List<Sensor> sensors() {
    SensorManager m = (SensorManager) RuntimeEnvironment.getApplication().getSystemService(Context.SENSOR_SERVICE);
    return m.getSensorList(Sensor.TYPE_ALL);
  }

  private static Sensor sensor(int handle) {
    for (Sensor s : sensors()) if (s.getHandle() == handle) return s;
    return null;
  }

  /** The sensors this app may use, a line each. */
  static String list() {
    StringBuilder b = new StringBuilder();
    for (Sensor s : sensors()) {
      b.append(s.getHandle()).append('\t').append(s.getType()).append('\t').append(s.getMinDelay()).append('\t')
          .append(s.getReportingMode()).append('\t').append(s.isWakeUpSensor() ? 1 : 0).append('\t')
          .append(Float.floatToRawIntBits(s.getResolution())).append('\t').append(s.getName()).append('\t')
          .append(s.getVendor()).append('\t').append(s.getStringType()).append('\n');
    }
    return b.toString();
  }

  private static synchronized Handler handler() {
    if (handler == null) {
      HandlerThread t = new HandlerThread("NativeSensors");
      t.setDaemon(true);
      t.start();
      handler = new Handler(t.getLooper());
    }
    return handler;
  }

  /** Starts a sensor for a queue, or gives one that runs another rate (onlyRunning: refuses one that does not). */
  static int enable(long id, int handle, int periodUs, boolean onlyRunning) {
    Sensor s = sensor(handle);
    if (s == null || periodUs < 0) return BAD_VALUE;
    Queue q = QUEUES.computeIfAbsent(id, Queue::new);
    synchronized (q) {
      boolean runs = Sensors.registered(q, s);
      if (onlyRunning && !runs) return BAD_VALUE;
      if (runs) Sensors.unregister(q, s);
      int rate = periodUs <= SensorManager.SENSOR_DELAY_NORMAL ? 0 : periodUs;  // the smallest numbers are names of rates in Java
      try {
        return Sensors.register(q, s, rate, handler()) ? 0 : BAD_VALUE;
      } catch (SecurityException e) {
        // Faster than 200 Hz without HIGH_SAMPLING_RATE_SENSORS: the service refuses a debuggable app and slows down others.
        int flags = RuntimeEnvironment.getApplication().getApplicationInfo().flags;
        if ((flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return PERMISSION_DENIED;
        return Sensors.register(q, s, 5000, handler()) ? 0 : BAD_VALUE;
      }
    }
  }

  static int disable(long id, int handle) {
    Queue q = QUEUES.get(id);
    Sensor s = sensor(handle);
    if (q == null || s == null) return BAD_VALUE;
    synchronized (q) {
      if (!Sensors.registered(q, s)) return BAD_VALUE;
      Sensors.unregister(q, s);
    }
    return 0;
  }

  static void destroy(long id) {
    Queue q = QUEUES.remove(id);
    if (q == null) return;
    synchronized (q) {
      Sensors.unregister(q, null);
    }
  }
}
