package org.assemblyengine.cli;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/// The fake host of a distribution case, on a free port of 127.0.0.1: it serves the files of the
/// case under the path of the distribution file's address, answers 404 for a path it does not
/// serve, and remembers each request in the order it received it. A case can make it answer a path
/// with a status and an empty body, never answer a path, answer a path without end, or change a
/// file of the site when a path is requested.
final class DistributionHost implements AutoCloseable {
  private static final int NOT_FOUND = 404;
  private static final int CHUNK = 1024;

  /// What a case makes the host do beyond serving its files.
  ///
  /// @param served the files by path under the address, with the bytes each is served as
  /// @param statuses a path to the status it is answered with, and for a redirect the place it
  ///   points at
  /// @param hangs the paths the host accepts a request for and never answers
  /// @param endless the paths the host answers with the bytes of its file and then goes on sending
  /// @param closes a path to the number of its first requests whose connection the host closes with
  ///   no status line
  /// @param during a path to the action taken when it is requested
  record Behavior(
      Map<String, byte[]> served,
      Map<String, String> statuses,
      Set<String> hangs,
      Set<String> endless,
      Map<String, Integer> closes,
      Map<String, Runnable> during) {}

  private final HttpServer server;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final List<String> requests = new ArrayList<>();
  // How many more requests for each path the host closes.
  private final Map<String, Integer> closes = new TreeMap<>();

  DistributionHost(String prefix, Behavior behavior) throws IOException {
    closes.putAll(behavior.closes());
    server =
        HttpServer.create(
            new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    server.setExecutor(executor);
    server.createContext("/", exchange -> answer(exchange, prefix, behavior));
    server.start();
  }

  int port() {
    return server.getAddress().getPort();
  }

  /// The requests received, each as `GET` and the path.
  List<String> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  /// Whether this request is one of the first the case has the host close, counting it.
  private boolean closesNow(String path) {
    synchronized (closes) {
      int left = closes.getOrDefault(path, 0);
      closes.put(path, Math.max(left - 1, 0));
      return left > 0;
    }
  }

  private void answer(HttpExchange exchange, String prefix, Behavior behavior) throws IOException {
    String raw = exchange.getRequestURI().getRawPath();
    synchronized (requests) {
      requests.add(exchange.getRequestMethod() + " " + raw);
    }

    String path = raw.startsWith(prefix) ? raw.substring(prefix.length()) : raw;
    Runnable change = behavior.during().get(path);
    if (change != null) {
      change.run();
    }
    if (behavior.hangs().contains(path)) {
      // The exchange stays open until the server stops.
      return;
    }
    if (closesNow(path)) {
      // Closed with no status line sent.
      exchange.close();
      return;
    }

    String status = behavior.statuses().get(path);
    if (status != null) {
      respondWithStatus(exchange, status);
      return;
    }

    byte[] body = behavior.served().get(path);
    if (body == null) {
      exchange.sendResponseHeaders(NOT_FOUND, -1);
      exchange.close();
      return;
    }
    send(exchange, body, behavior.endless().contains(path));
  }

  /// Answers with a status and an empty body, and for a redirect a `Location`.
  private static void respondWithStatus(HttpExchange exchange, String status) throws IOException {
    String[] parts = status.split(" ", 2);
    if (parts.length == 2) {
      exchange.getResponseHeaders().add("Location", parts[1]);
    }
    exchange.sendResponseHeaders(Integer.parseInt(parts[0]), -1);
    exchange.close();
  }

  /// Answers 200 with the body, and when it is endless goes on sending zeros until the client
  /// closes the connection.
  private static void send(HttpExchange exchange, byte[] body, boolean endless) throws IOException {
    exchange.sendResponseHeaders(200, endless ? 0 : body.length == 0 ? -1 : body.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(body);
      if (endless) {
        byte[] filler = new byte[CHUNK];
        while (true) {
          out.write(filler);
        }
      }
    } catch (IOException e) {
      if (!endless) {
        throw e;
      }
      // The client has read what it wanted and closed the connection.
    }
  }

  /// The paths a case lists in one of its files, one to a line.
  static Set<String> paths(Path file) throws IOException {
    var paths = new TreeSet<String>();
    if (Files.exists(file)) {
      paths.addAll(Files.readAllLines(file, StandardCharsets.UTF_8));
    }
    return paths;
  }

  /// The lines of a case's `statuses.txt`: a path, a space, and a status with the place it points
  /// at.
  static Map<String, String> statuses(Path file) throws IOException {
    var statuses = new TreeMap<String, String>();
    if (Files.exists(file)) {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        String[] parts = line.split(" ", 2);
        statuses.put(parts[0], parts[1]);
      }
    }
    return statuses;
  }

  /// The lines of a case's `closes.txt`: a path, a space, and the number of requests to close.
  static Map<String, Integer> counts(Path file) throws IOException {
    var counts = new TreeMap<String, Integer>();
    if (Files.exists(file)) {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        String[] parts = line.split(" ", 2);
        counts.put(parts[0], Integer.parseInt(parts[1]));
      }
    }
    return counts;
  }
}
