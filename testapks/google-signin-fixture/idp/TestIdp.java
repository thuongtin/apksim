import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small OpenID provider for scripts/google-sign-in-check.py: made-up people, a key made at each start, this Mac only.
 * It is strict where Google is (registered redirects, PKCE, one use of a code). The same port has an app's backend
 * (/backend/verify) and as much of Firebase Auth's REST API as signInWithCredential needs.
 *
 * <p>java TestIdp.java CLIENT_ID [REDIRECT_URI...]: prints "port N"; no redirect URIs is a Desktop client. The person is
 * the authorize address's extra parameter: as=alice, as=bob, or as=deny.
 */
public final class TestIdp {
  private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
  private static final Map<String, Map<String, String>> codes = new ConcurrentHashMap<>();
  private static final Map<String, String> refresh = new ConcurrentHashMap<>();
  private static KeyPair key;
  private static String issuer, client;
  private static String[] redirects;
  /** /test/mode?m=: ok, badsig, wrongaud, down, or what revoking gets: busy, refused. */
  private static volatile String mode = "ok";
  private static volatile String always;
  private static volatile int refreshes;

  public static void main(String[] a) throws Exception {
    client = a[0];
    redirects = Arrays.copyOfRange(a, 1, a.length);
    KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
    g.initialize(2048);
    key = g.generateKeyPair();
    HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    issuer = "http://127.0.0.1:" + s.getAddress().getPort();
    s.createContext("/", TestIdp::serve);
    s.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    s.start();
    System.out.println("port " + s.getAddress().getPort());
  }

  private static void serve(HttpExchange x) {
    try (x) {
      String path = x.getRequestURI().getPath();
      String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      Map<String, String> q = form(x.getRequestMethod().equals("GET") ? x.getRequestURI().getRawQuery() : body);
      if (mode.equals("down") && !path.startsWith("/test/")) {
        answer(x, 503, "text/plain", "down");
        return;
      }
      switch (path) {
        case "/.well-known/openid-configuration" -> json(x, 200, "{\"issuer\":\"" + issuer + "\",\"authorization_endpoint\":\"" + issuer
            + "/authorize\",\"token_endpoint\":\"" + issuer + "/token\",\"revocation_endpoint\":\"" + issuer + "/revoke\",\"jwks_uri\":\"" + issuer + "/jwks\"}");
        case "/jwks" -> {
          RSAPublicKey k = (RSAPublicKey) key.getPublic();
          json(x, 200, "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\"test\",\"n\":\"" + number(k.getModulus())
              + "\",\"e\":\"" + number(k.getPublicExponent()) + "\"}]}");
        }
        case "/authorize" -> authorize(x, q);
        case "/token" -> token(x, q);
        case "/revoke" -> {
          if (mode.equals("busy")) json(x, 429, "{\"error\":\"rate_limit_exceeded\"}");
          else if (mode.equals("refused")) json(x, 400, "{\"error\":\"invalid_request\"}");
          else if (refresh.remove(String.valueOf(q.get("token"))) == null) json(x, 400, "{\"error\":\"invalid_token\"}");
          else json(x, 200, "{}");
        }
        case "/backend/verify" -> {
          String email = verified(q.get("id_token"), q.get("audience"));
          answer(x, email == null ? 401 : 200, "text/plain", email == null ? "refused" : "ok:" + email);
        }
        case "/test/mode" -> {
          mode = q.get("m");
          answer(x, 200, "text/plain", mode);
        }
        case "/test/as" -> {  // who an authorize address without "as" is for: a browser nobody clicks in
          always = q.get("who");
          answer(x, 200, "text/plain", "ok");
        }
        case "/test/forget" -> {  // every refresh token stops working
          refresh.clear();
          answer(x, 200, "text/plain", "ok");
        }
        case "/test/refreshes" -> answer(x, 200, "text/plain", String.valueOf(refreshes));
        default -> firebase(x, path, body);
      }
    } catch (Exception e) {
      System.err.println("idp: " + e);
    }
  }

  private static void authorize(HttpExchange x, Map<String, String> q) throws Exception {
    String redirect = String.valueOf(q.get("redirect_uri")), as = q.getOrDefault("as", always);
    boolean registered = redirects.length == 0 ? redirect.matches("http://(127\\.0\\.0\\.1|localhost):\\d+/?") : Arrays.asList(redirects).contains(redirect);
    if (!client.equals(q.get("client_id")) || !registered || !"code".equals(q.get("response_type")) || !"S256".equals(q.get("code_challenge_method"))
        || q.get("code_challenge") == null || !Arrays.asList(String.valueOf(q.get("scope")).split(" ")).contains("openid")) {
      answer(x, 400, "text/plain", "invalid_request");
      return;
    }
    if (as == null) {
      String here = x.getRequestURI().toString().replace("&", "&amp;");
      answer(x, 200, "text/html", "<p><a href=\"" + here + "&amp;as=alice\">alice</a> <a href=\"" + here + "&amp;as=bob\">bob</a> <a href=\"" + here
          + "&amp;as=deny\">deny</a>");
      return;
    }
    String back = "state=" + URLEncoder.encode(q.get("state"), StandardCharsets.UTF_8);
    if (as.equals("deny")) {
      back += "&error=access_denied";
    } else {
      String code = UUID.randomUUID().toString();
      q.put("as", as);
      codes.put(code, q);
      back += "&code=" + code;
    }
    x.getResponseHeaders().set("Location", redirect + "?" + back);
    answer(x, 302, "text/plain", "");
  }

  private static void token(HttpExchange x, Map<String, String> q) throws Exception {
    String person, nonce = null, more = "";
    if ("authorization_code".equals(q.get("grant_type"))) {
      Map<String, String> v = codes.remove(String.valueOf(q.get("code")));
      String challenge = B64.encodeToString(MessageDigest.getInstance("SHA-256").digest(String.valueOf(q.get("code_verifier")).getBytes(StandardCharsets.US_ASCII)));
      if (v == null || !challenge.equals(v.get("code_challenge")) || !v.get("redirect_uri").equals(q.get("redirect_uri"))
          || !client.equals(q.get("client_id"))) {
        json(x, 400, "{\"error\":\"invalid_grant\"}");
        return;
      }
      person = v.get("as");
      nonce = v.get("nonce");
      String r = "test-refresh-" + UUID.randomUUID();
      refresh.put(r, person);
      more = ",\"refresh_token\":\"" + r + "\"";
    } else {
      person = refresh.get(String.valueOf(q.get("refresh_token")));
      if (person == null) {
        json(x, 400, "{\"error\":\"invalid_grant\"}");
        return;
      }
      refreshes++;
    }
    json(x, 200, "{\"access_token\":\"test-access\",\"token_type\":\"Bearer\",\"expires_in\":3600,\"id_token\":\"" + idToken(person, nonce) + "\"" + more + "}");
  }

  private static String idToken(String person, String nonce) throws Exception {
    long now = System.currentTimeMillis() / 1000;
    String name = Character.toUpperCase(person.charAt(0)) + person.substring(1);
    String head = B64.encodeToString("{\"alg\":\"RS256\",\"kid\":\"test\"}".getBytes(StandardCharsets.UTF_8));
    String claims = "{\"iss\":\"" + issuer + "\",\"aud\":\"" + (mode.equals("wrongaud") ? "someone-else" : client) + "\",\"azp\":\"" + client + "\",\"sub\":\"id-"
        + person + "\",\"email\":\"" + person + "@example.com\",\"email_verified\":true,\"name\":\"" + name + " Test\",\"given_name\":\"" + name
        + "\",\"family_name\":\"Test\",\"iat\":" + now + ",\"exp\":" + (now + 3600) + (nonce == null ? "" : ",\"nonce\":\"" + nonce + "\"") + "}";
    String body = head + "." + B64.encodeToString(claims.getBytes(StandardCharsets.UTF_8));
    Signature s = Signature.getInstance("SHA256withRSA");
    s.initSign(key.getPrivate());
    s.update((mode.equals("badsig") ? "x" + body : body).getBytes(StandardCharsets.US_ASCII));
    return body + "." + B64.encodeToString(s.sign());
  }

  /** What a backend checks, as Google's documentation tells it to: the email, or null. */
  private static String verified(String token, String audience) throws Exception {
    String[] p = String.valueOf(token).split("\\.");
    if (p.length != 3) return null;
    Signature s = Signature.getInstance("SHA256withRSA");
    s.initVerify(key.getPublic());
    s.update((p[0] + "." + p[1]).getBytes(StandardCharsets.US_ASCII));
    String claims = new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8);
    boolean ok = s.verify(Base64.getUrlDecoder().decode(p[2])) && issuer.equals(field(claims, "iss")) && String.valueOf(audience).equals(field(claims, "aud"));
    return ok ? field(claims, "email") : null;
  }

  private static void firebase(HttpExchange x, String path, String body) throws Exception {
    if (path.endsWith("verifyAssertion") || path.endsWith("accounts:signInWithIdp")) {
      Map<String, String> post = form(field(body, "postBody"));
      String email = verified(post.get("id_token"), client);
      if (email == null) {
        json(x, 400, "{\"error\":{\"code\":400,\"message\":\"INVALID_IDP_RESPONSE\"}}");
        return;
      }
      String person = email.replaceAll("@.*", "");
      json(x, 200, "{\"providerId\":\"google.com\",\"localId\":\"fb-" + person + "\",\"email\":\"" + email + "\",\"idToken\":\"" + idToken(person, null)
          + "\",\"refreshToken\":\"test-firebase\",\"expiresIn\":\"3600\"}");
    } else if (path.endsWith("getAccountInfo") || path.endsWith("accounts:lookup")) {
      String email = verified(field(body, "idToken"), client);
      json(x, 200, "{\"users\":[{\"localId\":\"fb-" + email.replaceAll("@.*", "") + "\",\"email\":\"" + email + "\"}]}");
    } else {
      json(x, 404, "{\"error\":{\"code\":404,\"message\":\"NOT_FOUND\"}}");
    }
  }

  private static String field(String json, String name) {
    Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
    if (!m.find()) return null;
    String v = m.group(1).replace("\\/", "/");
    Matcher u = Pattern.compile("\\\\u([0-9a-fA-F]{4})").matcher(v);
    return u.replaceAll(r -> Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(r.group(1), 16))));
  }

  private static String number(BigInteger n) {
    byte[] b = n.toByteArray();
    return B64.encodeToString(b[0] == 0 ? Arrays.copyOfRange(b, 1, b.length) : b);
  }

  private static Map<String, String> form(String q) {
    Map<String, String> out = new TreeMap<>();
    for (String p : String.valueOf(q).split("&")) {
      int eq = p.indexOf('=');
      if (eq > 0) out.put(URLDecoder.decode(p.substring(0, eq), StandardCharsets.UTF_8), URLDecoder.decode(p.substring(eq + 1), StandardCharsets.UTF_8));
    }
    return out;
  }

  private static void json(HttpExchange x, int status, String text) throws Exception {
    answer(x, status, "application/json", text);
  }

  private static void answer(HttpExchange x, int status, String type, String text) throws Exception {
    byte[] b = text.getBytes(StandardCharsets.UTF_8);
    x.getResponseHeaders().set("Content-Type", type);
    x.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
    if (b.length > 0) x.getResponseBody().write(b);
  }
}
