package dev.apksim.slotprobe;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.Application;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Properties;
import java.util.function.Supplier;

/** Record observations inside the app, including a read through an already loaded JNI library. */
public final class Probe extends Activity {
  private static native String density();
  private final Handler loop = new Handler();
  private final Properties values = new Properties();
  private long due;

  private static String read(Supplier<String> get) {
    try {
      String s = get.get();
      return s == null ? "null" : s.equals(Build.UNKNOWN) ? "unknown" : "present";
    } catch (SecurityException denied) {
      return "denied";
    }
  }

  /** The serial as app code reads it before there is a Context. */
  public static final class App extends Application {
    static final String EARLY = read(Build::getSerial);
  }

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    System.loadLibrary("density");
    long now = SystemClock.elapsedRealtime();
    values.setProperty("start", "" + now);
    values.setProperty("boot", "" + (System.currentTimeMillis() - now));
    values.setProperty("count", "" + Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1));
    values.setProperty("id", Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID));
    values.setProperty("uid", "" + android.os.Process.myUid());
    values.setProperty("appUid", "" + getApplicationInfo().uid);
    // The shared-slot case deliberately outlasts a fixed 600 ms sampling delay.
    due = now + (new File(getFilesDir(), "seed").isFile() ? 1000 : 150);
    getSystemService(AlarmManager.class).setExact(AlarmManager.ELAPSED_REALTIME, due, "slot",
        () -> values.setProperty("alarm", "" + (SystemClock.elapsedRealtime() - due)), loop);
    sample();
  }

  private void sample() {
    try {
      if (new File(getFilesDir(), "start-reader").delete()) startService(new Intent(this, Reader.class));
      TelephonyManager t = getSystemService(TelephonyManager.class);
      values.setProperty("ids", String.join(",", read(t::getImei), read(() -> t.getImei(0)),
          read(t::getDeviceId), read(() -> t.getDeviceId(0)), read(t::getSubscriberId),
          read(t::getSimSerialNumber), read(Build::getSerial), read(t::getPrimaryImei), read(t::getMeid), read(() -> t.getMeid(0))));
      values.setProperty("early", App.EARLY);
      String java = (String) Class.forName("android.os.SystemProperties").getMethod("get", String.class)
          .invoke(null, "ro.sf.lcd_density");
      values.setProperty("dpi", getResources().getDisplayMetrics().densityDpi + "," + java + "," + density());
      values.setProperty("time", SystemClock.elapsedRealtime() + "," + SystemClock.uptimeMillis()
          + "," + SystemClock.elapsedRealtimeNanos());
      File tmp = new File(getFilesDir(), "probe.tmp");
      try (FileOutputStream out = new FileOutputStream(tmp)) { values.store(out, null); }
      if (!tmp.renameTo(new File(getFilesDir(), "probe"))) throw new IllegalStateException("rename");
      loop.postDelayed(this::sample, 100);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** Report from the declared service after its own host loop has had time to checkpoint. */
  public static final class Reader extends Service {
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
      super.onCreate();
      new Handler().postDelayed(() -> {
        String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        String result = android.os.Process.myPid() + ":" + id;
        File tmp = new File(getFilesDir(), "reader.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
          out.write(result.getBytes("UTF-8"));
        } catch (java.io.IOException e) {
          throw new IllegalStateException(e);
        }
        if (!tmp.renameTo(new File(getFilesDir(), "reader"))) throw new IllegalStateException("rename");
      }, 750);
    }
  }

  @Override public void onDestroy() {
    loop.removeCallbacksAndMessages(null);
    super.onDestroy();
  }
}
