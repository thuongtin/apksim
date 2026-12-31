package dev.apksim.medianet;

import android.app.Application;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaPlayer;
import android.os.Process;
import android.os.storage.StorageManager;

/**
 * Asks, before apksim has the Application, for what needs a Context then: $MEDIA_URL from the constructor, where the
 * permission still counts, a media resource from there, and the app's storage figures from attachBaseContext.
 */
public class App extends Application {
  static String early;  // logged by the activity: a line from the constructor itself is not printed
  static String resource, storage;

  public App() {
    MediaExtractor extractor = new MediaExtractor();
    try {
      extractor.setDataSource(System.getenv("MEDIA_URL"));
      early = "constructor: opened";
    } catch (Exception e) {
      early = "constructor failed: " + e;
    }
    extractor.release();
    MediaPlayer player = new MediaPlayer();
    try {
      player.setDataSource("android.resource://dev.apksim.medianetfixture/raw/tone");
      player.prepare();
      resource = "resource: " + player.getDuration() + " ms";
    } catch (Exception e) {
      resource = "resource failed: " + e;
    }
    player.release();
  }

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(base);
    try {
      StorageStats stats = getSystemService(StorageStatsManager.class)
          .queryStatsForPackage(StorageManager.UUID_DEFAULT, getPackageName(), Process.myUserHandle());
      storage = "storage: code " + (stats.getAppBytes() > 0);
    } catch (Exception e) {
      storage = "storage failed: " + e;
    }
  }
}
