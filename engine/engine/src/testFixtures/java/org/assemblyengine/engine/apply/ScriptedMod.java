package org.assemblyengine.engine.apply;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.Fingerprint;

/// A sync mod for the tests of apply: it answers each route with the replies it was given, in
/// order, repeating the last, and remembers every request as its method, path, query when it has
/// one, and `Authorization` header, and the body of each POST and each PUT. A route is a method and
/// a path, so requests with different queries share their route's replies. A PUT to a route it was
/// given nothing for is answered 200 with the body it sent, as a mod that accepts a protection list
/// answers with it; any other route it was given nothing for is answered 404 with no body.
///
/// A reply names the request it answers by [#LAST_POSTED], which the mod replaces with the
/// fingerprint of the last body posted to it, as a real mod's state holds the fingerprint of the
/// body it accepted. A test cannot know that body before the command builds it.
public final class ScriptedMod implements AutoCloseable {
  private static final int DISCONNECT = 0;

  /// The fingerprint a reply holds in place of the last posted body's.
  public static final String LAST_POSTED = "sha256:" + "0".repeat(64);

  /// What the mod answers.
  public record Reply(int status, String body) {
    /// Drops the connection before sending a status line.
    public static Reply disconnect() {
      return new Reply(DISCONNECT, "");
    }
  }

  /// Whether reply bodies substitute the last posted fingerprint.
  public enum ReplyPolicy {
    LITERAL,
    SUBSTITUTE_FINGERPRINT
  }

  private final HttpServer server;
  private final Map<String, Deque<Reply>> replies = new LinkedHashMap<>();
  private final List<String> requests = new ArrayList<>();
  private final List<List<String>> protocols = new ArrayList<>();
  private final List<byte[]> posted = new ArrayList<>();
  private final List<byte[]> puts = new ArrayList<>();
  private final Map<String, Runnable> actions = new LinkedHashMap<>();
  private volatile Consumer<String> observer = request -> {};

  /// A mod listening on a free port of the loopback address.
  public ScriptedMod() throws IOException {
    this(ReplyPolicy.SUBSTITUTE_FINGERPRINT);
  }

  /// A mod listening on a free loopback port with the given reply policy.
  public ScriptedMod(ReplyPolicy policy) throws IOException {
    server =
        HttpServer.create(
            new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String route = exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath();
          String query = exchange.getRequestURI().getRawQuery();
          String target = query == null ? route : route + "?" + query;
          byte[] sent = exchange.getRequestBody().readAllBytes();
          Reply reply;
          String text;
          synchronized (this) {
            requests.add(target + " " + exchange.getRequestHeaders().getFirst("Authorization"));
            protocols.add(
                List.copyOf(
                    exchange.getRequestHeaders().getOrDefault("Assembly-Protocol", List.of())));
            boolean put = exchange.getRequestMethod().equals("PUT");
            if (exchange.getRequestMethod().equals("POST")) {
              posted.add(sent);
            }
            if (put) {
              puts.add(sent);
            }
            Deque<Reply> queue = replies.get(route);
            if (queue != null) {
              reply = next(queue);
            } else if (put) {
              reply = new Reply(200, new String(sent, StandardCharsets.UTF_8));
            } else {
              reply = new Reply(404, "");
            }
            text =
                policy == ReplyPolicy.LITERAL || posted.isEmpty()
                    ? reply.body()
                    : reply.body().replace(LAST_POSTED, Fingerprint.of(posted.getLast()).text());
          }
          Runnable action;
          synchronized (this) {
            action = actions.remove(route);
          }
          if (action != null) {
            action.run();
          }
          observer.accept(target);
          if (reply.status() == DISCONNECT) {
            exchange.close();
            return;
          }
          byte[] body = text.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          }
        });

    server.start();
  }

  // The next reply, which stays queued when it is the last one.
  private static Reply next(Deque<Reply> queue) {
    return queue.size() > 1 ? queue.removeFirst() : queue.peekFirst();
  }

  /// Gives the route (`GET /v1/info`, for example) its replies.
  public synchronized ScriptedMod on(String route, Reply... given) {
    replies.put(route, new ArrayDeque<>(List.of(given)));
    return this;
  }

  /// Has the observer see the method, path and query of each request, on the mod's thread, before
  /// the mod answers it.
  ScriptedMod observing(Consumer<String> seen) {
    observer = seen;
    return this;
  }

  /// Runs an action once before the next response for the route.
  public synchronized void before(String route, Runnable action) {
    actions.put(route, action);
  }

  /// The port the mod listens on.
  public int port() {
    return server.getAddress().getPort();
  }

  /// The requests received, each as the method, the path with its query and the `Authorization`
  /// header.
  public synchronized List<String> requests() {
    return List.copyOf(requests);
  }

  /// All version headers for each request, in the same order as [#requests].
  public synchronized List<List<String>> protocols() {
    return List.copyOf(protocols);
  }

  /// The body of each POST received, byte for byte.
  synchronized List<byte[]> posted() {
    return List.copyOf(posted);
  }

  /// The body of each PUT received, byte for byte.
  synchronized List<byte[]> puts() {
    return List.copyOf(puts);
  }

  /// The body of each PUT received as UTF-8 text.
  public synchronized List<String> putText() {
    return puts.stream().map(body -> new String(body, StandardCharsets.UTF_8)).toList();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
