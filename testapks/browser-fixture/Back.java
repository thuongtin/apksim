package test.browser;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** The redirect's activity: hands the address on and goes, as AppAuth's RedirectUriReceiverActivity does. */
public class Back extends Activity {
  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    Main.say("back " + getIntent().getScheme() + " " + getIntent().getData().getFragment());
    startActivity(new Intent(this, Main.class).setData(getIntent().getData()).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    finish();
  }
}
