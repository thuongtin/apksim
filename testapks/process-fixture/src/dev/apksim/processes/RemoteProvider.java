package dev.apksim.processes;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

public class RemoteProvider extends App.Facts {
  static volatile String stopped = "not asked";

  @Override public Uri insert(Uri uri, ContentValues values, Bundle extras) {
    return extras == null ? null : Uri.withAppendedPath(uri, extras.getString("suffix"));
  }

  @Override public int update(Uri uri, ContentValues values, Bundle extras) { return extras.getInt("update"); }

  @Override public int delete(Uri uri, Bundle extras) { return extras.getInt("delete"); }

  @Override
  public boolean onCreate() {
    stopped = String.valueOf(getContext().stopService(new Intent(getContext(), LocalService.class)));
    if (new java.io.File(getContext().getFilesDir(), "early-post").exists()) postEarly();
    if (getContext().getFileStreamPath("early").delete()) {
      App.channel(getContext(), "theirs");
      android.os.SystemClock.sleep(2000);  // the default process has it before it can call this one
    }
    return true;
  }

  /** A notification before this process is attached, and time for the default one to take it before that. */
  private void postEarly() {
    NotificationManager m = getContext().getSystemService(NotificationManager.class);
    m.createNotificationChannel(new NotificationChannel("remote", "Remote", NotificationManager.IMPORTANCE_HIGH));
    m.notify(30, new Notification.Builder(getContext(), "remote").setSmallIcon(android.R.drawable.ic_media_play)
        .setContentTitle("Early").build());
    m.notify(31, new Notification.Builder(getContext(), "remote").setSmallIcon(android.R.drawable.ic_media_play)
        .setContentTitle("Withdrawn").build());
    android.os.SystemClock.sleep(1000);
  }
}
