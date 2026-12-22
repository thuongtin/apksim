package dev.apksim;

import android.app.Application;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import dev.apksim.GoogleAccounts.Account;
import dev.apksim.GoogleOAuth.SignedIn;
import dev.apksim.SafeParcels.Fields;
import dev.apksim.SignInFlow.End;
import dev.apksim.SignInFlow.Wants;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The two sign-in services an app's own play-services-auth library binds: the older GoogleSignInClient's and
 * Identity's (One Tap). Every other Play services bind is refused, so those APIs fail at once with their usual errors
 * instead of waiting; an API with its own pilot keeps working.
 *
 * <p>The library goes no further unless the packages look like Google's to it, hence the versions and Google's public
 * certificate, as in the other pilots. They are read inside this process only and get nobody a token: Google never sees
 * them (docs/google-sign-in.md).
 */
final class GmsSignInBinders {
  static final String GMS = "com.google.android.gms";
  private static final String VENDING = "com.android.vending";
  private static final String GMS_CERTIFICATE =
      "MIIEQzCCAyugAwIBAgIJAMLgh0ZkSjCNMA0GCSqGSIb3DQEBBAUAMHQxCzAJBgNVBAYTAlVTMRMwEQYD"
          + "VQQIEwpDYWxpZm9ybmlhMRYwFAYDVQQHEw1Nb3VudGFpbiBWaWV3MRQwEgYDVQQKEwtHb29nbGUgSW5j"
          + "LjEQMA4GA1UECxMHQW5kcm9pZDEQMA4GA1UEAxMHQW5kcm9pZDAeFw0wODA4MjEyMzEzMzRaFw0zNjAx"
          + "MDcyMzEzMzRaMHQxCzAJBgNVBAYTAlVTMRMwEQYDVQQIEwpDYWxpZm9ybmlhMRYwFAYDVQQHEw1Nb3Vu"
          + "dGFpbiBWaWV3MRQwEgYDVQQKEwtHb29nbGUgSW5jLjEQMA4GA1UECxMHQW5kcm9pZDEQMA4GA1UEAxMH"
          + "QW5kcm9pZDCCASAwDQYJKoZIhvcNAQEBBQADggENADCCAQgCggEBAKtWLgDYO6IIrgqWbxJOKdoR8qtW"
          + "0I9Y4sypEwPpt1TTcvZApxsdyxMJZ2JORland2qSGT2y5b+3JKkedxiLDmpHpDsz2WCbdxgxRczfey5Y"
          + "ZnTJ4VZbH0xqWVW/8lGmPav5xVwnIiJS6HXk+BVKZF+JcWjAsb/GEuq/eFdpuzSqeYTcfi6idkyugwfY"
          + "wXFU1+5fZKUaRKYCwkkFQVfcAs1fXA5V+++FGfvjJ/CxURaSxaBvGdGDhfXE28LWuT9ozCl5xw4Yq5OG"
          + "azvV24mZVSoOO0yZ31j7kYvtwYK6NeADwbSxDdJEqO4k//0zOHKrUiGYXtqw/A0LFFtqoZKFjnkCAQOj"
          + "gdkwgdYwHQYDVR0OBBYEFMd9jMIhF1Ylmn/Tgt9r45jk14alMIGmBgNVHSMEgZ4wgZuAFMd9jMIhF1Yl"
          + "mn/Tgt9r45jk14aloXikdjB0MQswCQYDVQQGEwJVUzETMBEGA1UECBMKQ2FsaWZvcm5pYTEWMBQGA1UE"
          + "BxMNTW91bnRhaW4gVmlldzEUMBIGA1UEChMLR29vZ2xlIEluYy4xEDAOBgNVBAsTB0FuZHJvaWQxEDAO"
          + "BgNVBAMTB0FuZHJvaWSCCQDC4IdGZEowjTAMBgNVHRMEBTADAQH/MA0GCSqGSIb3DQEBBAUAA4IBAQBt"
          + "0lLO74UwLDYKqs6Tm8/yzKkEu116FmH4rkaymUIE0P9KaMftGlMexFlaYjzmB2OxZyl6euNXEsQH8gjw"
          + "yxCUKRJNexBiGcCEyj6z+a1fuHHvkiaai+KL8W1EyNmgjmyy8AW7P+LLlkR+ho5zEHatRbM/YAnqGcFh"
          + "5iZBqpknHf1SKMXFh4dd239FJ1jWYfbMDMy3NS5CTMQ2XFI1MvcyUTdZPErjQfTbQe3aDQsQcafEQPD+"
          + "nqActifKZ0Np0IS9L9kR/wbNvyz6ENwPiTrjV2KRkEjH78ZMcUQXg0L3BYHJ3lc69Vs5Ddf9uUGGMYld"
          + "X3WfMBEmh/9iFBDAaTCK";

  // CommonStatusCodes and GoogleSignInStatusCodes.
  static final int SUCCESS = 0, SIGN_IN_REQUIRED = 4, NETWORK_ERROR = 7, INTERNAL_ERROR = 8, DEVELOPER_ERROR = 10, ERROR = 13, CANCELED = 16,
      API_NOT_CONNECTED = 17, SIGN_IN_FAILED = 12500, SIGN_IN_CANCELLED = 12501, SIGN_IN_CURRENTLY_IN_PROGRESS = 12502;

  private static final int GET_SERVICE = 46;
  private static final String BROKER = "com.google.android.gms.common.internal.IGmsServiceBroker";
  private static final String BROKER_CALLBACK = "com.google.android.gms.common.internal.IGmsCallbacks";

  /** What a sign-in without more permissions gives: more need Google's authorization, which this does not do. */
  private static final Set<String> SCOPES = Set.of("openid", "email", "profile",
      "https://www.googleapis.com/auth/userinfo.email", "https://www.googleapis.com/auth/userinfo.profile");

  private GmsSignInBinders() {}

  static void register(Application app, SignInFlow flow, Function<Wants, PendingIntent> screen) {
    Signature certificate = new Signature(Base64.getDecoder().decode(GMS_CERTIFICATE));
    ComponentName older = new ComponentName(GMS, GMS + ".auth.api.signin.service.SignInService");
    ComponentName identity = new ComponentName(GMS, GMS + ".auth.api.identity.service.signin.SignInService");
    String olderStart = GMS + ".auth.api.signin.service.START", identityStart = GMS + ".auth.api.identity.service.signin.START";
    boolean maps = showsMaps(app);
    if (maps) System.err.println("apksim: google-sign-in: this app shows Google Maps, so One Tap answers that Play services is too old");
    ExternalBinders.registerPackage(app, maps ? pack(GMS, "12.8.74", 12_874_000L, certificate)
            : pack(GMS, "26.48.32 (260800-1038320082)", 264_832_038L, certificate), List.of(),
        List.of(service(older, olderStart), service(identity, identityStart)));
    ExternalBinders.registerPackage(app, pack(VENDING, "55.0.19-34", 85_501_940L, certificate), List.of(), List.of());
    ExternalBinders.register(older, i -> olderStart.equals(i.getAction()) || older.equals(i.getComponent()), i -> new Older(flow));
    ExternalBinders.register(identity, i -> identityStart.equals(i.getAction()) || identity.equals(i.getComponent()), i -> new Identity(flow, screen));
    ExternalBinders.refuseOthers(GMS);
    ExternalBinders.refuseOthers(VENDING);
  }

  /**
   * Whether the app has a Google Maps key. The Maps library loads its code out of the Play services package when that is
   * version 13.4 or later, and throws where there is none. Told of an older one it reports "needs an update", as it
   * should here. Identity (One Tap) asks for 17.8, so in such an app it reports the same; the other two ways in work.
   */
  private static boolean showsMaps(Application app) {
    try {
      Bundle data = app.getPackageManager().getApplicationInfo(app.getPackageName(), PackageManager.GET_META_DATA).metaData;
      return data != null && (data.containsKey("com.google.android.geo.API_KEY") || data.containsKey("com.google.android.maps.v2.API_KEY"));
    } catch (PackageManager.NameNotFoundException e) {
      return false;
    }
  }

  private static PackageInfo pack(String name, String version, long code, Signature certificate) {
    PackageInfo p = new PackageInfo();
    p.packageName = name;
    p.versionName = version;
    p.setLongVersionCode(code);
    p.signatures = new Signature[] {certificate};
    p.applicationInfo = new ApplicationInfo();
    p.applicationInfo.packageName = name;
    p.applicationInfo.name = name;
    p.applicationInfo.enabled = true;
    p.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_INSTALLED;
    return p;
  }

  private static ResolveInfo service(ComponentName name, String action) {
    ResolveInfo r = new ResolveInfo();
    r.serviceInfo = new ServiceInfo();
    r.serviceInfo.packageName = name.getPackageName();
    r.serviceInfo.name = name.getClassName();
    r.serviceInfo.exported = true;
    r.serviceInfo.enabled = true;
    r.filter = new IntentFilter(action);
    return r;
  }

  // ---- What an app asks for ----

  /** A GoogleSignInOptions. */
  static Wants wants(Fields options, boolean silent) {
    if (options == null) return new Wants(null, null, null, false, silent, null, "the request has no options");
    String refused = null;
    if (options.flag(5)) refused = "the app wants a code for its server (requestServerAuthCode), which only Google Play services can give";
    for (String s : scopes(options)) {
      if (!SCOPES.contains(s)) refused = "the app wants the permission " + s + ", which only Google Play services can give";
    }
    android.accounts.Account named = options.parcelable(3, android.accounts.Account.CREATOR);
    String server = options.flag(4) ? options.string(7) : null;
    if (options.flag(4) && server == null) refused = "the app wants an ID token but names no server client id";
    return new Wants(server, null, options.string(8), false, silent, named == null ? null : named.name, refused);
  }

  static List<String> scopes(Fields options) {
    List<String> out = new ArrayList<>();
    if (options != null) for (Fields s : options.list(2)) out.add(String.valueOf(s.string(2)));
    return out;
  }

  // ---- What it gets ----

  /** A GoogleSignInAccount's fields; as on a phone, the email and the profile are there only if asked for. */
  static Consumer<Parcel> account(Account a, SignedIn token, List<String> scopes) {
    boolean email = scopes.contains("email") || scopes.contains("https://www.googleapis.com/auth/userinfo.email");
    boolean profile = scopes.contains("profile") || scopes.contains("https://www.googleapis.com/auth/userinfo.profile");
    List<Consumer<Parcel>> granted = new ArrayList<>();
    for (String s : scopes) {
      granted.add(q -> {
        SafeParcels.put(q, 1, 1);
        SafeParcels.put(q, 2, s);
      });
    }
    return p -> {
      SafeParcels.put(p, 1, 3);
      SafeParcels.put(p, 2, a.id());
      if (token != null) SafeParcels.put(p, 3, token.idToken());
      if (email) SafeParcels.put(p, 4, a.email());
      if (profile) {
        SafeParcels.put(p, 5, a.name());
        if (a.picture() != null) SafeParcels.put(p, 6, Uri.parse(a.picture()));
      }
      SafeParcels.put(p, 8, token != null ? token.expires() : System.currentTimeMillis() / 1000 + 3600);
      SafeParcels.put(p, 9, a.id());
      SafeParcels.list(p, 10, granted);
      if (profile) {
        SafeParcels.put(p, 11, a.givenName());
        SafeParcels.put(p, 12, a.familyName());
      }
    };
  }

  /** Identity's SignInCredential. */
  static Consumer<Parcel> credential(Account a, SignedIn token) {
    return p -> {
      SafeParcels.put(p, 1, a.email());
      SafeParcels.put(p, 2, a.name());
      SafeParcels.put(p, 3, a.givenName());
      SafeParcels.put(p, 4, a.familyName());
      if (a.picture() != null) SafeParcels.put(p, 5, Uri.parse(a.picture()));
      SafeParcels.put(p, 7, token.idToken());
    };
  }

  static Consumer<Parcel> status(int code, String message) {
    return p -> {
      SafeParcels.put(p, 1, code);
      SafeParcels.put(p, 2, message);
    };
  }

  static int olderCode(End end) {
    return switch (end) {
      case CANCELLED, GONE -> SIGN_IN_CANCELLED;
      case NO_ACCOUNT, SIGN_IN_AGAIN -> SIGN_IN_REQUIRED;
      case NOT_SERVED -> DEVELOPER_ERROR;
      case BUSY -> SIGN_IN_CURRENTLY_IN_PROGRESS;
      case NETWORK -> NETWORK_ERROR;
      case FAILED -> SIGN_IN_FAILED;
    };
  }

  static int identityCode(End end) {
    return switch (end) {
      case CANCELLED, NO_ACCOUNT, BUSY, GONE -> CANCELED;
      case NOT_SERVED -> DEVELOPER_ERROR;
      case NETWORK -> NETWORK_ERROR;
      case SIGN_IN_AGAIN, FAILED -> INTERNAL_ERROR;
    };
  }

  private static void call(IBinder callback, String descriptor, int code, Consumer<Parcel> arguments) {
    if (callback == null) return;
    Parcel p = Parcel.obtain(), r = Parcel.obtain();
    try {
      p.writeInterfaceToken(descriptor);
      arguments.accept(p);
      callback.transact(code, p, r, 0);
    } catch (RemoteException e) {
      // the client is gone
    } finally {
      p.recycle();
      r.recycle();
    }
  }

  // ---- The services ----

  /** The handshake every Play services client makes, and calls this does not know. */
  private abstract static class Service extends Binder {
    private final String descriptor;

    Service(String descriptor) {
      this.descriptor = descriptor;
      attachInterface(null, descriptor);
    }

    /** Whether it knew the call. */
    abstract boolean call(int code, IBinder callback, Parcel data);

    /** Names and versions of what the client may use, or null for a client older than features. */
    abstract Object[][] features();

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
      if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags);
      if (code == GET_SERVICE) {
        data.enforceInterface(BROKER);
        connected(data.readStrongBinder());
      } else {
        data.enforceInterface(descriptor);
        if (!call(code, data.readStrongBinder(), data)) {
          // Thrown to the client, whose task fails with it: an answer that never comes would hang the app.
          SignInFlow.log("does not know call " + code + " of " + descriptor);
          throw new UnsupportedOperationException("not supported by apksim");
        }
      }
      if (reply != null) reply.writeNoException();
      return true;
    }

    private void connected(IBinder callback) {
      Object[][] features = features();
      GmsSignInBinders.call(callback, BROKER_CALLBACK, features == null ? 1 : 3, p -> {
        p.writeInt(SUCCESS);
        p.writeStrongBinder(this);
        if (features == null) {
          p.writeInt(1);
          new Bundle().writeToParcel(p, 0);
          return;
        }
        List<Consumer<Parcel>> list = new ArrayList<>();
        for (Object[] f : features) {
          list.add(q -> {
            SafeParcels.put(q, 1, (String) f[0]);
            SafeParcels.put(q, 2, -1);
            SafeParcels.put(q, 3, (long) f[1]);
          });
        }
        SafeParcels.argument(p, q -> {  // a ConnectionInfo
          SafeParcels.put(q, 1, new Bundle());
          SafeParcels.list(q, 2, list);
          SafeParcels.put(q, 3, 0);
        });
      });
    }
  }

  private static final class Older extends Service {
    private static final String CALLBACK = GMS + ".auth.api.signin.internal.ISignInCallbacks";
    private final SignInFlow flow;

    Older(SignInFlow flow) {
      super(GMS + ".auth.api.signin.internal.ISignInService");
      this.flow = flow;
    }

    @Override
    Object[][] features() {
      return null;
    }

    @Override
    boolean call(int code, IBinder callback, Parcel data) {
      switch (code) {
        case 101 -> {  // silentSignIn
          Fields options = SafeParcels.argument(data);
          Wants w = wants(options, true);
          List<String> scopes = scopes(options);
          flow.silent(w, new SignInFlow.Answer() {
            @Override
            public void account(Account a, SignedIn token) {
              GmsSignInBinders.call(callback, CALLBACK, 101, p -> {
                SafeParcels.argument(p, GmsSignInBinders.account(a, token, scopes));
                SafeParcels.argument(p, status(SUCCESS, null));
              });
            }

            @Override
            public void end(End end) {
              GmsSignInBinders.call(callback, CALLBACK, 101, p -> {
                p.writeInt(0);
                SafeParcels.argument(p, status(olderCode(end), null));
              });
            }
          });
        }
        case 102 -> {  // signOut
          flow.accounts().setSignedIn(null);
          GmsSignInBinders.call(callback, CALLBACK, 102, p -> SafeParcels.argument(p, status(SUCCESS, null)));
        }
        case 103 -> flow.revoke(end -> GmsSignInBinders.call(callback, CALLBACK, 103,
            p -> SafeParcels.argument(p, status(end == null ? SUCCESS : olderCode(end), null))));
        default -> {
          return false;
        }
      }
      return true;
    }
  }

  private static final class Identity extends Service {
    private static final String INTERNAL = GMS + ".auth.api.identity.internal.";
    private final SignInFlow flow;
    private final Function<Wants, PendingIntent> screen;

    Identity(SignInFlow flow, Function<Wants, PendingIntent> screen) {
      super(INTERNAL + "ISignInService");
      this.flow = flow;
      this.screen = screen;
    }

    @Override
    Object[][] features() {
      return new Object[][] {{"auth_api_credentials_begin_sign_in", 9L}, {"auth_api_credentials_sign_out", 2L},
          {"auth_api_credentials_get_sign_in_intent", 6L}};
    }

    @Override
    boolean call(int code, IBinder callback, Parcel data) {
      switch (code) {
        case 1 -> {  // beginSignIn
          Fields request = SafeParcels.argument(data);
          Fields google = request == null ? null : request.object(2);
          boolean asked = google != null && google.flag(1);
          Wants w = !asked ? null : new Wants(google.string(2), google.string(3), null, google.flag(4, true), request.flag(4), null, refused(google, 2));
          int answer = !asked ? CANCELED : flow.unserved(w) ? DEVELOPER_ERROR
              : w.knownOnly() && flow.accounts().list().isEmpty() ? CANCELED : SUCCESS;
          GmsSignInBinders.call(callback, INTERNAL + "IBeginSignInCallback", 1, p -> {
            SafeParcels.argument(p, status(answer, answer == CANCELED ? "Cannot find a matching credential." : null));
            if (answer == SUCCESS) SafeParcels.argument(p, q -> SafeParcels.put(q, 1, screen.apply(w)));
            else p.writeInt(0);
          });
        }
        case 2 -> {  // signOut
          flow.accounts().setSignedIn(null);
          GmsSignInBinders.call(callback, GMS + ".common.api.internal.IStatusCallback", 1, p -> SafeParcels.argument(p, status(SUCCESS, null)));
        }
        case 3 -> {  // getSignInIntent
          Fields request = SafeParcels.argument(data);
          Wants w = request == null ? null
              : new Wants(request.string(1), request.string(4), request.string(2), false, false, null, refused(request, 1));
          boolean ok = w != null && !flow.unserved(w);
          GmsSignInBinders.call(callback, INTERNAL + "IGetSignInIntentCallback", 1, p -> {
            SafeParcels.argument(p, status(ok ? SUCCESS : DEVELOPER_ERROR, null));
            if (ok) {
              p.writeInt(1);
              screen.apply(w).writeToParcel(p, 0);
            } else {
              p.writeInt(0);
            }
          });
        }
        // Older clients ask without looking for the feature.
        case 4 -> GmsSignInBinders.call(callback, INTERNAL + "IGetPhoneNumberHintIntentCallback", 1, p -> {
          SafeParcels.argument(p, status(API_NOT_CONNECTED, "not supported by apksim"));
          p.writeInt(0);
        });
        default -> {
          return false;
        }
      }
      return true;
    }

    private static String refused(Fields f, int serverClientId) {
      return f.string(serverClientId) == null ? "the app wants an ID token but names no server client id" : null;
    }
  }
}
