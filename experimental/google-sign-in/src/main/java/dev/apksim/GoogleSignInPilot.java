package dev.apksim;

import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Intent;
import android.credentials.CredentialOption;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialRequest;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Parcel;
import android.os.Parcelable;
import dev.apksim.GoogleAccounts.Account;
import dev.apksim.GoogleOAuth.SignedIn;
import dev.apksim.SafeParcels.Fields;
import dev.apksim.SignInFlow.End;
import dev.apksim.SignInFlow.Wants;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * {@code --google-sign-in FILE}: signs in to Google with the OAuth client the file names, for an app whose server takes
 * that client's ID tokens (docs/google-sign-in.md). Built into {@code work/experimental/google-sign-in.jar} and loaded
 * with the option only.
 *
 * <p>Three ways in, one {@link SignInFlow}: GoogleSignInClient and Identity through {@link GmsSignInBinders} and the
 * screens they start, and Credential Manager's Google options. An app this cannot sign in honestly gets the API's own
 * error, and the log says why.
 */
public final class GoogleSignInPilot extends SignInProvider {
  private static final String OLDER_SCREEN = "com.google.android.gms.auth.GOOGLE_SIGN_IN";
  /** What a PendingIntent of Identity's opens; its number stands for the request, which stays here. */
  private static final String IDENTITY_SCREEN = "dev.apksim.google.SIGN_IN";
  private static final String GOOGLE_ID = "com.google.android.libraries.identity.googleid.";
  private static final String GOOGLE_ID_TYPE = GOOGLE_ID + "TYPE_GOOGLE_ID_TOKEN_CREDENTIAL";
  private static final String GOOGLE_BUTTON_TYPE = GOOGLE_ID + "TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL";
  private static final int MAX_SCREENS = 32;

  private final Application app;
  private final SignInFlow flow;
  private final Map<Integer, Wants> screens = new LinkedHashMap<>();
  private int lastScreen;
  private Activity front;

  private GoogleSignInPilot(Application app, GoogleSignInConfig config) {
    this.app = app;
    flow = new SignInFlow(config);
  }

  public static void install(Application app) {
    GoogleSignInConfig config;
    try {
      config = GoogleSignInConfig.read(Path.of(System.getProperty("apksim.experimental.googleSignIn")));
    } catch (IllegalArgumentException e) {
      System.err.println("[apksim] --google-sign-in: " + e.getMessage());
      Standby.halt(2);
      return;
    }
    GoogleSignInPilot pilot = new GoogleSignInPilot(app, config);
    app.registerActivityLifecycleCallbacks(pilot.new Watch());
    GmsSignInBinders.register(app, pilot.flow, pilot::screen);
    current = pilot;
  }

  public static void reset() {
    if (current instanceof GoogleSignInPilot p) p.forgetPending();
    current = null;
  }

  // ---- Credential Manager ----

  @Override
  boolean getCredential(GetCredentialRequest request, CancellationSignal cancel, CredentialAnswer answer) {
    Wants w = null;
    for (CredentialOption o : request.getCredentialOptions()) {
      if (w == null && (GOOGLE_ID_TYPE.equals(o.getType()) || GOOGLE_BUTTON_TYPE.equals(o.getType()))) w = wants(o);
    }
    if (w == null) return false;
    Activity on = front;
    if (on == null) {
      answer.error(GetCredentialException.TYPE_INTERRUPTED, "The app is not on the screen");
      return true;
    }
    Object turn = flow.start(on, w, new SignInFlow.Answer() {
      @Override
      public void account(Account a, SignedIn token) {
        Bundle b = new Bundle();
        b.putString(GOOGLE_ID + "BUNDLE_KEY_ID", a.email());
        b.putString(GOOGLE_ID + "BUNDLE_KEY_ID_TOKEN", token.idToken());
        b.putString(GOOGLE_ID + "BUNDLE_KEY_DISPLAY_NAME", a.name());
        b.putString(GOOGLE_ID + "BUNDLE_KEY_GIVEN_NAME", a.givenName());
        b.putString(GOOGLE_ID + "BUNDLE_KEY_FAMILY_NAME", a.familyName());
        if (a.picture() != null) b.putParcelable(GOOGLE_ID + "BUNDLE_KEY_PROFILE_PICTURE_URI", Uri.parse(a.picture()));
        answer.credential(GOOGLE_ID_TYPE, b);
      }

      @Override
      public void end(End end) {
        switch (end) {
          case CANCELLED -> answer.error(GetCredentialException.TYPE_USER_CANCELED, "Cancelled by the user");
          case NO_ACCOUNT, NOT_SERVED -> answer.error(GetCredentialException.TYPE_NO_CREDENTIAL, "No credentials available on this device.");
          case BUSY, GONE -> answer.error(GetCredentialException.TYPE_INTERRUPTED, "Interrupted");
          case NETWORK -> answer.error(GetCredentialException.TYPE_UNKNOWN, "Google cannot be reached");
          case SIGN_IN_AGAIN, FAILED -> answer.error(GetCredentialException.TYPE_UNKNOWN, "The sign-in failed");
        }
      }
    });
    cancel.setOnCancelListener(() -> flow.withdraw(turn));
    return true;
  }

  private static Wants wants(CredentialOption o) {
    Bundle b = o.getCredentialRetrievalData();
    boolean button = GOOGLE_BUTTON_TYPE.equals(b.getString(GOOGLE_ID + "BUNDLE_KEY_GOOGLE_ID_TOKEN_SUBTYPE")) || GOOGLE_BUTTON_TYPE.equals(o.getType());
    String k = GOOGLE_ID + (button ? "siwg." : "") + "BUNDLE_KEY_";
    String server = b.getString(k + "SERVER_CLIENT_ID");
    return new Wants(server, b.getString(k + "NONCE"), b.getString(k + "HOSTED_DOMAIN_FILTER"),
        !button && b.getBoolean(k + "FILTER_BY_AUTHORIZED_ACCOUNTS", true), !button && b.getBoolean(k + "AUTO_SELECT_ENABLED"), null,
        server == null ? "the app names no server client id" : null);
  }

  @Override
  void clearCredentialState() {
    flow.accounts().setSignedIn(null);
  }

  // ---- The screens of GoogleSignInClient and Identity ----

  private PendingIntent screen(Wants w) {
    int id;
    synchronized (screens) {
      id = ++lastScreen;
      screens.put(id, w);
      if (screens.size() > MAX_SCREENS) screens.remove(screens.keySet().iterator().next());
    }
    return PendingIntent.getActivity(app, id, new Intent(IDENTITY_SCREEN).setPackage(GmsSignInBinders.GMS).putExtra("id", id), PendingIntent.FLAG_IMMUTABLE);
  }

  @Override
  boolean startForResult(Activity requester, Intent intent, ActivityAnswer answer) {
    if (!GmsSignInBinders.GMS.equals(intent.getPackage())) return false;
    if (OLDER_SCREEN.equals(intent.getAction())) older(requester, intent, answer);
    else if (IDENTITY_SCREEN.equals(intent.getAction())) identity(requester, intent, answer);
    else return false;
    return true;
  }

  private void older(Activity requester, Intent intent, ActivityAnswer answer) {
    ClassLoader loader = requester.getClass().getClassLoader();
    Fields options = null;
    Parcel p = Parcel.obtain();
    try {
      intent.setExtrasClassLoader(loader);
      Parcelable config = intent.getParcelableExtra("config");  // the app's SignInConfiguration: read as Play services does
      if (config != null) {
        config.writeToParcel(p, 0);
        p.setDataPosition(0);
        options = new Fields(p).object(5);
      }
      Wants w = GmsSignInBinders.wants(options, false);
      List<String> scopes = GmsSignInBinders.scopes(options);
      flow.start(requester, w, new SignInFlow.Answer() {
        @Override
        public void account(Account a, SignedIn token) {
          try {
            Parcelable result = SafeParcels.create(loader, "com.google.android.gms.auth.api.signin.SignInAccount", q -> {
              SafeParcels.put(q, 4, a.email());
              SafeParcels.nested(q, 7, GmsSignInBinders.account(a, token, scopes));
              SafeParcels.put(q, 8, a.id());
            });
            answer.result(Activity.RESULT_OK, new Intent().putExtra("signInAccount", result));
          } catch (ReflectiveOperationException e) {
            SignInFlow.log("the app's library has no SignInAccount: " + e);
            end(End.FAILED);
          }
        }

        @Override
        public void end(End end) {
          int code = end == End.SIGN_IN_AGAIN ? GmsSignInBinders.SIGN_IN_FAILED : GmsSignInBinders.olderCode(end);
          answer.result(Activity.RESULT_CANCELED, new Intent().putExtra("errorCode", code));
        }
      });
    } finally {
      p.recycle();
    }
  }

  private void identity(Activity requester, Intent intent, ActivityAnswer answer) {
    Wants w;
    synchronized (screens) {
      w = screens.get(intent.getIntExtra("id", 0));
    }
    if (w == null) {  // from before a restart
      answer.result(Activity.RESULT_CANCELED, identityAnswer(GmsSignInBinders.CANCELED));
      return;
    }
    flow.start(requester, w, new SignInFlow.Answer() {
      @Override
      public void account(Account a, SignedIn token) {
        answer.result(Activity.RESULT_OK, identityAnswer(GmsSignInBinders.SUCCESS)
            .putExtra("sign_in_credential", SafeParcels.bytes(GmsSignInBinders.credential(a, token))));
      }

      @Override
      public void end(End end) {
        answer.result(Activity.RESULT_CANCELED, identityAnswer(GmsSignInBinders.identityCode(end)));
      }
    });
  }

  private static Intent identityAnswer(int code) {
    return new Intent().putExtra("status", SafeParcels.bytes(GmsSignInBinders.status(code, null)));
  }

  @Override
  void forgetPending() {
    flow.stop(null, null);
  }

  /** The activity in front, which a Credential Manager request does not name, and the end of one that asked. */
  private final class Watch implements Application.ActivityLifecycleCallbacks {
    @Override
    public void onActivityResumed(Activity a) {
      front = a;
    }

    @Override
    public void onActivityDestroyed(Activity a) {
      if (front == a) front = null;
      flow.stop(a, End.GONE);
    }

    @Override
    public void onActivityCreated(Activity a, Bundle b) {}

    @Override
    public void onActivityStarted(Activity a) {}

    @Override
    public void onActivityPaused(Activity a) {}

    @Override
    public void onActivityStopped(Activity a) {}

    @Override
    public void onActivitySaveInstanceState(Activity a, Bundle b) {}
  }

  // ---- google-account ... ----

  @Override
  String command(String[] a) {
    String what = a.length > 1 ? a[1] : "status";
    if (a.length == 2 || a.length == 1) {
      switch (what) {
        case "status" -> {
          return flow.status();
        }
        case "list" -> {
          StringJoiner all = new StringJoiner(" ");
          for (Account x : flow.accounts().list()) all.add(x.email());
          return all.length() == 0 ? "none" : all.toString();
        }
        case "url" -> {
          String url = flow.url();
          return url == null ? "error: no sign-in waits for a browser" : url;
        }
        case "add" -> {
          return flow.choose(null);
        }
        case "cancel" -> {
          flow.stop(null, End.CANCELLED);
          return "ok";
        }
        default -> {}
      }
    } else if (a.length == 3 && what.equals("pick")) {
      return flow.choose(a[2]);
    } else if (a.length == 3 && what.equals("remove")) {
      Account x = flow.accounts().byEmail(a[2]);
      if (x == null) return "error: no such account here";
      flow.forget(x);
      return "ok";
    }
    return "error: usage: google-account status | list | url | pick EMAIL | add | cancel | remove EMAIL";
  }
}
