package dev.apksim;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import dev.apksim.GoogleAccounts.Account;
import dev.apksim.GoogleOAuth.Failed;
import dev.apksim.GoogleOAuth.SignedIn;
import dev.apksim.GoogleOAuth.Visit;
import dev.apksim.GoogleOAuth.Why;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One sign-in at a time, whichever API asked: the instance's accounts to choose from, the browser for a new one, and the
 * token. Everything but the network runs on the main thread.
 */
final class SignInFlow {
  enum End {
    CANCELLED,
    /** The app asked for accounts already signed in here, and there is none. */
    NO_ACCOUNT,
    /** The app's request is one this sign-in cannot serve honestly; the log says why. */
    NOT_SERVED,
    /** Another sign-in is on the screen. */
    BUSY,
    NETWORK,
    SIGN_IN_AGAIN,
    FAILED,
    /** The activity that asked is gone. */
    GONE
  }

  /**
   * What an app asked for. {@code serverClientId}: whom the ID token must be for, or null when it wants the profile alone.
   * {@code knownOnly}: only accounts signed in here before. {@code auto}: the one account there is may be taken without
   * asking, unless the app signed it out since.
   * {@code email}: the account the app names, or null. {@code refused}: why this cannot be served, or null.
   */
  record Wants(String serverClientId, String nonce, String hostedDomain, boolean knownOnly, boolean auto, String email, String refused) {
    boolean idToken() {
      return serverClientId != null;
    }
  }

  /** Called once, on the main thread. */
  interface Answer {
    /** {@code token}: null when the app asked for none. */
    void account(Account account, SignedIn token);

    void end(End end);
  }

  private static final class Turn {
    final Activity on;
    final Wants wants;
    final Answer answer;
    AlertDialog dialog;
    LoopbackRedirect redirect;
    Visit visit;
    InstanceBrowser.Request page;

    Turn(Activity on, Wants wants, Answer answer) {
      this.on = on;
      this.wants = wants;
      this.answer = answer;
    }
  }

  private static final long FRESH_SECONDS = 300;

  private final Handler main = new Handler(Looper.getMainLooper());
  private final GoogleSignInConfig config;
  private final GoogleOAuth oauth;
  private final Map<String, SignedIn> tokens = new ConcurrentHashMap<>();
  private GoogleAccounts accounts;
  private Turn now;

  SignInFlow(GoogleSignInConfig config) {
    this.config = config;
    oauth = new GoogleOAuth(config);
  }

  /** The slot's accounts, read at the first request: the pilot is installed before the slot is taken. */
  synchronized GoogleAccounts accounts() {
    if (accounts == null) accounts = new GoogleAccounts(SlotDevice.currentDir(), config.issuer() + " " + config.clientId());
    return accounts;
  }

  // ---- What the APIs call ----

  /** Any thread; gives what {@link #withdraw} takes. */
  Object start(Activity on, Wants wants, Answer answer) {
    Turn t = new Turn(on, wants, answer);
    main.post(() -> begin(t));
    return t;
  }

  /** Any thread: the app no longer wants the answer, and gets none. */
  void withdraw(Object turn) {
    main.post(() -> end((Turn) turn, null));
  }

  /** The signed-in account's answer without anything on the screen; {@code answer} comes on another thread. */
  void silent(Wants w, Answer answer) {
    Account a = accounts().signedIn();
    if (unserved(w)) answer.end(End.NOT_SERVED);
    else if (a == null || (w.email() != null && !w.email().equalsIgnoreCase(a.email())) || !ofDomain(a, w.hostedDomain())) answer.end(End.NO_ACCOUNT);
    else if (!w.idToken()) answer.account(a, null);
    else {
      net(() -> {
        try {
          SignedIn s = token(a, w.hostedDomain());
          answer.account(s.account(), s);
        } catch (Failed e) {
          answer.end(failed(e));
        }
      });
    }
  }

  /** Revokes what the signed-in account allowed, and forgets it. */
  void revoke(Consumer<End> answer) {
    Account a = accounts().signedIn();
    if (a == null) {
      answer.accept(End.SIGN_IN_AGAIN);
      return;
    }
    net(() -> {
      try {
        oauth.revoke(a);
        forget(a);
        answer.accept(null);
      } catch (Failed e) {
        answer.accept(failed(e));
      }
    });
  }

  void forget(Account a) {
    accounts().remove(a.id());
    tokens.remove(a.id());
  }

  /** Whether an app's request is one this cannot serve; says why, once per request, for whoever runs the app. */
  boolean unserved(Wants w) {
    String why = w.refused();
    if (why == null && w.idToken() && !config.serves(w.serverClientId())) {
      why = "the app's server checks for tokens made for " + w.serverClientId() + "; the ones here are for " + config.clientId()
          + " (docs/google-sign-in.md \"Whose token\")";
    }
    if (why == null) return false;
    log("not served: " + why);
    return true;
  }

  /** The dialog on the screen goes away; {@code end} null answers nobody. */
  void stop(Activity only, End end) {
    if (now != null && (only == null || now.on == only)) end(now, end);
  }

  // ---- What the control command calls ----

  String status() {
    Account a = accounts().signedIn();
    return (now == null ? "idle" : now.visit != null ? "waiting for the browser" : now.dialog != null ? "choosing" : "working")
        + ", " + accounts().list().size() + " accounts, signed in: " + (a == null ? "none" : a.email());
  }

  /** The address for the browser, or null: on the control channel only, never in the log. */
  String url() {
    return now == null || now.visit == null ? null : now.visit.url();
  }

  /** {@code email} null: another account. */
  String choose(String email) {
    if (now == null) return Answers.failed("error: no app is asking");
    if (email == null && now.wants.knownOnly()) return Answers.failed("error: the app asked for accounts already here only");
    Account a = email == null ? null : accounts().byEmail(email);
    if (email != null && (a == null || !ofDomain(a, now.wants.hostedDomain()))) {
      return Answers.failed("error: not an account to choose here");
    }
    if (a == null) browser(now, null);
    else take(now, a);
    return "ok";
  }

  // ---- One turn ----

  private void begin(Turn t) {
    if (unserved(t.wants)) {
      t.answer.end(End.NOT_SERVED);
      return;
    }
    if (now != null) {
      t.answer.end(End.BUSY);
      return;
    }
    if (t.on.isFinishing() || t.on.isDestroyed()) {
      t.answer.end(End.GONE);
      return;
    }
    List<Account> list = new ArrayList<>();
    for (Account a : accounts().list()) if (ofDomain(a, t.wants.hostedDomain())) list.add(a);
    if (t.wants.knownOnly() && list.isEmpty()) {
      t.answer.end(End.NO_ACCOUNT);
      return;
    }
    now = t;
    Account named = t.wants.email() == null ? null : accounts().byEmail(t.wants.email());
    if (named != null && list.contains(named)) take(t, named);
    else if (t.wants.auto() && list.size() == 1 && t.wants.nonce() == null && list.get(0).equals(accounts().signedIn())) take(t, list.get(0));
    else chooser(t, list);
  }

  private void chooser(Turn t, List<Account> list) {
    List<String> rows = new ArrayList<>();
    for (Account a : list) rows.add(a.email());
    if (!t.wants.knownOnly()) rows.add(list.isEmpty() ? "Add an account" : "Add another account");
    show(t, dialog(t).setTitle("Google account for " + app(t.on)).setItems(rows.toArray(new CharSequence[0]), (d, i) -> {
      if (i < list.size()) take(t, list.get(i));
      else browser(t, null);
    }));
  }

  private void take(Turn t, Account a) {
    if (!t.wants.idToken()) {
      done(t, a, null);
      return;
    }
    if (t.wants.nonce() != null) {  // only a new visit puts the app's nonce in a token
      browser(t, a.email());
      return;
    }
    show(t, dialog(t).setMessage("Signing in as " + a.email()));
    net(() -> {
      try {
        SignedIn s = token(a, t.wants.hostedDomain());
        main.post(() -> done(t, s.account(), s));
      } catch (Failed e) {
        main.post(() -> {
          if (now != t) return;
          if (e.why == Why.SIGN_IN_AGAIN) browser(t, a.email());
          else end(t, failed(e));
        });
      }
    });
  }

  private void browser(Turn t, String email) {
    closeRedirect(t);
    show(t, dialog(t).setTitle("Sign in to Google").setMessage("Continue in the browser. This closes when it is done."));
    net(() -> {
      LoopbackRedirect r = null;
      try {
        r = new LoopbackRedirect(config.redirects());
        Visit v = oauth.visit(r.address(), t.wants.nonce(), email, t.wants.hostedDomain());
        LoopbackRedirect opened = r;
        main.post(() -> {
          if (now != t || t.redirect != null) {
            opened.close();
            return;
          }
          t.redirect = opened;
          t.visit = v;
          AtomicBoolean came = new AtomicBoolean();
          Predicate<Map<String, String>> answer = q -> {
            if (!GoogleOAuth.isAnswerTo(v, q) || !came.compareAndSet(false, true)) return false;
            net(() -> back(t, v, q));
            return true;
          };
          opened.listen(answer, () -> main.post(() -> {
            if (t.visit != v) return;
            log("nobody came back from the browser in time");
            end(t, End.CANCELLED);
          }));
          open(t, v, answer);
        });
      } catch (IOException e) {
        log("cannot wait for the browser: " + e.getMessage());
        main.post(() -> end(t, End.FAILED));
      } catch (Failed e) {
        r.close();
        End end = failed(e);
        main.post(() -> end(t, end));
      }
    });
  }

  private void back(Turn t, Visit v, Map<String, String> answer) {
    try {
      SignedIn s = oauth.finish(v, answer);
      main.post(() -> {
        if (now != t) return;  // cancelled meanwhile: not kept
        if (t.wants.knownOnly() && accounts().get(s.account().id()) == null) {  // chose one here, then another on Google's page
          log("the browser came back with an account new here; the app asked for those already here");
          end(t, End.NO_ACCOUNT);
          return;
        }
        Account a = accounts().put(s.account());
        // A token with the app's nonce is this request's alone.
        if (v.nonce() == null) tokens.put(a.id(), s);
        done(t, a, s);
      });
    } catch (Failed e) {
      End end = failed(e);
      main.post(() -> end(t, end));
    }
  }

  /**
   * The one step that leaves apksim: the instance's own browser, or without one the Mac's, whose accounts every instance
   * shares. {@code answer} takes the redirect's query; what comes to {@link LoopbackRedirect} goes to it too.
   */
  private void open(Turn t, Visit v, Predicate<Map<String, String>> answer) {
    t.page = InstanceBrowser.open(v.url(), List.of(v.redirect()), r -> {
      if (now != t || t.visit != v) return;
      switch (r.status()) {
        case REDIRECT -> {
          String q = r.redirect().getEncodedQuery();
          if (!answer.test(LoopbackRedirect.query(q == null ? "" : q))) end(t, End.FAILED);
        }
        case CANCELLED -> end(t, End.CANCELLED);
        case UNAVAILABLE -> {
          t.page = null;
          if (InstanceBrowser.proxy() != null) {  // the Mac's browser would go around it
            log("the instance's browser: " + r.reason() + "; the Mac's is not used, as this instance's goes through a proxy");
            end(t, End.FAILED);
          } else {
            log("the instance's browser: " + r.reason());
            openOnMac(v.url());
          }
        }
      }
    });
  }

  /** The future is done once the log says how it went. */
  private static CompletableFuture<Void> openOnMac(String url) {
    String byHand = "the control command `google-account url` gives the address";
    if (!HostOs.MAC || SimWindow.isHeadless()) {
      log("waits for a browser: " + byHand);
      return CompletableFuture.completedFuture(null);
    }
    CompletableFuture<String> opened;
    try {
      opened = DeviceControls.handToMac("url", url, 25);  // /usr/bin/open does nothing in the app's sandbox
    } catch (IOException e) {
      opened = CompletableFuture.completedFuture(e.getMessage());
    }
    return opened.thenAccept(why -> log(why == null ? "continues in the Mac's browser"
        : "the Mac's browser was not opened (" + why + "): " + byHand));
  }

  /** A token with some time left, or a new one. */
  private SignedIn token(Account a, String hostedDomain) throws Failed {
    SignedIn s = tokens.get(a.id());
    if (hostedDomain == null && s != null && s.expires() - System.currentTimeMillis() / 1000 > FRESH_SECONDS) return s;
    s = oauth.refresh(a, hostedDomain);
    if (accounts().update(s.account())) tokens.put(a.id(), s);
    return s;
  }

  private void done(Turn t, Account a, SignedIn token) {
    if (now != t) return;
    accounts().setSignedIn(a.id());
    clear(t);
    t.answer.account(a, t.wants.idToken() ? token : null);  // as on a phone, nobody gets a token unasked
  }

  private void end(Turn t, End end) {
    if (now != t) return;
    clear(t);
    if (end != null) t.answer.end(end);
  }

  private void clear(Turn t) {
    now = null;
    closeRedirect(t);
    if (t.dialog != null) t.dialog.dismiss();
    t.dialog = null;
  }

  private static void closeRedirect(Turn t) {
    if (t.redirect != null) t.redirect.close();
    if (t.page != null) t.page.cancel();
    t.redirect = null;
    t.visit = null;
    t.page = null;
  }

  // ---- Small things ----

  private AlertDialog.Builder dialog(Turn t) {
    return new AlertDialog.Builder(t.on, android.R.style.Theme_Material_Light_Dialog_Alert)
        .setNegativeButton("Cancel", (d, w) -> end(t, End.CANCELLED)).setOnCancelListener(d -> end(t, End.CANCELLED));
  }

  private static void show(Turn t, AlertDialog.Builder b) {
    if (t.dialog != null) t.dialog.dismiss();
    t.dialog = b.create();
    t.dialog.setCanceledOnTouchOutside(false);
    t.dialog.show();
  }

  private static String app(Activity a) {
    return String.valueOf(a.getApplicationInfo().loadLabel(a.getPackageManager())).replaceAll("\\s+", " ").trim();
  }

  /** By the address: Google's claim for it is checked in the token. */
  private static boolean ofDomain(Account a, String hostedDomain) {
    return hostedDomain == null || hostedDomain.equals("*") || a.email().toLowerCase(java.util.Locale.ROOT).endsWith("@" + hostedDomain.toLowerCase(java.util.Locale.ROOT));
  }

  private static End failed(Failed e) {
    if (e.why != Why.DENIED) log(e.getMessage());
    return switch (e.why) {
      case NETWORK -> End.NETWORK;
      case DENIED -> End.CANCELLED;
      case SIGN_IN_AGAIN -> End.SIGN_IN_AGAIN;
      case REFUSED -> End.FAILED;
    };
  }

  private static void net(Runnable r) {
    Thread t = new Thread(r, "apksim-google-signin");
    t.setDaemon(true);
    t.start();
  }

  static void log(String s) {
    System.err.println("[apksim] google sign-in: " + s);
  }
}
