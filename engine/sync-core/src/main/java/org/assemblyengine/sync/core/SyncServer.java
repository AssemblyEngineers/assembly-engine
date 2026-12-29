package org.assemblyengine.sync.core;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Info;

/// The sync mod's HTTP server: it listens on 127.0.0.1 only and answers with [SyncRoutes]. Plain
/// HTTP is deliberate, because nothing but a process on the same machine can reach it.
///
/// Starting it restores every transaction that a stop left unfinished, before the port is bound, so
/// the mod accepts no request while the world holds writes of a transaction that has not been
/// restored.
public final class SyncServer implements AutoCloseable {
  // 127.0.0.1, the address a client calls. The loopback address Java gives is ::1 on many servers,
  // because Fabric's launcher tells Java to prefer the addresses the system prefers.
  private static final byte[] LOOPBACK = {127, 0, 0, 1};
  private static final int REQUEST_THREADS = 4;
  private static final int SYSTEM_BACKLOG = 0;
  private static final String AUTHORIZATION = "Authorization";
  // Long enough for a stream that is between boxes to write its stopped frame.
  private static final int STREAM_GRACE_SECONDS = 1;

  private final HttpServer http;
  private final ExecutorService requests;
  private final ExecutorService writers;
  private final Transactions transactions;
  private final StreamTimings timings;
  private final StreamTrace trace;
  private final AtomicBoolean stopping;
  private final UnaryOperator<OutputStream> connection;
  private final AtomicInteger activeStreams = new AtomicInteger();

  /// Holds a server that is already listening.
  private SyncServer(
      HttpServer http, ExecutorService requests, Transactions transactions, Streaming streaming) {
    this.http = http;
    this.requests = requests;
    this.writers = streaming.writers();
    this.transactions = transactions;
    this.timings = streaming.timings();
    this.trace = streaming.trace();
    this.stopping = streaming.stopping();
    this.connection = streaming.connection();
  }

  /// What a server needs to stream: the threads that write to connections, how long it waits on
  /// them, whether the server has begun to stop, the trace of its steps, and what wraps the output
  /// of each answer.
  private record Streaming(
      ExecutorService writers,
      StreamTimings timings,
      StreamTrace trace,
      AtomicBoolean stopping,
      UnaryOperator<OutputStream> connection) {}

  /// Restores what a stop left unfinished, then binds the loopback address at the configured port
  /// and starts answering, with the protection list the journal directory holds.
  ///
  /// @throws IOException when the journal or the protection list cannot be read, or the port cannot
  ///   be bound
  public static SyncServer start(GameAccess game, SyncConfig config) throws IOException {
    return start(game, config, StreamTimings.DEFAULT, StreamTrace.NONE);
  }

  /// The same, with the waits a stream makes on a connection and the trace of its steps given, for
  /// a test that shortens the first and reads the second.
  static SyncServer start(
      GameAccess game, SyncConfig config, StreamTimings timings, StreamTrace trace)
      throws IOException {
    return start(game, config, timings, trace, UnaryOperator.identity());
  }

  /// The same, with what wraps the output of each stream answer given, for a test that holds a
  /// write on the connection to be sure the mod is waiting to write rather than wait for a clock.
  static SyncServer start(
      GameAccess game,
      SyncConfig config,
      StreamTimings timings,
      StreamTrace trace,
      UnaryOperator<OutputStream> connection)
      throws IOException {
    Transactions transactions = Transactions.open(game, config, Transactions.STALL, Journal::force);
    try {
      var address = new InetSocketAddress(InetAddress.getByAddress(LOOPBACK), config.port());
      HttpServer http = HttpServer.create(address, SYSTEM_BACKLOG);
      ExecutorService requests = Executors.newFixedThreadPool(REQUEST_THREADS, SyncServer::daemon);
      var streaming =
          new Streaming(
              Executors.newCachedThreadPool(SyncServer::writerThread),
              timings,
              trace,
              new AtomicBoolean(),
              connection);
      var routes = new SyncRoutes(game, config, transactions, streaming.stopping()::get, trace);
      var server = new SyncServer(http, requests, transactions, streaming);
      http.createContext("/", exchange -> server.answer(routes, exchange));
      http.setExecutor(requests);

      http.start();
      return server;
    } catch (IOException e) {
      transactions.close();
      throw e;
    }
  }

  private static Thread daemon(Runnable work) {
    var thread = new Thread(work, "assembly-sync-http");
    thread.setDaemon(true);
    return thread;
  }

  private static Thread writerThread(Runnable work) {
    var thread = new Thread(work, "assembly-sync-stream-writer");
    thread.setDaemon(true);
    return thread;
  }

  /// The address the server listens on, with the port it was given or the free one it picked.
  public InetSocketAddress address() {
    return http.getAddress();
  }

  /// The chunk-save fence: the chunks whose writes are not yet durable. The game MUST NOT save a
  /// chunk the fence holds.
  public SaveFence fence() {
    return transactions.fence;
  }

  /// Whether a stop has begun, which a test reads to know a stream will be told so.
  boolean isStopping() {
    return stopping.get();
  }

  /// Stops listening, ends the request threads and finishes the journal lines already queued. A
  /// stream that is running is told the server is stopping and has a moment to say so. The held
  /// items of a running transaction that the game was not given are reported first, since the stop
  /// loses them.
  @Override
  public void close() {
    transactions.stopping();
    stopping.set(true);
    http.stop(activeStreams.get() > 0 ? STREAM_GRACE_SECONDS : 0);
    requests.shutdownNow();
    writers.shutdownNow();
    transactions.close();
  }

  /// Reads the request off the exchange, has the routes answer it and writes the answer.
  private void answer(SyncRoutes routes, HttpExchange exchange) throws IOException {
    try (exchange) {
      URI uri = exchange.getRequestURI();
      String query = uri.getRawQuery() == null ? "" : uri.getRawQuery();
      String authorization = exchange.getRequestHeaders().getFirst(AUTHORIZATION);
      // One byte past the limit is read, so a route can tell a body that is too large from one
      // that is exactly the limit.
      byte[] body = exchange.getRequestBody().readNBytes(TransactionRoutes.MAX_BODY_BYTES + 1);
      var request =
          new Request(
              exchange.getRequestMethod(),
              uri.getRawPath(),
              query,
              authorization == null ? "" : authorization,
              ByteBuffer.wrap(body),
              exchange.getRequestHeaders().getOrDefault(Info.PROTOCOL_HEADER, List.of()));

      Reply reply = routes.handle(request);
      if (reply.stream().isPresent()) {
        stream(exchange, reply.stream().get());
        return;
      }

      byte[] answer = reply.bytes();
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(reply.status(), answer.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(answer);
      }
    }
  }

  /// Answers with the lines of a stream. The answer has no length, so it is chunked, and it is the
  /// writer that ends it.
  private void stream(HttpExchange exchange, FrameSource lines) throws IOException {
    activeStreams.incrementAndGet();
    try {
      exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
      exchange.sendResponseHeaders(200, 0);

      new StreamWriter(
              connection.apply(exchange.getResponseBody()), writers, timings, stopping::get, trace)
          .run(lines);
    } finally {
      activeStreams.decrementAndGet();
    }
  }
}
