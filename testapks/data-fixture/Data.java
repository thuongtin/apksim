package dev.apksim.datafixture;

import android.app.Activity;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.telephony.TelephonyManager;
import android.util.Base64;
import java.io.File;
import java.io.FileOutputStream;
import java.security.KeyStore;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/**
 * Keeps one random word in SharedPreferences, in SQLite and encrypted with an AndroidKeyStore key, as an app keeps a
 * sign-in. Its first start makes them; each start says in files/report.json what it reads and which phone it is on.
 */
public final class Data extends Activity {
  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    JSONObject said = new JSONObject();
    try {
      SharedPreferences prefs = getSharedPreferences("session", 0);
      SQLiteDatabase db = openOrCreateDatabase("session.db", MODE_ENABLE_WRITE_AHEAD_LOGGING, null);
      KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
      keys.load(null);
      boolean first = !prefs.contains("word") && !keys.containsAlias("session");
      if (first) {
        String word = UUID.randomUUID().toString();
        db.execSQL("CREATE TABLE session(word TEXT)");
        db.execSQL("INSERT INTO session VALUES(?)", new Object[] {word});
        KeyGenerator maker = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        maker.init(new KeyGenParameterSpec.Builder("session", KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, maker.generateKey());
        byte[] secret = cipher.doFinal(word.getBytes("UTF-8"));
        prefs.edit().putString("word", word).putString("iv", Base64.encodeToString(cipher.getIV(), 2))
            .putString("secret", Base64.encodeToString(secret, 2)).commit();
      }
      said.put("first", first);
      said.put("prefs", prefs.getString("word", null));
      try (Cursor c = db.rawQuery("SELECT word FROM session", null)) {
        said.put("sqlite", c.moveToFirst() ? c.getString(0) : null);
      }
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, (SecretKey) keys.getKey("session", null),
          new GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), 2)));
      said.put("keystore", new String(cipher.doFinal(Base64.decode(prefs.getString("secret", ""), 2)), "UTF-8"));
      said.put("androidId", Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID));
      Class<?> properties = Class.forName("android.os.SystemProperties");
      for (String name : new String[] {"ro.serialno", "ro.product.model", "ro.build.fingerprint"}) {
        said.put(name, properties.getMethod("get", String.class).invoke(null, name));
      }
      TelephonyManager phone = getSystemService(TelephonyManager.class);
      said.put("sim", phone.getSimOperator() + " " + phone.getSimOperatorName() + " " + phone.getSimCountryIso());
      said.put("network", phone.getNetworkOperator() + " " + phone.getNetworkOperatorName());
      said.put("carrierId", phone.getSimCarrierId());
      said.put("installed", getPackageManager().getPackageInfo(getPackageName(), 0).firstInstallTime);
    } catch (Throwable e) {
      try {
        said.put("error", e.toString());
      } catch (org.json.JSONException never) {
        throw new AssertionError(never);
      }
    }
    try {
      File part = new File(getFilesDir(), "report.new");
      try (FileOutputStream out = new FileOutputStream(part)) {
        out.write(said.toString().getBytes("UTF-8"));
      }
      part.renameTo(new File(getFilesDir(), "report.json"));
    } catch (java.io.IOException e) {
      throw new RuntimeException(e);
    }
  }
}
