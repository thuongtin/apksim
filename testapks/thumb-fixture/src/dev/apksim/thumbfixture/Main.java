package dev.apksim.thumbfixture;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;

public class Main extends Activity {
  private static final int[] COLOURS = {Color.WHITE, Color.BLUE, Color.GREEN, Color.RED};
  private int shown;
  private boolean secure;

  @Override
  protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(COLOURS[0]);
    root.setFitsSystemWindows(true);  // edge to edge otherwise: the buttons would lie under the system bars
    root.addView(button("Change", v -> root.setBackgroundColor(COLOURS[++shown % COLOURS.length])));
    root.addView(button("Secure", v -> {
      secure = !secure;
      if (secure) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
      else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }));
    setContentView(root);
  }

  private Button button(String text, View.OnClickListener onClick) {
    Button b = new Button(this);
    b.setText(text);
    b.setOnClickListener(onClick);
    return b;
  }
}
