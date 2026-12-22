package dev.apksim.gsi;

import android.accounts.Account;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.util.Base64;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.credentials.ClearCredentialStateRequest;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CredentialOption;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.GetPasswordOption;
import androidx.credentials.PrepareGetCredentialResponse;
import androidx.credentials.exceptions.ClearCredentialException;
import androidx.credentials.exceptions.GetCredentialException;
import com.google.android.gms.auth.GoogleAuthUtil;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.BeginSignInRequest;
import com.google.android.gms.auth.api.identity.GetSignInIntentRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.auth.api.identity.SignInCredential;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.tasks.Task;
import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import com.google.android.play.core.integrity.IntegrityManagerFactory;
import com.google.android.play.core.integrity.IntegrityTokenRequest;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.GoogleAuthProvider;
import com.google.firebase.messaging.FirebaseMessaging;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.json.JSONObject;

/**
 * Every way an app asks for a Google account, one button each. A press writes one line, "LABEL#n RESULT", to the screen
 * and to logcat (tag GSI), so a check can tell an answer from a hang. Tokens are never written out: only their claims.
 */
public final class MainActivity extends Activity {
  private static final int LEGACY = 1;
  private static final int ONE_TAP = 2;
  private static final int BUTTON_FLOW = 3;

  private String server = "100000000001-apksimfixture.apps.googleusercontent.com";
  private String backend;
  private String nonce;
  private String file = "/none";
  private String idToken;
  private TextView out;
  private LinearLayout column;
  private int presses;
  private boolean emulated;
  private String waiting;
  private CancellationSignal cancel;
  private Executor main;

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    main = getMainExecutor();
    column = new LinearLayout(this);
    column.setOrientation(LinearLayout.VERTICAL);
    column.setPadding(16, 60, 16, 60);
    out = new TextView(this);
    out.setLines(3);  // a long answer moves no button
    out.setTextSize(11);
    column.addView(out);
    button("AVAILABLE", n -> done(n, availability()));
    button("LEGACY", n -> {
      waiting = n;
      startActivityForResult(GoogleSignIn.getClient(this, options()).getSignInIntent(), LEGACY);
    });
    button("LEGACYEMAIL", n -> {
      waiting = n;
      startActivityForResult(GoogleSignIn.getClient(this, new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
          .requestEmail().build()).getSignInIntent(), LEGACY);
    });
    button("LEGACYCODE", n -> {
      waiting = n;
      startActivityForResult(GoogleSignIn.getClient(this, new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
          .requestEmail().requestServerAuthCode(server).build()).getSignInIntent(), LEGACY);
    });
    button("LEGACYDRIVE", n -> {
      waiting = n;
      startActivityForResult(GoogleSignIn.getClient(this, new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
          .requestScopes(new Scope("https://www.googleapis.com/auth/drive.file")).build()).getSignInIntent(), LEGACY);
    });
    button("SILENT", n -> report(n, GoogleSignIn.getClient(this, options()).silentSignIn(), a -> account(a)));
    button("LAST", n -> {
      GoogleSignInAccount a = GoogleSignIn.getLastSignedInAccount(this);
      done(n, a == null ? "OK none" : "OK " + a.getEmail());
    });
    button("SIGNOUT", n -> report(n, GoogleSignIn.getClient(this, options()).signOut(), v -> "signed out"));
    button("REVOKE", n -> report(n, GoogleSignIn.getClient(this, options()).revokeAccess(), v -> "revoked"));
    button("ONETAP", n -> beginOneTap(n, false));
    button("ONETAPKNOWN", n -> beginOneTap(n, true));
    button("GSIINTENT", n -> {
      GetSignInIntentRequest.Builder b = GetSignInIntentRequest.builder().setServerClientId(server);
      if (nonce != null) b.setNonce(nonce);
      Identity.getSignInClient(this).getSignInIntent(b.build())
          .addOnSuccessListener(p -> send(n, p, BUTTON_FLOW)).addOnFailureListener(e -> done(n, error(e)));
    });
    button("ONETAPOUT", n -> report(n, Identity.getSignInClient(this).signOut(), v -> "signed out"));
    button("CREDMAN", n -> credential(n, googleId(false)));
    button("CREDMANKNOWN", n -> credential(n, googleId(true)));
    button("CREDMANAUTO", n -> credential(n, new GetGoogleIdOption.Builder().setServerClientId(server)
        .setFilterByAuthorizedAccounts(true).setAutoSelectEnabled(true).build()));
    button("CREDMANBUTTON", n -> {
      GetSignInWithGoogleOption.Builder b = new GetSignInWithGoogleOption.Builder(server);
      if (nonce != null) b.setNonce(nonce);
      credential(n, b.build());
    });
    button("CREDMANPASSWORD", n -> credential(n, new GetPasswordOption()));
    button("CREDMANPREPARE", this::prepare);
    button("CREDMANABORT", n -> {  // the app itself gives up while the chooser is up
      credential(n, googleId(false));
      out.postDelayed(() -> {
        cancel.cancel();
        done(n, "OK asked to cancel");
      }, 1000);
    });
    button("CREDMANCLEAR", n -> CredentialManager.create(this).clearCredentialStateAsync(new ClearCredentialStateRequest(), null, main,
        new CredentialManagerCallback<Void, ClearCredentialException>() {
          @Override public void onResult(Void v) {
            done(n, "OK cleared");
          }

          @Override public void onError(ClearCredentialException e) {
            done(n, error(e));
          }
        }));
    button("FIREBASE", this::firebase);
    button("AUTHORIZE", n -> report(n, Identity.getAuthorizationClient(this).authorize(AuthorizationRequest.builder()
        .setRequestedScopes(List.of(new Scope("email"))).build()), r -> "resolution=" + r.hasResolution()));
    button("GETTOKEN", n -> new Thread(() -> {
      String r;
      try {
        r = "OK token of " + GoogleAuthUtil.getToken(this, new Account("nobody@example.com", "com.google"), "oauth2:email").length();
      } catch (Exception e) {
        r = error(e);
      }
      String text = r;
      runOnUiThread(() -> done(n, text));
    }).start());
    button("LOCATION", n -> report(n, LocationServices.getFusedLocationProviderClient(this).getLastLocation(), l -> "location " + l));
    button("INTEGRITY", n -> report(n, IntegrityManagerFactory.create(this).requestIntegrityToken(IntegrityTokenRequest.builder()
        .setNonce("YXBrc2ltLWZpeHR1cmUtbm9uY2U").setCloudProjectNumber(100000000001L).build()), t -> "a token, which nothing here may give"));
    button("PUSH", n -> {
      firebaseApp();
      report(n, FirebaseMessaging.getInstance().getToken(), t -> "a push token");
    });
    button("MAPS", n -> {  // by name, because only the "maps" build has the library
      try {
        Class<?> maps = Class.forName("com.google.android.gms.maps.MapsInitializer");
        done(n, "OK maps=" + maps.getMethod("initialize", Context.class).invoke(null, this));
      } catch (InvocationTargetException e) {
        done(n, error(e.getCause()));
      } catch (ReflectiveOperationException e) {
        done(n, error(e));
      }
    });
    button("READ", n -> {
      String r;
      try (InputStream in = new FileInputStream(file)) {
        r = "OK read " + in.readAllBytes().length;
      } catch (Exception e) {
        r = error(e);
      }
      done(n, r);
    });
    ScrollView scroll = new ScrollView(this);
    scroll.addView(column);
    setContentView(scroll);
    configure(getIntent());
  }

  @Override protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    configure(intent);
  }

  private void configure(Intent intent) {
    Uri u = intent == null ? null : intent.getData();
    if (u == null) return;
    if (u.getQueryParameter("server") != null) server = u.getQueryParameter("server");
    if (u.getQueryParameter("backend") != null) backend = u.getQueryParameter("backend");
    if (u.getQueryParameter("nonce") != null) nonce = u.getQueryParameter("nonce");
    if (u.getQueryParameter("file") != null) file = u.getQueryParameter("file");
    done("CONFIG#" + ++presses, "OK");
  }

  // ---- The legacy client, One Tap, and what they return ----

  private GoogleSignInOptions options() {
    return new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).requestEmail().requestIdToken(server).build();
  }

  private void beginOneTap(String n, boolean knownOnly) {
    BeginSignInRequest.GoogleIdTokenRequestOptions.Builder b = BeginSignInRequest.GoogleIdTokenRequestOptions.builder()
        .setSupported(true).setServerClientId(server).setFilterByAuthorizedAccounts(knownOnly);
    if (nonce != null) b.setNonce(nonce);
    Identity.getSignInClient(this).beginSignIn(BeginSignInRequest.builder().setGoogleIdTokenRequestOptions(b.build()).build())
        .addOnSuccessListener(r -> send(n, r.getPendingIntent(), ONE_TAP)).addOnFailureListener(e -> done(n, error(e)));
  }

  private void send(String n, PendingIntent p, int code) {
    waiting = n;
    try {
      startIntentSenderForResult(p.getIntentSender(), code, null, 0, 0, 0);
    } catch (Exception e) {
      done(n, error(e));
    }
  }

  @Override protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    String n = waiting;
    try {
      if (request == LEGACY) {
        done(n, "OK " + account(GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException.class)));
        if (idToken != null) token(n + "T", null, idToken);
      } else {
        SignInCredential c = Identity.getSignInClient(this).getSignInCredentialFromIntent(data);
        token(n, c.getId(), c.getGoogleIdToken());
      }
    } catch (Exception e) {
      done(n, error(e) + " result=" + result);
    }
  }

  private String account(GoogleSignInAccount a) {
    idToken = a.getIdToken();
    return "email=" + a.getEmail() + " name=" + a.getDisplayName() + " id=" + a.getId() + " idToken=" + (idToken != null)
        + " code=" + (a.getServerAuthCode() != null) + " scopes=" + a.getGrantedScopes().size();
  }

  // ---- Credential Manager ----

  private GetGoogleIdOption googleId(boolean knownOnly) {
    GetGoogleIdOption.Builder b = new GetGoogleIdOption.Builder().setServerClientId(server).setFilterByAuthorizedAccounts(knownOnly);
    if (nonce != null) b.setNonce(nonce);
    return b.build();
  }

  private CredentialManagerCallback<GetCredentialResponse, GetCredentialException> answer(String n) {
    return new CredentialManagerCallback<>() {
      @Override public void onResult(GetCredentialResponse r) {
        Credential c = r.getCredential();
        if (c instanceof CustomCredential && c.getType().equals(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)) {
          GoogleIdTokenCredential g = GoogleIdTokenCredential.createFrom(c.getData());
          token(n, g.getId(), g.getIdToken());
        } else {
          done(n, "OK other credential " + c.getType());
        }
      }

      @Override public void onError(GetCredentialException e) {
        done(n, error(e));
      }
    };
  }

  private void credential(String n, CredentialOption option) {
    cancel = new CancellationSignal();
    CredentialManager.create(this).getCredentialAsync(this, new GetCredentialRequest.Builder().addCredentialOption(option).build(),
        cancel, main, answer(n));
  }

  private void prepare(String n) {
    CredentialManager.create(this).prepareGetCredentialAsync(
        new GetCredentialRequest.Builder().addCredentialOption(googleId(false)).build(), null, main,
        new CredentialManagerCallback<PrepareGetCredentialResponse, GetCredentialException>() {
          @Override public void onResult(PrepareGetCredentialResponse r) {
            CredentialManager.create(MainActivity.this).getCredentialAsync(MainActivity.this, r.getPendingGetCredentialHandle(), null, main, answer(n));
          }

          @Override public void onError(GetCredentialException e) {
            done(n, error(e));
          }
        });
  }

  // ---- What an app does with the token ----

  /** The claims of a token, then the backend's own verdict on it (signature, issuer, audience, expiry). */
  private void token(String n, String id, String token) {
    idToken = token;
    if (token == null) {
      done(n, "OK id=" + id + " idToken=false");
      return;
    }
    new Thread(() -> {
      String text;
      try {
        JSONObject claims = new JSONObject(new String(Base64.decode(token.split("\\.")[1], Base64.URL_SAFE), StandardCharsets.UTF_8));
        text = "OK id=" + id + " email=" + claims.optString("email") + " aud=" + (server.equals(claims.optString("aud")) ? "server" : "OTHER")
            + " nonce=" + (claims.has("nonce") ? claims.getString("nonce") : "-") + " backend=" + verify(token);
      } catch (Exception e) {
        text = error(e);
      }
      String line = text;
      runOnUiThread(() -> done(n, line));
    }).start();
  }

  private String verify(String token) throws Exception {
    if (backend == null) return "-";
    HttpURLConnection c = (HttpURLConnection) new URL(backend + "/backend/verify").openConnection();
    c.setDoOutput(true);
    try (OutputStream o = c.getOutputStream()) {
      o.write(("id_token=" + URLEncoder.encode(token, "UTF-8") + "&audience=" + URLEncoder.encode(server, "UTF-8")).getBytes(StandardCharsets.UTF_8));
    }
    if (c.getResponseCode() != 200) return "refused";
    try (InputStream in = c.getInputStream()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
    }
  }

  /** Firebase Auth's signInWithCredential, against a local stand-in for its REST API. */
  private void firebase(String n) {
    if (idToken == null || backend == null) {
      done(n, "ERR sign in first");
      return;
    }
    firebaseApp();
    if (!emulated) {
      Uri u = Uri.parse(backend);
      FirebaseAuth.getInstance().useEmulator(u.getHost(), u.getPort());
      emulated = true;
    }
    report(n, FirebaseAuth.getInstance().signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)),
        r -> "firebase user " + r.getUser().getEmail());
  }

  private void firebaseApp() {
    if (FirebaseApp.getApps(this).isEmpty()) {
      FirebaseApp.initializeApp(this, new FirebaseOptions.Builder().setApplicationId("1:100000000001:android:0000000000000001")
          .setApiKey("fixture-not-a-key").setProjectId("apksim-fixture").setGcmSenderId("100000000001").build());
    }
  }

  // ---- Reporting ----

  private String availability() {
    int code = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this);
    return "OK avail=" + code;
  }

  private <T> void report(String n, Task<T> task, java.util.function.Function<T, String> text) {
    task.addOnSuccessListener(v -> done(n, "OK " + text.apply(v))).addOnFailureListener(e -> done(n, error(e)));
  }

  private static String error(Throwable e) {
    String code = e instanceof ApiException a ? "(" + a.getStatusCode() + ")" : "";
    String type = e instanceof GetCredentialException g ? " type=" + g.getType() : "";
    return "ERR " + e.getClass().getSimpleName() + code + type + ": " + e.getMessage();
  }

  private void button(String label, Consumer<String> action) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setMinHeight(0);
    b.setMinimumHeight(0);
    b.setPadding(8, 4, 8, 4);
    b.setOnClickListener(v -> {
      String n = label + "#" + ++presses;
      Log.i("GSI", n + " START");
      try {
        action.accept(n);
      } catch (RuntimeException e) {
        done(n, error(e));
      }
    });
    column.addView(b, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 56));
  }

  private void done(String n, String text) {
    Log.i("GSI", n + " " + text);
    runOnUiThread(() -> out.setText(n + " " + text));  // the framework answers clearCredentialState on a binder thread
  }
}
