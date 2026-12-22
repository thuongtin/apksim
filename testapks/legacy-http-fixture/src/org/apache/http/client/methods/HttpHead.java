package org.apache.http.client.methods;

/** The app's own copy of a class of org.apache.http.legacy: the library's extends HttpRequestBase and answers "HEAD". */
public class HttpHead extends HttpGet {
  @Override
  public String getMethod() {
    return "app";
  }
}
