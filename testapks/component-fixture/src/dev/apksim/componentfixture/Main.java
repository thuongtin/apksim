package dev.apksim.componentfixture;

import android.app.Activity;
import android.os.Bundle;

public class Main extends Activity {
  @Override
  protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    App.act(this, getIntent().getStringExtra("STATES"));
  }
}
