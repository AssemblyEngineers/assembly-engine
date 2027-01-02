package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.lsp.LspProtocol;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// An editor session with the packaged server, which keeps the diagnostics and status of each
/// compile it publishes.
final class PendingSolveSession implements AutoCloseable {
  static final ObjectMapper JSON = new ObjectMapper();
  private static final int TIMEOUT_SECONDS = 120;
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final List<String> MODULES =
      List.of(
          "cli",
          "engine",
          "lsp",
          "serve",
          "workspace",
          "canonical-json",
          "extension-api",
          "authoring",
          "authoring-api",
          "logging",
          "sync-protocol",
          "world");

  /// What one published compile reported: the diagnostics of the design and its status.
  record Published(JsonNode diagnostics, JsonNode status) {}

  private final InputStream input;
  private final OutputStream output;
  private final CompletableFuture<Integer> exit;
  private final Runnable stop;
  private final Path error;
  private final ArrayList<JsonNode> unread = new ArrayList<>();
  private int nextId = 1;

  private PendingSolveSession(Process process, Path error) {
    this.input = process.getInputStream();
    this.output = process.getOutputStream();
    this.exit = process.onExit().thenApply(Process::exitValue);
    this.stop =
        () -> {
          if (!process.isAlive()) return;
          process.descendants().forEach(ProcessHandle::destroyForcibly);
          process.destroyForcibly().onExit().join();
        };
    this.error = error;
  }

  /// The same protocol over a front in this JVM, so a fixture can observe private worker reports.
  static PendingSolveSession recorded(
      Path root, Path error, org.assemblyengine.serve.Launcher launcher) throws Exception {
    var client = org.assemblyengine.serve.WorkerTestWire.pipe();
    var replies = org.assemblyengine.serve.WorkerTestWire.pipe();
    var exit =
        CompletableFuture.supplyAsync(
            () -> {
              try (var errors = new java.io.PrintStream(Files.newOutputStream(error));
                  var output = replies.output()) {
                return org.assemblyengine.serve.ServeServer.runWorld(
                    new org.assemblyengine.serve.ServeServer.Streams(
                        client.input(), output, errors),
                    new RelayedProtocol(root),
                    launcher,
                    org.assemblyengine.engine.WorldLayout.open(root));
              } catch (IOException failure) {
                throw new UncheckedIOException(failure);
              }
            },
            Thread.ofVirtual()::start);
    return initialize(root, new PendingSolveSession(replies.input(), client.output(), exit, error));
  }

  private PendingSolveSession(
      InputStream input, OutputStream output, CompletableFuture<Integer> exit, Path error) {
    this.input = input;
    this.output = output;
    this.exit = exit;
    this.error = error;
    this.stop =
        () -> {
          try {
            output.close();
            input.close();
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
        };
  }

  /// Starts the packaged server on the site with its stored files, as a client that asks for status
  /// notifications, and waits for the first compile that read both stored files.
  static PendingSolveSession start(PendingSolveSite site, Path error) throws Exception {
    return start(site.root(), site.stored(), error);
  }

  /// Starts the packaged server on a site with the options that select its stored files, if any.
  static PendingSolveSession start(Path root, List<String> stored, Path error) throws Exception {
    return start("serve", root, stored, error);
  }

  /// Starts one of the packaged servers, `serve` or `lsp`, on a site.
  static PendingSolveSession start(String server, Path root, List<String> stored, Path error)
      throws Exception {
    SourceLauncher.assumeRunnable();
    root = root.toRealPath();
    String modules =
        Stream.concat(
                MODULES.stream().map(name -> ENGINE.resolve(name + "/build/libs/" + name + ".jar")),
                Stream.of(ENGINE.resolve("cli/build/library-jars")))
            .map(Path::toString)
            .collect(Collectors.joining(File.pathSeparator));
    var command =
        new ArrayList<>(
            List.of(
                ENGINE.resolve("../bin/ae-java").toString(),
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                modules,
                server));
    command.addAll(stored);
    Process process =
        new ProcessBuilder(command).directory(root.toFile()).redirectError(error.toFile()).start();

    return initialize(root, new PendingSolveSession(process, error));
  }

  private static PendingSolveSession initialize(Path root, PendingSolveSession session)
      throws Exception {
    var params = JSON.createObjectNode().put("rootUri", root.toUri().toString());
    params.set("capabilities", JSON.readTree("{\"experimental\":{\"ae\":{\"status\":true}}}"));
    if (Files.exists(root.resolve("world.ae"))) {
      var world = org.assemblyengine.engine.WorldLayout.open(root);
      params
          .putObject("initializationOptions")
          .putObject("ae")
          .put("worldFormat", 2)
          .put("world", world.world())
          .put("assembly", world.assembly());
    }
    session.request("initialize", params);
    session.notify("initialized", JSON.createObjectNode());
    return session;
  }

  /// Reads until the next status notification of a compile that read the stored snapshot, keeping
  /// the design's last diagnostics before it.
  Published published() throws Exception {
    JsonNode diagnostics = JSON.createArrayNode();
    while (true) {
      JsonNode message = await(_ -> true);
      String method = message.path("method").asString();
      if (method.equals("textDocument/publishDiagnostics")
          && message
              .path("params")
              .path("uri")
              .asString()
              .endsWith("/" + PendingSolveSite.DESIGN)) {
        diagnostics = message.path("params").path("diagnostics");
      } else if (method.equals("ae/status")
          && message.path("params").path("snapshot").path("state").asString().equals("loaded")) {
        return new Published(diagnostics, message.path("params"));
      }
    }
  }

  /// Reads until the next status notification of any compile.
  JsonNode status() throws Exception {
    return await(message -> message.path("method").asString().equals("ae/status")).path("params");
  }

  /// A replacement worker receives the completed jobs after the stop notification.
  void workerStopped() throws Exception {
    await(message -> message.path("method").asString().equals("ae/worker/stopped"));
  }

  /// Tells the server the design and a solved file changed on disk.
  void changed(PendingSolveSite site, String... paths) throws IOException {
    var changes = JSON.createArrayNode();
    for (String path : paths) {
      changes.addObject().put("uri", site.root().resolve(path).toUri().toString()).put("type", 2);
    }
    notify("workspace/didChangeWatchedFiles", JSON.createObjectNode().set("changes", changes));
  }

  /// Sends one request without parameters, or with them, and returns its successful result.
  JsonNode request(String method) throws Exception {
    return request(method, JSON.getNodeFactory().missingNode());
  }

  JsonNode request(String method, JsonNode params) throws Exception {
    JsonNode reply = reply(method, params);
    assertTrue(reply.has("result"), reply.toString());
    return reply.path("result");
  }

  /// Sends one request and returns the whole reply, a result or an error.
  JsonNode reply(String method, JsonNode params) throws Exception {
    return reply(send(method, params));
  }

  /// Sends one request without waiting for its reply, and returns its id.
  int send(String method, JsonNode params) throws IOException {
    int id = nextId++;
    var request = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
    if (!params.isMissingNode()) request.set("params", params);
    LspProtocol.write(output, JSON.writeValueAsBytes(request));
    return id;
  }

  /// Waits for the reply to a request already sent.
  JsonNode reply(int id) throws Exception {
    return await(message -> message.path("id").asInt() == id);
  }

  /// Whether the reply to a sent request came before a message awaited since.
  boolean replied(int id) {
    return unread.stream().anyMatch(message -> message.path("id").asInt() == id);
  }

  /// Takes the notifications of a method that were read before what was last awaited, in their
  /// order.
  List<JsonNode> taken(String method) {
    var taken =
        unread.stream()
            .filter(message -> message.path("method").asString().equals(method))
            .toList();
    unread.removeAll(taken);
    return taken;
  }

  /// Ends the session through the protocol, and requires a clean exit.
  void shutdown() throws Exception {
    request("shutdown");
    notify("exit", JSON.getNodeFactory().missingNode());
    assertEquals(
        0,
        exit.get(TIMEOUT_SECONDS, TimeUnit.SECONDS),
        Files.readString(error, StandardCharsets.UTF_8));
  }

  /// Sends one notification, with its parameters if it has any.
  void notify(String method, JsonNode params) throws IOException {
    var message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
    if (!params.isMissingNode()) message.set("params", params);
    LspProtocol.write(output, JSON.writeValueAsBytes(message));
  }

  /// Takes the first message, read before or now, that matches, keeping the others in order.
  private JsonNode await(Predicate<JsonNode> matches) throws Exception {
    for (var seen = unread.iterator(); seen.hasNext(); ) {
      var message = seen.next();
      if (matches.test(message)) {
        seen.remove();
        return message;
      }
    }
    return CompletableFuture.supplyAsync(() -> readUntil(matches))
        .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
  }

  private JsonNode readUntil(Predicate<JsonNode> matches) {
    try {
      while (true) {
        byte[] body =
            LspProtocol.read(input)
                .orElseThrow(() -> new AssertionError("the server closed its output: " + unread));
        JsonNode message = JSON.readTree(body);
        if (matches.test(message)) return message;
        unread.add(message);
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  @Override
  public void close() {
    stop.run();
  }
}
