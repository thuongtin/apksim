package dev.apksim;

import dev.apksim.GoogleAccounts.Account;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * OpenID Connect's authorization code flow with PKCE, as an installed app does it (RFC 8252), and the checks its ID token
 * must pass before an app gets it. All of it is the user's own OAuth client talking to Google: nothing here says it is
 * the app, Play services or a phone.
 *
 * <p>It uses its own connections, so the app's network tap, recordings and mocks do not see a token.
 */
final class GoogleOAuth {
  enum Why {
    /** Google could not be reached. */
    NETWORK,
    /** The person said no in the browser. */
    DENIED,
    /** The refresh token no longer works: sign in again. */
    SIGN_IN_AGAIN,
    /** Refused, or an answer that does not pass its checks. */
    REFUSED
  }

  static final class Failed extends Exception {
    final Why why;

    Failed(Why why, String message) {
      super(message);
      this.why = why;
    }
  }

  /** What a sign-in gave: the account, its ID token, and when that ends (epoch seconds). */
  record SignedIn(Account account, String idToken, long expires) {
    /** Not the token. */
    @Override
    public String toString() {
      return "SignedIn[" + account.email() + "]";
    }
  }

  /** One visit to the browser. */
  record Visit(String url, String redirect, String state, String verifier, String nonce, String hostedDomain) {
    /** The address's query is this sign-in's alone. */
    @Override
    public String toString() {
      return "Visit[" + redirect + "]";
    }
  }

  private static final int MAX_ANSWER = 1 << 20;
  private static final long SKEW_SECONDS = 300;

  private final GoogleSignInConfig config;
  private final SecureRandom random = new SecureRandom();
  private JSONObject endpoints;
  private Map<String, PublicKey> keys = Map.of();

  GoogleOAuth(GoogleSignInConfig config) {
    this.config = config;
  }

  /**
   * The address to open in the browser. {@code nonce}: the app's, or null; a token without the nonce the app did not ask
   * for is what apps and Firebase expect, and PKCE and the state tie the answer to this visit. {@code email}: the account
   * chosen here, or null to add one.
   */
  Visit visit(String redirect, String nonce, String email, String hostedDomain) throws Failed {
    byte[] secret = new byte[32], mark = new byte[32];
    random.nextBytes(secret);
    random.nextBytes(mark);
    String verifier = b64(secret), state = b64(mark);
    Map<String, String> q = new LinkedHashMap<>();
    q.put("client_id", config.clientId());
    q.put("redirect_uri", redirect);
    q.put("response_type", "code");
    q.put("scope", "openid email profile");
    q.put("state", state);
    q.put("code_challenge", b64(sha256(verifier)));
    q.put("code_challenge_method", "S256");
    q.put("access_type", "offline");
    if (nonce != null) q.put("nonce", nonce);
    if (hostedDomain != null) q.put("hd", hostedDomain);
    if (email != null) q.put("login_hint", email);
    else q.put("prompt", "select_account consent");  // consent: Google gives a refresh token only then
    String at = endpoint("authorization_endpoint");
    return new Visit(at + (at.contains("?") ? "&" : "?") + form(q), redirect, state, verifier, nonce, hostedDomain);
  }

  /** The redirect's query, answered: whether it is this visit's is the caller's to check with {@link #isAnswerTo}. */
  SignedIn finish(Visit visit, Map<String, String> answer) throws Failed {
    String error = answer.get("error");
    if (error != null) {
      throw error.equals("access_denied") ? new Failed(Why.DENIED, "access_denied") : new Failed(Why.REFUSED, "the browser came back with " + word(error));
    }
    String iss = answer.get("iss");
    if (iss != null && !isIssuer(iss)) throw new Failed(Why.REFUSED, "the answer names another issuer");
    if (answer.get("code") == null) throw new Failed(Why.REFUSED, "the browser came back without a code");
    Map<String, String> q = client();
    q.put("grant_type", "authorization_code");
    q.put("code", answer.get("code"));
    q.put("redirect_uri", visit.redirect());
    q.put("code_verifier", visit.verifier());
    return signedIn(token(q), visit.nonce(), visit.hostedDomain(), null);
  }

  static boolean isAnswerTo(Visit visit, Map<String, String> answer) {
    String state = answer.get("state");
    return state != null && MessageDigest.isEqual(state.getBytes(StandardCharsets.UTF_8), visit.state().getBytes(StandardCharsets.UTF_8));
  }

  /** A new ID token without the person: it has no nonce, so an app that asks for one needs a visit. */
  SignedIn refresh(Account account, String hostedDomain) throws Failed {
    if (account.refreshToken() == null) throw new Failed(Why.SIGN_IN_AGAIN, "no refresh token");
    Map<String, String> q = client();
    q.put("grant_type", "refresh_token");
    q.put("refresh_token", account.refreshToken());
    JSONObject answer = token(q);
    if (answer.optString("id_token", "").isEmpty()) throw new Failed(Why.SIGN_IN_AGAIN, "the refresh gave no ID token");
    return signedIn(answer, null, hostedDomain, account);
  }

  /**
   * Takes back what the person allowed; a token Google no longer knows is as good as revoked. Any other answer fails, so
   * that the caller keeps the token to try again with.
   */
  void revoke(Account account) throws Failed {
    if (account.refreshToken() == null) return;
    Answer a = post(endpoint("revocation_endpoint"), Map.of("token", account.refreshToken()));
    if (a.status() == 200) return;
    String error = word(a.json().optString("error", "no reason"));
    if (a.status() == 400 && error.equals("invalid_token")) return;
    throw new Failed(isPassing(a) ? Why.NETWORK : Why.REFUSED, "revoking: HTTP " + a.status() + ", " + error);
  }

  /** Whether the same request may get another answer later. */
  private static boolean isPassing(Answer a) {
    return a.status() >= 500 || a.status() == 429;
  }

  private Map<String, String> client() {
    Map<String, String> q = new LinkedHashMap<>();
    q.put("client_id", config.clientId());
    if (config.clientSecret() != null) q.put("client_secret", config.clientSecret());
    return q;
  }

  private JSONObject token(Map<String, String> q) throws Failed {
    Answer a = post(endpoint("token_endpoint"), q);
    JSONObject j = a.json();
    if (a.status() == 200) return j;
    String error = word(j.optString("error", "no reason"));
    if (isPassing(a)) throw new Failed(Why.NETWORK, "HTTP " + a.status() + ", " + error);
    throw new Failed(error.equals("invalid_grant") ? Why.SIGN_IN_AGAIN : Why.REFUSED, "HTTP " + a.status() + ", " + error);
  }

  // ---- The ID token ----

  private SignedIn signedIn(JSONObject answer, String nonce, String hostedDomain, Account same) throws Failed {
    String token = answer.optString("id_token", "");
    JSONObject c = verify(token, nonce, hostedDomain);
    if (same != null && !same.id().equals(c.optString("sub"))) throw new Failed(Why.REFUSED, "the refreshed token is another account's");
    String email = c.optString("email", "");
    if (email.isEmpty()) throw new Failed(Why.REFUSED, "the ID token has no email");
    String refresh = answer.optString("refresh_token", "");
    return new SignedIn(new Account(c.optString("sub"), email, claim(c, "name", same == null ? null : same.name()),
        claim(c, "given_name", same == null ? null : same.givenName()), claim(c, "family_name", same == null ? null : same.familyName()),
        claim(c, "picture", same == null ? null : same.picture()), refresh.isEmpty() ? null : refresh), token, c.optLong("exp"));
  }

  private static String claim(JSONObject c, String key, String absent) {
    String v = c.optString(key, "");
    return v.isEmpty() ? absent : v;
  }

  /** Signature, issuer, audience, time, nonce and domain: an app never gets a token that would fail its own checks. */
  private JSONObject verify(String token, String nonce, String hostedDomain) throws Failed {
    try {
      String[] part = token.split("\\.", -1);
      if (part.length != 3) throw new Failed(Why.REFUSED, "no ID token in the answer");
      JSONObject head = json(part[0]), c = json(part[1]);
      if (!"RS256".equals(head.optString("alg"))) throw new Failed(Why.REFUSED, "the ID token is not signed with RS256");
      Signature s = Signature.getInstance("SHA256withRSA", "SunRsaSign");
      s.initVerify(key(head.optString("kid")));
      s.update((part[0] + "." + part[1]).getBytes(StandardCharsets.US_ASCII));
      if (!s.verify(Base64.getUrlDecoder().decode(part[2]))) throw new Failed(Why.REFUSED, "the ID token's signature is wrong");
      if (!isIssuer(c.optString("iss"))) throw new Failed(Why.REFUSED, "the ID token is another issuer's");
      if (!(c.opt("aud") instanceof String aud) || !aud.equals(config.clientId())) {
        throw new Failed(Why.REFUSED, "the ID token is for another client");
      }
      long now = System.currentTimeMillis() / 1000;
      if (c.optLong("exp") <= now || c.optLong("iat") > now + SKEW_SECONDS) throw new Failed(Why.REFUSED, "the ID token's times are wrong");
      if (c.optString("sub").isEmpty()) throw new Failed(Why.REFUSED, "the ID token names nobody");
      if (nonce != null && !nonce.equals(c.optString("nonce"))) throw new Failed(Why.REFUSED, "the ID token has another nonce");
      if (hostedDomain != null && !hostedDomain.equals("*") && !hostedDomain.equalsIgnoreCase(c.optString("hd"))) {
        throw new Failed(Why.REFUSED, "the account is not of the domain the app asked for");
      }
      return c;
    } catch (GeneralSecurityException | JSONException | IllegalArgumentException e) {
      throw new Failed(Why.REFUSED, "the ID token cannot be read (" + e.getClass().getSimpleName() + ")");
    }
  }

  private boolean isIssuer(String iss) {
    return config.issuer().equals(iss) || (config.issuer().equals(GoogleSignInConfig.GOOGLE) && "accounts.google.com".equals(iss));
  }

  private synchronized PublicKey key(String kid) throws Failed {
    if (!keys.containsKey(kid)) keys = keys();  // not there yet, or Google changed its keys
    PublicKey k = keys.get(kid);
    if (k == null) throw new Failed(Why.REFUSED, "the ID token is signed with a key that is not the issuer's");
    return k;
  }

  private Map<String, PublicKey> keys() throws Failed {
    Map<String, PublicKey> out = new HashMap<>();
    JSONArray list = get(endpoint("jwks_uri")).optJSONArray("keys");
    for (int i = 0; list != null && i < list.length(); i++) {
      JSONObject k = list.optJSONObject(i);
      if (k == null || !"RSA".equals(k.optString("kty")) || !"sig".equals(k.optString("use", "sig"))) continue;
      try {
        BigInteger n = new BigInteger(1, Base64.getUrlDecoder().decode(k.optString("n")));
        BigInteger e = new BigInteger(1, Base64.getUrlDecoder().decode(k.optString("e")));
        if (n.bitLength() < 2048) continue;
        out.put(k.optString("kid"), KeyFactory.getInstance("RSA", "SunRsaSign").generatePublic(new RSAPublicKeySpec(n, e)));
      } catch (GeneralSecurityException | IllegalArgumentException e) {
        // a key this cannot use: a token signed with it is refused above
      }
    }
    return out;
  }

  // ---- HTTP ----

  /** From the issuer's discovery document, read once. */
  private synchronized String endpoint(String name) throws Failed {
    if (endpoints == null) {
      JSONObject d = get(config.issuer() + "/.well-known/openid-configuration");
      if (!config.issuer().equals(d.optString("issuer"))) throw new Failed(Why.REFUSED, "the discovery document is another issuer's");
      endpoints = d;
    }
    String at = endpoints.optString(name, "");
    try {
      if (GoogleSignInConfig.allowed(URI.create(at))) return at;
    } catch (IllegalArgumentException e) {
      // said below
    }
    throw new Failed(Why.REFUSED, "the issuer gives no usable " + name);
  }

  private record Answer(int status, byte[] body) {
    JSONObject json() throws Failed {
      try {
        return new JSONObject(new String(body, StandardCharsets.UTF_8));
      } catch (JSONException e) {
        throw new Failed(status == 200 ? Why.REFUSED : Why.NETWORK, "HTTP " + status + ", not JSON");
      }
    }
  }

  private JSONObject get(String url) throws Failed {
    Answer a = send(HttpRequest.newBuilder(URI.create(url)).GET());
    if (a.status() != 200) throw new Failed(Why.NETWORK, "HTTP " + a.status() + " from " + URI.create(url).getHost());
    return a.json();
  }

  private Answer post(String url, Map<String, String> q) throws Failed {
    return send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(form(q))));
  }

  /** The JVM's proxy settings hold here too; `--no-network` and a replayed network mean there is no Google. */
  private Answer send(HttpRequest.Builder b) throws Failed {
    if (dev.apksim.net.Net.offline() || dev.apksim.net.Net.replaying()) throw new Failed(Why.NETWORK, "this instance has no network");
    HttpRequest r = b.timeout(Duration.ofSeconds(20)).header("Accept", "application/json").build();
    try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build()) {
      HttpResponse<InputStream> a = http.send(r, HttpResponse.BodyHandlers.ofInputStream());
      try (InputStream in = a.body()) {
        byte[] body = in.readNBytes(MAX_ANSWER + 1);
        if (body.length > MAX_ANSWER) throw new Failed(Why.REFUSED, "an answer over 1 MB");
        return new Answer(a.statusCode(), body);
      }
    } catch (IOException e) {
      throw new Failed(Why.NETWORK, r.uri().getHost() + ": " + e.getClass().getSimpleName());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Failed(Why.NETWORK, "interrupted");
    }
  }

  private static String form(Map<String, String> q) {
    StringBuilder b = new StringBuilder();
    q.forEach((k, v) -> b.append(b.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
    return b.toString();
  }

  private static JSONObject json(String part) throws JSONException {
    return new JSONObject(new String(Base64.getUrlDecoder().decode(part), StandardCharsets.UTF_8));
  }

  private static String b64(byte[] b) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }

  private static byte[] sha256(String s) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.US_ASCII));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** An error code from outside, fit for a log line. */
  private static String word(String s) {
    return s.matches("[a-zA-Z0-9_ ]{1,60}") ? s : "an unreadable error";
  }
}
