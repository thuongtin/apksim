package dev.apksim.componentfixture;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

public class Plain extends Service {
  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
