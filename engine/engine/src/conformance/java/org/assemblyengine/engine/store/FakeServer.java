package org.assemblyengine.engine.store;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// A sync mod that answers `GET /v1/info` with the info of the engine's protocol and every other
/// request with one status and body, on a free port of 127.0.0.1, and remembers each request it got
/// as its request line and its `Authorization` header. A fetch asks for the info before it asks for
/// anything else, so a mod that answered everything alike would be refused as one whose info is not
/// an info.
final class FakeServer implements AutoCloseable {
  private static final Path INFO =
      Path.of(
          System.getProperty("assembly.fixtureRoot"), "streamed-fetch", "info", "response.json");

  private final HttpServer server;
  private final List<String> requests = new ArrayList<>();

  FakeServer(int status, byte[] body) throws IOException {
    byte[] info = Files.readAllBytes(INFO);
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
                    + exchange.getRequestHeaders().getFirst("Authorization")
                    + (exchange.getRequestHeaders().containsKey("Assembly-Protocol")
                        ? "\nAssembly-Protocol: "
                            + exchange.getRequestHeaders().getFirst("Assembly-Protocol")
                        : ""));
          }

          boolean asksForInfo = exchange.getRequestURI().getRawPath().equals("/v1/info");
          byte[] answer = asksForInfo ? info : body;
          int code = asksForInfo ? 200 : status;
          exchange.sendResponseHeaders(code, answer.length == 0 ? -1 : answer.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(answer);
          }
        });
    server.start();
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
