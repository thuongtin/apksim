package dev.apksim;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * {@code --google-sign-in FILE}: the OAuth client its user registered in their own Google Cloud project
 * (docs/google-sign-in.md). apksim has none of its own.
 *
 * <p>{@code redirects}: a Web client's registered loopback addresses, port included; empty for a Desktop client, which
 * takes any loopback port. {@code serves}: server client ids whose apps may be given a token made for {@code clientId}.
 */
record GoogleSignInConfig(String issuer, String clientId, String clientSecret, List<URI> redirects, Set<String> serves) {
  static final String GOOGLE = "https://accounts.google.com";
  private static final Set<String> KEYS = Set.of("client_id", "client_secret", "redirect_uris", "issuer", "serves");

  /** Not the secret. */
  @Override
  public String toString() {
    return "GoogleSignInConfig[" + clientId + "]";
  }

  /** @throws IllegalArgumentException what is wrong with the file, for its user */
  static GoogleSignInConfig read(Path file) {
    String text;
    try {
      if (Files.size(file) > 64 << 10) throw new IllegalArgumentException(file + " is over 64 KB");
      text = Files.readString(file);
    } catch (IOException e) {
      throw new IllegalArgumentException("cannot read " + file + ": " + e.getClass().getSimpleName());
    }
    try {
      JSONObject j = new JSONObject(text);
      for (String k : j.keySet()) if (!KEYS.contains(k)) throw new IllegalArgumentException("unknown key \"" + k + "\"");
      String id = j.optString("client_id", "").trim();
      if (id.isEmpty()) throw new IllegalArgumentException("\"client_id\" is missing");
      String secret = j.optString("client_secret", "").trim();
      if (!secret.isEmpty() && othersMayRead(file)) {
        throw new IllegalArgumentException("others may read " + file + ", which has a client_secret: chmod 600 it");
      }
      String issuer = j.optString("issuer", GOOGLE).trim();
      while (issuer.endsWith("/")) issuer = issuer.substring(0, issuer.length() - 1);
      if (!allowed(URI.create(issuer))) throw new IllegalArgumentException("\"issuer\" is not an https address (http only on this Mac)");
      List<URI> redirects = new ArrayList<>();
      for (String r : strings(j, "redirect_uris")) {
        URI u = URI.create(r);
        if (!"http".equals(u.getScheme()) || !loopback(u) || u.getPort() < 1024 || u.getQuery() != null || u.getFragment() != null) {
          throw new IllegalArgumentException("\"redirect_uris\" takes http://localhost:PORT/PATH, with a port from 1024: " + r);
        }
        redirects.add(u);
      }
      return new GoogleSignInConfig(issuer, id, secret.isEmpty() ? null : secret, List.copyOf(redirects), Set.copyOf(strings(j, "serves")));
    } catch (JSONException e) {
      // Not its message, which quotes the text.
      throw new IllegalArgumentException(file + " is not the JSON docs/google-sign-in.md describes");
    }
  }

  /** Whether an app whose backend checks for {@code serverClientId} may be given a token of this client's. */
  boolean serves(String serverClientId) {
    return clientId.equals(serverClientId) || serves.contains(serverClientId);
  }

  static boolean loopback(URI u) {
    return "localhost".equals(u.getHost()) || "127.0.0.1".equals(u.getHost());
  }

  /** https anywhere; plain http only on this Mac (a test's identity provider). */
  static boolean allowed(URI u) {
    return u.getHost() != null && ("https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && loopback(u)));
  }

  private static List<String> strings(JSONObject j, String key) throws JSONException {
    List<String> out = new ArrayList<>();
    JSONArray a = j.has(key) ? j.getJSONArray(key) : new JSONArray();
    for (int i = 0; i < a.length(); i++) out.add(a.getString(i).trim());
    return out;
  }

  private static boolean othersMayRead(Path file) {
    try {
      Set<PosixFilePermission> p = Files.getPosixFilePermissions(file);
      return p.contains(PosixFilePermission.GROUP_READ) || p.contains(PosixFilePermission.OTHERS_READ);
    } catch (IOException | UnsupportedOperationException e) {
      return true;
    }
  }
}
