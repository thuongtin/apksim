package dev.apksim.medianet;

import android.app.Activity;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.util.Log;

/** Prepares a MediaPlayer on $MEDIA_URL and logs how it went. The app has no INTERNET permission. */
public class Main extends Activity {
  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    Log.i("MediaNet", App.early);
    Log.i("MediaNet", App.resource);
    Log.i("MediaNet", App.storage);
    MediaPlayer player = new MediaPlayer();
    try {
      player.setDataSource(System.getenv("MEDIA_URL"));
      player.prepare();
      Log.i("MediaNet", "prepared");
    } catch (Exception e) {
      Log.i("MediaNet", "failed: " + e);
    }
    player.release();
  }
}
