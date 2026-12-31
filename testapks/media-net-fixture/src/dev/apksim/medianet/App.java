package dev.apksim.medianet;

import android.app.Application;
import android.media.MediaExtractor;

/** Opens $MEDIA_URL from the constructor, where the app has no Application yet and the permission still counts. */
public class App extends Application {
  static String early;  // logged by the activity: a line from the constructor itself is not printed

  public App() {
    MediaExtractor extractor = new MediaExtractor();
    try {
      extractor.setDataSource(System.getenv("MEDIA_URL"));
      early = "constructor: opened";
    } catch (Exception e) {
      early = "constructor failed: " + e;
    }
    extractor.release();
  }
}
