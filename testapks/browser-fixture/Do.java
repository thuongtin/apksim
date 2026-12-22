package test.browser;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** The driver's commands, handed to the main activity, which opens the page. */
public class Do extends Activity {
  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    Uri u = getIntent().getData();
    Intent page;
    if (u.getHost().equals("signin")) {
      Main.state = Main.random();
      Main.verifier = Main.random();
      Main.redirect = null;
      Main.tokens = u.getQueryParameter("idp") + "/token";
      page = view(u.getQueryParameter("idp") + "/authorize?response_type=code&client_id=fixture&redirect_uri=" + Uri.encode(u.getQueryParameter("back"))
          + "&state=" + Main.state + "&code_challenge_method=S256&code_challenge=" + Main.challenge(Main.verifier)
          + (u.getQueryParameter("leave") == null && u.getQueryParameter("hold") == null ? "" : "&hold=1"));
    } else {
      page = view(u.getQueryParameter("u"));
      if (u.getHost().equals("chrome")) page.setPackage("com.android.chrome");
    }
    if (u.getHost().equals("result")) startActivityForResult(page, 7);
    else startActivity(page);
    if (u.getQueryParameter("leave") != null) Main.open.finish();
    if (!u.getHost().equals("result")) finish();
  }

  static Intent view(String url) {
    return new Intent(Intent.ACTION_VIEW, Uri.parse(url));
  }

  @Override protected void onActivityResult(int request, int result, Intent data) {
    Main.say("result " + request + " " + result);
    finish();
  }
}
