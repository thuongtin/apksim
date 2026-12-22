package dev.apksim.web;

import android.webkit.WebResourceError;
import android.webkit.WebViewClient;

/** The network stack's errors ({@code net::ERR_...}) as WebViewClient's codes, as Android's WebView maps them. */
final class WebErrors {
  private WebErrors() {}

  static final class Failure extends WebResourceError {
    public Object $$robo$getData() {
      return WebShadows.data(WebResourceError.class, this);
    }

    private final String text;

    Failure(String text) {
      this.text = text;
    }

    @Override
    public int getErrorCode() {
      return code(text);
    }

    @Override
    public CharSequence getDescription() {
      return text;
    }
  }

  static int code(String text) {
    String e = text.startsWith("net::ERR_") ? text.substring(9) : text;
    return switch (e) {
      case "NAME_NOT_RESOLVED", "INTERNET_DISCONNECTED", "NAME_RESOLUTION_FAILED" -> WebViewClient.ERROR_HOST_LOOKUP;
      case "UNSUPPORTED_AUTH_SCHEME" -> WebViewClient.ERROR_UNSUPPORTED_AUTH_SCHEME;
      case "INVALID_AUTH_CREDENTIALS", "MISSING_AUTH_CREDENTIALS", "MISCONFIGURED_AUTH_ENVIRONMENT" -> WebViewClient.ERROR_AUTHENTICATION;
      case "TUNNEL_CONNECTION_FAILED", "PROXY_AUTH_REQUESTED", "PROXY_AUTH_UNSUPPORTED" -> WebViewClient.ERROR_PROXY_AUTHENTICATION;
      case "CONNECTION_CLOSED", "CONNECTION_RESET", "CONNECTION_REFUSED", "CONNECTION_ABORTED", "CONNECTION_FAILED",
          "ADDRESS_INVALID", "ADDRESS_UNREACHABLE", "SOCKET_NOT_CONNECTED", "PROXY_CONNECTION_FAILED",
          "SOCKS_CONNECTION_FAILED", "NETWORK_CHANGED" -> WebViewClient.ERROR_CONNECT;
      case "TIMED_OUT", "CONNECTION_TIMED_OUT" -> WebViewClient.ERROR_TIMEOUT;
      case "TOO_MANY_REDIRECTS" -> WebViewClient.ERROR_REDIRECT_LOOP;
      case "UNKNOWN_URL_SCHEME", "DISALLOWED_URL_SCHEME" -> WebViewClient.ERROR_UNSUPPORTED_SCHEME;
      case "INVALID_URL" -> WebViewClient.ERROR_BAD_URL;
      case "FILE_NOT_FOUND" -> WebViewClient.ERROR_FILE_NOT_FOUND;
      case "ACCESS_DENIED", "FILE_TOO_BIG" -> WebViewClient.ERROR_FILE;
      case "INSUFFICIENT_RESOURCES" -> WebViewClient.ERROR_TOO_MANY_REQUESTS;
      default -> e.startsWith("SSL_") || e.startsWith("CERT_") ? WebViewClient.ERROR_FAILED_SSL_HANDSHAKE
          : WebViewClient.ERROR_UNKNOWN;
    };
  }
}
