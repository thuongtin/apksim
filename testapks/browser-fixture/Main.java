package test.browser;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.widget.TextView;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Scanner;

/** Does what its driver says and prints what happened to it, one "FIX ..." line each. */
public class Main extends Activity {
  static String state;
  static String verifier;
  static String tokens;
  static Uri redirect;
  static Activity open;
  TextView text;

  static void say(String s) {
    System.err.println("FIX " + s);
  }

  static String random() {
    byte[] b = new byte[32];
    new SecureRandom().nextBytes(b);
    return url64(b);
  }

  static String url64(byte[] b) {
    return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
  }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    open = this;
    text = new TextView(this);
    text.setTextSize(24);
    text.setPadding(48, 48, 48, 48);
    text.setText("Signed out");
    setContentView(text);
    if (b == null) redirect = getIntent().getData();  // a sign-in that every activity had left
  }

  @Override protected void onResume() {
    super.onResume();
    // As AppAuth's: resumed with no redirect while a sign-in runs, the user gave up.
    say("resume" + (state == null ? "" : redirect == null ? " cancelled" : " redirected"));
    if (state == null || redirect == null) {
      state = null;
      return;
    }
    final Uri back = redirect;
    final String wanted = state;
    final String proof = verifier;
    state = null;
    redirect = null;
    if (!wanted.equals(back.getQueryParameter("state"))) {
      say("signin bad-state");
      return;
    }
    new Thread("exchange") {
      @Override public void run() {
        String r;
        try {
          HttpURLConnection c = (HttpURLConnection) new URL(tokens + "?code=" + Uri.encode(back.getQueryParameter("code")) + "&verifier=" + proof).openConnection();
          try (InputStream in = c.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
            r = s.next();
          }
        } catch (Exception e) {
          r = "failed " + e;
        }
        final String who = r;
        say("signin " + who);
        runOnUiThread(new Runnable() {
          @Override public void run() {
            text.setText("Signed in as " + who);
          }
        });
      }
    }.start();
  }

  @Override protected void onPause() {
    super.onPause();
    say("pause");
  }

  @Override protected void onStop() {
    super.onStop();
    say("stop");
  }

  @Override protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    if (i.getData() != null) redirect = i.getData();
    say("newintent");
  }

  static String challenge(String verifier) {
    try {
      return url64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes("US-ASCII")));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
