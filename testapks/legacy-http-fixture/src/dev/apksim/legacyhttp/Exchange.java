package dev.apksim.legacyhttp;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import org.apache.http.HttpRequest;
import org.apache.http.HttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpHead;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.DefaultConnectionReuseStrategy;
import org.apache.http.impl.DefaultHttpResponseFactory;
import org.apache.http.impl.DefaultHttpServerConnection;
import org.apache.http.impl.client.DefaultHttpClient;
import org.apache.http.params.BasicHttpParams;
import org.apache.http.params.HttpParams;
import org.apache.http.protocol.BasicHttpContext;
import org.apache.http.protocol.BasicHttpProcessor;
import org.apache.http.protocol.HttpContext;
import org.apache.http.protocol.HttpRequestHandler;
import org.apache.http.protocol.HttpRequestHandlerRegistry;
import org.apache.http.protocol.HttpService;
import org.apache.http.protocol.ResponseContent;
import org.apache.http.util.EntityUtils;

/** One GET from the library's client to the library's server, over loopback. */
final class Exchange {
  private Exchange() {}

  static final class Handler implements HttpRequestHandler {
    @Override
    public void handle(HttpRequest request, HttpResponse response, HttpContext context) throws java.io.IOException {
      response.setEntity(new StringEntity("hello " + request.getRequestLine().getUri()));
    }
  }

  /**
   * Two of the library's classes meet in one variable: the frame ApkAot computes there has to name what the library
   * says they share.
   */
  static HttpRequestBase getOrPost(boolean post, String uri) {
    HttpRequestBase request = post ? new HttpPost() : new HttpGet();
    request.setURI(URI.create(uri));
    return request;
  }

  /** The same with HttpHead, of which the app has a copy under another superclass: the library's answers. */
  static HttpRequestBase getOrHead(boolean head, String uri) {
    HttpRequestBase request = head ? new HttpHead() : new HttpGet();
    request.setURI(URI.create(uri));
    return request;
  }

  static String run() {
    if (!"HEAD".equals(getOrHead(true, "http://127.0.0.1/").getMethod())) throw new IllegalStateException("legacyhttp: HttpHead is the app's");
    String[] body = {null};
    Throwable[] failure = {null};
    Thread client = new Thread(() -> {
      try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
        Thread serving = new Thread(() -> serve(server), "server");
        serving.start();
        HttpResponse response = new DefaultHttpClient().execute(getOrPost(false, "http://127.0.0.1:" + server.getLocalPort() + "/fixture"));
        body[0] = response.getStatusLine().getStatusCode() + " " + EntityUtils.toString(response.getEntity());
      } catch (Throwable e) {
        failure[0] = e;
      }
    }, "client");
    client.start();
    try {
      client.join(10000);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
    if (!"200 hello /fixture".equals(body[0])) throw new IllegalStateException("legacyhttp: the exchange gave " + body[0], failure[0]);
    return body[0];
  }

  private static void serve(ServerSocket server) {
    HttpParams params = new BasicHttpParams();
    BasicHttpProcessor processor = new BasicHttpProcessor();
    processor.addInterceptor(new ResponseContent());
    HttpRequestHandlerRegistry handlers = new HttpRequestHandlerRegistry();
    handlers.register("*", new Handler());
    HttpService service = new HttpService(processor, new DefaultConnectionReuseStrategy(), new DefaultHttpResponseFactory());
    service.setHandlerResolver(handlers);
    service.setParams(params);
    try (Socket socket = server.accept()) {
      DefaultHttpServerConnection connection = new DefaultHttpServerConnection();
      connection.bind(socket, params);
      service.handleRequest(connection, new BasicHttpContext(null));
      connection.close();
    } catch (Exception e) {
      android.util.Log.e("legacyhttp", "server", e);
    }
  }
}
