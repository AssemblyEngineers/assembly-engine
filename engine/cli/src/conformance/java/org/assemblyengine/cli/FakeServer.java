package org.assemblyengine.cli;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

/// A sync mod on a free port of 127.0.0.1 that answers `GET /v1/info` with one status and body, and
/// every other request with another, and remembers each request it got as its request line and its
/// `Authorization` header.
final class FakeServer implements AutoCloseable {
  private final HttpServer server;
  private final List<String> requests = new ArrayList<>();

  /// A mod that answers the info with `infoStatus` and `info` and everything else with `status` and
  /// `body`.
  FakeServer(int status, byte[] body, int infoStatus, byte[] info) throws IOException {
    server =
        HttpServer.create(
            new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          synchronized (requests) {
            requests.add(
                exchange.getRequestMethod()
                    + " "
                    + exchange.getRequestURI().getRawPath()
                    + (exchange.getRequestURI().getRawQuery() == null
                        ? ""
                        : "?" + exchange.getRequestURI().getRawQuery())
                    + "\nAuthorization: "
                    + exchange.getRequestHeaders().getFirst("Authorization"));
          }

          boolean asksForInfo = exchange.getRequestURI().getRawPath().equals("/v1/info");
          answer(exchange, asksForInfo ? infoStatus : status, asksForInfo ? info : body);
        });
    server.start();
  }

  // A redirect names a place on this server, so a client that follows it asks again and the request
  // list shows it.
  private static void answer(HttpExchange exchange, int status, byte[] body) throws IOException {
    if (status >= 300 && status < 400) {
      exchange.getResponseHeaders().add("Location", "/elsewhere");
    }
    exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
    }
  }

  int port() {
    return server.getAddress().getPort();
  }

  /// The requests received, each as a request line, a line feed and the `Authorization` line.
  List<String> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
