package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.channels.Channels;
import java.nio.channels.Pipe;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.assemblyengine.build.fixtures.ProcessCommandLine;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.Launcher;
import org.assemblyengine.serve.ServeServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the front and real compile processes across checkpoint, replay and lifecycle barriers.
@Timeout(180)
class BoundRelayIntegrationTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  private static final String SETTINGS = "ae/workspace/settings";
  private static final String RESYNC = "ae/resync";
  private static final String STOPPED = "ae/compile/stopped";
  private static final String PARSE_ERROR =
      "{\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null,\"jsonrpc\":\"2.0\"}";
  private static final String FLOOR = "bay/floor.ae";
  private static final int QUEUE_LIMIT = 64 << 20;
  private static final int FRAGMENTED_TEXT = 70_000;
  @TempDir Path site;

  /// The availability data delivered to the replacement process.
  private enum SeedChange {
    NONE,
    MALFORMED,
    UNSUPPORTED,
    LEGACY
  }

  @Test
  void replacementDistinguishesInvalidRecipesFromOmittedLegacyDesign() throws Exception {
    for (SeedChange change :
        List.of(SeedChange.MALFORMED, SeedChange.UNSUPPORTED, SeedChange.LEGACY)) {
      Path directory = Files.createDirectory(site.resolve(change.name()));
      copySite(directory);
      try (var session = new Session(directory, Scenario.SEED, change)) {
        session.initialize(false);
        String identity = retainLastGoodDesign(session, directory);
        session.stopCompile();
        session.send(
            request(
                4,
                "ae/scene/designCells",
                "{\"compile\":"
                    + json(identity)
                    + ",\"region\":{\"min\":[0,0,0],\"max\":[0,0,0]}}"));
        assertSeedOutcome(session, change);
      }
    }
  }

  private static void copySite(Path directory) throws IOException {
    copyDesign(directory);
    for (String folder : List.of("snapshots", "registry")) {
      Path stored = FIXTURE.resolve(".ae").resolve(folder);
      Path destination = Files.createDirectories(directory.resolve(".ae-world").resolve(folder));
      try (var paths = Files.list(stored)) {
        for (Path path : paths.toList()) Files.copy(path, destination.resolve(path.getFileName()));
      }
    }
  }

  private static String retainLastGoodDesign(Session session, Path directory) throws Exception {
    session.send(request(2, "ae/elements"));
    JsonValue snapshot = result(session.reply(2)).members().get("snapshot");
    session.send(open(designUri(directory), 1, "invalid {"));
    session.send(request(3, "ae/elements"));
    String stale = session.reply(3);
    assertEquals(JsonBoolean.TRUE, result(stale).members().get("stale"), stale);
    assertEquals(snapshot, result(stale).members().get("snapshot"), stale);
    return assertInstanceOf(JsonString.class, snapshot).value();
  }

  private static void assertSeedOutcome(Session session, SeedChange change) throws Exception {
    Process replacement = session.gate.replacement.get(30, TimeUnit.SECONDS);
    String answer = session.reply(4);
    if (change == SeedChange.LEGACY) {
      assertEquals(error(4, -32801, "Content modified"), answer);
      assertTrue(replacement.isAlive(), change.toString());
    } else {
      assertEquals(compileStopped(4, "exited"), answer);
      assertTrue(replacement.waitFor(30, TimeUnit.SECONDS), change.toString());
      assertEquals(3, replacement.exitValue(), change.toString());
      String stderr = session.gate.replacementError.get(30, TimeUnit.SECONDS);
      assertTrue(stderr.contains("engine fault recipe-codec:"), change + ": " + stderr);
    }
  }

  @Test
  void closesTheClientReaderOnlyAfterDrainingTheLastReply() throws Exception {
    createWorld(site);
    var session = new Session(site);
    try (session) {
      session.send(initializeRequest(site, false));
    }
    result(session.receivedReply(1));
  }

  @Test
  void aBoundCompileWaitsForAcknowledgmentBeforeEditorPublicationAndAnswer() throws Exception {
    copyDesign(site);
    try (var session = new Session(site)) {
      session.initialize(true);
      session.await(status(1));
      assertFailedEditKeepsSnapshot(session);

      String uri = designUri(site);
      String design = fragmentedDesign();
      session.send(change(uri, 2, design));
      session.send(request(3, SETTINGS));
      assertTrue(
          session.gate.held.await(30, TimeUnit.SECONDS),
          () -> "version 2 acknowledgment did not reach the gate: " + session.gate.diagnostic());
      assertCheckpointStillPrivate(session.gate);
      session.send(change(uri, 3, design + " "));
      assertTrue(
          session.gate.later.await(30, TimeUnit.SECONDS),
          () -> "version 3 did not cross the pipe: " + session.gate.diagnostic());
      assertEquals(0, session.count(replyTo(3)), session.received.toString());
      session.gate.release();
      assertBoundPublication(session);
    }
  }

  private void assertFailedEditKeepsSnapshot(Session session) throws Exception {
    session.send(request(2, "ae/elements"));
    String good = session.reply(2);
    assertEquals(JsonBoolean.FALSE, result(good).members().get("stale"), good);
    session.send(open(designUri(site), 1, "cells floor {\n"));
    session.await(diagnostics(1).and(s -> s.contains("AE1001")));
    session.await(status(2));
    session.send(request(4, "ae/elements"));
    String stale = session.reply(4);
    assertEquals(JsonBoolean.TRUE, result(stale).members().get("stale"), stale);
    assertEquals(result(good).members().get("snapshot"), result(stale).members().get("snapshot"));
  }

  private static void assertCheckpointStillPrivate(Gate gate) {
    List<String> prefix = gate.preparationPrefix;
    assertFalse(
        prefix.stream().anyMatch(replyTo(3).or(status(3)).or(diagnostics(2))), prefix.toString());
    assertFalse(gate.preparationCompiled.contains(3L), gate.preparationCompiled.toString());
    assertTrue(
        gate.preparationFragments > 0, "version 2 checkpoint did not contain fragmented text");
    assertEquals(List.of(1L, 3L), gate.preparations);
    assertEquals(List.of(1L, 3L), gate.acknowledgments);
  }

  private static void assertBoundPublication(Session session) throws Exception {
    var empty = new JsonArray(List.of());
    Predicate<String> cleared =
        diagnostics(2).and(s -> empty.equals(params(s).members().get("diagnostics")));
    session.await(cleared);
    session.await(status(3));
    String answer = session.reply(3);
    assertEquals(new JsonInteger(3), result(answer).members().get("compile"), answer);
    assertEquals(JsonBoolean.FALSE, result(answer).members().get("stale"), answer);
    assertSettingsVersion(2, answer);
    session.await(status(4));
    session.send(request(5, SETTINGS));
    String subsequent = session.reply(5);
    assertEquals(new JsonInteger(4), result(subsequent).members().get("compile"), subsequent);
    assertSettingsVersion(3, subsequent);

    assertEquals(1, session.gate.compiled.stream().filter(n -> n == 3).count());
    assertEquals(1, session.count(cleared), session.received.toString());
    assertEquals(1, session.count(status(3)), session.received.toString());
    assertEquals(1, session.count(replyTo(3)), session.received.toString());
    assertTrue(
        session.gate.acceptedVersion3.await(30, TimeUnit.SECONDS), session.gate.diagnostic());
  }

  @Test
  void aReplacementRestoresBeforeReplayingChangesAndStartsWithTheirVersions() throws Exception {
    copyDesign(site);
    try (var session = new Session(site, Scenario.REPLAY, SeedChange.NONE)) {
      session.initialize(true);
      session.await(status(1));
      String uri = designUri(site);
      String design = fragmentedDesign();
      queueReplay(session, uri, design);

      session.send(request(8, SETTINGS));
      session.send(request(9, "ae/tool/list"));
      session.reply(9);
      session.stopCompile();
      assertEquals(compileStopped(8, "exited"), session.receivedReply(8));

      // The old request is answered by the stop. A new request sees the replayed versions.
      session.send(request(2, SETTINGS));
      assertSettingsVersion(3, session.reply(2));
      assertEquals(List.of(3L), session.gate.startedVersions, session.gate.diagnostic());
      assertEquals(
          List.of("begin fragmented", "change 2", "unreadable", "change 3", "activate", "started"),
          List.copyOf(session.gate.trace));
      assertResynchronizations(session, 1);

      session.send(change(uri, 4, design + "   "));
      session.send(request(3, SETTINGS));
      assertSettingsVersion(4, session.reply(3));
      assertResynchronizations(session, 1);
      assertEquals(1, session.count(replyTo(8)), session.received.toString());
    }
  }

  @Test
  void overflowReplaysPendingAndFreshResynchronizationsBeforeActivation() throws Exception {
    copyDesign(site);
    try (var session = new Session(site, Scenario.REPLAY, SeedChange.NONE)) {
      session.initialize(false);
      String uri = designUri(site);
      String design = fragmentedDesign();
      int queued = queueReplay(session, uri, design);
      String queuedRequest = request(8, SETTINGS);
      session.send(queuedRequest);
      overflowCompileQueue(session, uri, design, queued + utf8(queuedRequest).length);
      session.await(method(RESYNC));
      assertTrue(session.gate.activationSettled.await(60, TimeUnit.SECONDS), session::diagnostic);
      assertEquals(compileStopped(8, "overflow"), session.receivedReply(8));
      assertEquals(
          1,
          session.count(methodWithParam(STOPPED, "reason", new JsonString("overflow"))),
          session.received.toString());
      assertEquals(
          List.of(
              "begin fragmented", "change 2", "unreadable", "change 3", "unreadable", "activate"),
          List.copyOf(session.gate.trace));
      assertResynchronizations(session, 2);

      session.send(change(uri, 100, design + "   "));
      session.send(request(2, SETTINGS));
      assertSettingsVersion(100, session.reply(2));
      assertEquals(List.of(100L), session.gate.startedVersions, session.gate.diagnostic());
      assertResynchronizations(session, 2);
      assertEquals(1, session.count(replyTo(8)), session.received.toString());
    }
  }

  private static void createWorld(Path root) throws IOException {
    WorkerListFixtures.world(root, "min = [0, 0, 0] max = [15, 15, 15]", "");
  }

  private static void copyDesign(Path root) throws IOException {
    createWorld(root);
    Files.copy(FIXTURE.resolve("floor.ae"), root.resolve(FLOOR));
  }

  private String fragmentedDesign() throws IOException {
    return Files.readString(site.resolve(FLOOR)) + " ".repeat(FRAGMENTED_TEXT);
  }

  private static String designUri(Path directory) {
    return directory.resolve(FLOOR).toUri().toString();
  }

  private static int queueReplay(Session session, String uri, String design) throws Exception {
    session.send(open(uri, 1, design));
    assertTrue(session.gate.replayHeld.await(30, TimeUnit.SECONDS), session::diagnostic);

    String change2 = change(uri, 2, design + " ");
    String change3 = change(uri, 3, design + "  ");
    session.send(change2);
    session.send("{");
    session.await(PARSE_ERROR::equals);
    session.await(method(RESYNC));
    session.send(change3);
    return utf8(change2).length + 1 + utf8(change3).length;
  }

  private static void overflowCompileQueue(Session session, String uri, String design, int queued)
      throws Exception {
    String large = design + " ".repeat(978_000);
    int version = 4;
    // Keep room for a final frame whose document text fills the queue exactly.
    while (true) {
      String next = change(uri, version, large);
      int size = utf8(next).length;
      if (QUEUE_LIMIT - queued <= 2 * size) break;
      session.send(next);
      queued += size;
      version++;
    }
    int remaining = QUEUE_LIMIT - queued;
    int padding = remaining - utf8(change(uri, version, design)).length;
    String exact = change(uri, version, design + " ".repeat(padding));
    assertEquals(remaining, utf8(exact).length);
    session.send(exact);
    // The front handles the duplicate initialize itself, after it has routed all prior input.
    session.send(request(10, "initialize"));
    assertEquals(error(10, -32600, "Invalid Request"), session.reply(10));
    assertEquals(0, session.count(method(STOPPED)), session.received.toString());
    assertEquals(0, session.count(replyTo(8)), session.received.toString());
    session.send(change(uri, version + 1, design));
  }

  private static void assertResynchronizations(Session session, int expected) {
    assertEquals(1, session.count(PARSE_ERROR::equals), session.received.toString());
    assertEquals(expected, session.count(method(RESYNC)), session.received.toString());
  }

  private static void assertSettingsVersion(int version, String answer) {
    var versions =
        assertInstanceOf(JsonObject.class, result(answer).members().get("versions"), answer);
    assertEquals(new JsonInteger(version), versions.members().get(FLOOR), answer);
  }

  private static String initializeRequest(Path site, boolean status) {
    String capabilities =
        status ? ",\"capabilities\":{\"experimental\":{\"ae\":{\"status\":true}}}" : "";
    return WorkerListFixtures.initialize(site, capabilities);
  }

  private static String request(int id, String method) {
    return request(id, method, "");
  }

  private static String request(int id, String method, String params) {
    return "{\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\",\"method\":"
        + json(method)
        + (params.isEmpty() ? "" : ",\"params\":" + params)
        + "}";
  }

  private static String error(int id, int code, String message) {
    return "{\"error\":{\"code\":"
        + code
        + ",\"message\":"
        + json(message)
        + "},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  private static String compileStopped(int id, String reason) {
    return "{\"error\":{\"code\":-32803,\"data\":{\"reason\":"
        + json(reason)
        + "},\"message\":\"Compile stopped\"},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  private static Predicate<String> replyTo(int id) {
    var expected = new JsonInteger(id);
    return s -> expected.equals(object(s).members().get("id"));
  }

  private static Predicate<String> method(String name) {
    var expected = new JsonString(name);
    return s -> expected.equals(object(s).members().get("method"));
  }

  private static Predicate<String> status(int compile) {
    return methodWithParam("ae/status", "compile", new JsonInteger(compile));
  }

  private static Predicate<String> diagnostics(int version) {
    return methodWithParam("textDocument/publishDiagnostics", "version", new JsonInteger(version));
  }

  private static Predicate<String> methodWithParam(String name, String field, JsonValue value) {
    return method(name).and(s -> value.equals(params(s).members().get(field)));
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static String open(String uri, int version, String text) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
        + uri
        + "\",\"languageId\":\"ae\",\"version\":"
        + version
        + ",\"text\":"
        + json(text)
        + "}}}";
  }

  private static String change(String uri, int version, String text) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
        + uri
        + "\",\"version\":"
        + version
        + "},\"contentChanges\":[{\"text\":"
        + json(text)
        + "}]}}";
  }

  private static long changeVersion(String body) {
    if (!body.contains("\"textDocument/didChange\"")) return -1;
    var members = object(body).members();
    if (!new JsonString("textDocument/didChange").equals(members.get("method"))) return -1;
    var params = (JsonObject) members.get("params");
    var document = (JsonObject) params.members().get("textDocument");
    return ((JsonInteger) document.members().get("version")).value();
  }

  private static String json(String text) {
    return new String(CanonicalJson.write(new JsonString(text)), StandardCharsets.UTF_8);
  }

  private static JsonObject result(String message) {
    return assertInstanceOf(JsonObject.class, object(message).members().get("result"), message);
  }

  private static JsonObject params(String message) {
    return assertInstanceOf(JsonObject.class, object(message).members().get("params"), message);
  }

  private static JsonObject object(String message) {
    var parsed =
        assertInstanceOf(
            ReadResult.Accepted.class, CanonicalJson.readValue(utf8(message)), message);
    return assertInstanceOf(JsonObject.class, parsed.value(), message);
  }

  private static byte[] changedSeed(byte[] bytes, SeedChange change) throws IOException {
    List<JsonObject> frames = seedFrames(bytes);
    int key = seedKey(frames, change == SeedChange.LEGACY ? "design" : "recipe");
    if (change == SeedChange.LEGACY) {
      omitDesign(frames, key);
    } else {
      replaceRecipe(frames, key, change);
    }
    return encodeSeed(frames);
  }

  private static List<JsonObject> seedFrames(byte[] bytes) throws IOException {
    var frames = new ArrayList<JsonObject>();
    var input = new ByteArrayInputStream(bytes);
    for (Wire frame = Wire.read(input, true); frame != null; frame = Wire.read(input, true)) {
      frames.add(controlEnvelope(frame.body()));
    }
    return frames;
  }

  private static int seedKey(List<JsonObject> frames, String wanted) throws IOException {
    int key = -1;
    for (int index = 1; index < frames.size(); index++) {
      if (new JsonString(wanted).equals(frames.get(index).members().get("data"))
          && new JsonString("key").equals(frames.get(index - 1).members().get("event"))) {
        if (key >= 0) throw new IOException("seed contains repeated " + wanted);
        key = index - 1;
      }
    }
    if (key < 0) throw new IOException("seed has no " + wanted);
    return key;
  }

  private static void omitDesign(List<JsonObject> frames, int key) throws IOException {
    // Skip the key's text and end event before finding the end of its object value.
    int value = key + 3;
    int depth = 0;
    for (int index = value; index < frames.size(); index++) {
      switch (event(frames.get(index))) {
        case "object", "array", "key", "string" -> depth++;
        case "end" -> depth--;
        default -> {}
      }
      if (depth == 0) {
        frames.subList(key, index + 1).clear();
        return;
      }
    }
    throw new IOException("seed design did not end");
  }

  private static void replaceRecipe(List<JsonObject> frames, int key, SeedChange change)
      throws IOException {
    // This fixture has a single recipe fragment. Keep framing valid so the recipe codec refuses it.
    int text = key + 4;
    JsonObject frame = frames.get(text);
    if (!event(frame).equals("text") || !event(frames.get(text + 1)).equals("end")) {
      throw new IOException("expected a single recipe fragment");
    }
    String encoded = ((JsonString) frame.members().get("data")).value();
    String replacement = change == SeedChange.UNSUPPORTED ? unsupportedRecipe(encoded) : "!";
    var members = new LinkedHashMap<>(frame.members());
    members.put("data", new JsonString(replacement));
    frames.set(text, new JsonObject(members));
  }

  private static String unsupportedRecipe(String encoded) throws IOException {
    String recipe = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
    String changed = recipe.replace("\"version\":1", "\"version\":2");
    if (changed.equals(recipe)) throw new IOException("recipe version not found");
    return Base64.getEncoder().encodeToString(utf8(changed));
  }

  private static byte[] encodeSeed(List<JsonObject> frames) throws IOException {
    var output = new ByteArrayOutputStream();
    for (int index = 0; index < frames.size(); index++) {
      var members = new LinkedHashMap<>(frames.get(index).members());
      if (members.containsKey("ordinal")) members.put("ordinal", new JsonInteger(index));
      if (members.containsKey("count")) members.put("count", new JsonInteger(index));
      byte[] body = CanonicalJson.write(new JsonObject(members));
      output.write(
          ("Ae-Frame: control\r\nContent-Length: " + body.length + "\r\n\r\n")
              .getBytes(StandardCharsets.US_ASCII));
      output.write(body);
    }
    return output.toByteArray();
  }

  private static String event(JsonObject envelope) {
    return ((JsonString) envelope.members().get("event")).value();
  }

  private static JsonObject controlEnvelope(byte[] body) throws IOException {
    if (CanonicalJson.read(body) instanceof ReadResult.Accepted(JsonObject envelope)) {
      return envelope;
    }
    throw new IOException("invalid control envelope: " + new String(body, StandardCharsets.UTF_8));
  }

  /// Which part of the relay the scenario controls.
  private enum Scenario {
    CHECKPOINT,
    REPLAY,
    SEED
  }

  /// A client session with a gate around the real compile child.
  private static final class Session implements AutoCloseable {
    private final PipedOutputStream client = new PipedOutputStream();
    private final Path site;
    private final InputStream output;
    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final List<String> received = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    private final Gate gate;
    private final CompletableFuture<Integer> server;
    private final Thread reader;
    private volatile Thread serverThread;
    private volatile IOException readerFailure;

    Session(Path site) throws IOException {
      this(site, Scenario.CHECKPOINT, SeedChange.NONE);
    }

    Session(Path site, Scenario scenario, SeedChange seedChange) throws IOException {
      this.site = site;
      gate = new Gate(scenario, seedChange);
      var input = new PipedInputStream(client, 1 << 20);
      // EOF follows stream ownership, not the lifetime of the last writer thread.
      var outputPipe = Pipe.open();
      output = Channels.newInputStream(outputPipe.source());
      var serverOutput = Channels.newOutputStream(outputPipe.sink());

      var startup =
          seedChange == SeedChange.NONE
              ? EditorInputs.NONE
              : new EditorInputs(
                  Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("0fd2")));
      var launcher = new ChildLauncher(site, startup);
      var compileCommand = new ArrayList<String>();
      server =
          CompletableFuture.supplyAsync(
              () -> {
                serverThread = Thread.currentThread();
                try (serverOutput) {
                  return ServeServer.runWorld(
                      new ServeServer.Streams(input, serverOutput, new PrintStream(errors)),
                      new RelayedProtocol(site),
                      role -> {
                        Process child;
                        if (role == Launcher.Role.COMPILE
                            && seedChange != SeedChange.NONE
                            && !compileCommand.isEmpty()) {
                          child =
                              new ProcessBuilder(compileCommand).directory(site.toFile()).start();
                        } else {
                          child = launcher.start(role);
                          if (role == Launcher.Role.COMPILE && seedChange != SeedChange.NONE) {
                            compileCommand.addAll(ProcessCommandLine.of(child.toHandle()));
                            assertFalse(compileCommand.isEmpty(), "no command line to start again");
                          }
                        }
                        return role == Launcher.Role.COMPILE ? gate.wrap(child) : child;
                      },
                      org.assemblyengine.engine.WorldLayout.open(site));
                } catch (IOException failure) {
                  throw new IllegalStateException(failure);
                }
              },
              task -> Thread.ofVirtual().name("relay-test-front").start(task));
      reader =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  while (true) {
                    Wire frame = Wire.read(output, false);
                    if (frame == null) return;
                    String body = new String(frame.body(), StandardCharsets.UTF_8);
                    received.add(body);
                    messages.add(body);
                  }
                } catch (IOException failure) {
                  readerFailure = failure;
                }
              });
    }

    void send(String body) throws IOException {
      byte[] bytes = utf8(body);
      client.write(
          ("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      client.write(bytes);
      client.flush();
    }

    void initialize(boolean status) throws Exception {
      send(initializeRequest(site, status));
      result(reply(1));
      send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
    }

    void stopCompile() throws InterruptedException {
      gate.child.destroyForcibly();
      await("compile stopped", method(STOPPED));
    }

    String reply(int id) throws InterruptedException {
      return await("reply to " + id, replyTo(id));
    }

    String receivedReply(int id) {
      List<String> replies = received.stream().filter(replyTo(id)).toList();
      assertEquals(1, replies.size(), diagnostic());
      return replies.getFirst();
    }

    long count(Predicate<String> match) {
      return received.stream().filter(match).count();
    }

    String diagnostic() {
      return gate.diagnostic()
          + " client="
          + received
          + " front="
          + errors
          + " reader failure="
          + readerFailure;
    }

    String await(Predicate<String> match) throws InterruptedException {
      return await("matching message", match);
    }

    private String await(String expected, Predicate<String> match) throws InterruptedException {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      for (long left = deadline - System.nanoTime();
          left > 0;
          left = deadline - System.nanoTime()) {
        String next = messages.poll(left, TimeUnit.NANOSECONDS);
        if (next == null) break;
        if (match.test(next)) return next;
      }
      throw new AssertionError("missing " + expected + "; " + diagnostic());
    }

    @Override
    public void close() throws IOException {
      // Close the client input, then let the front drain before closing the reader's pipe.
      try (output;
          gate;
          Closeable _ = this::awaitStop;
          client) {
        gate.release();
      }
    }

    private void awaitStop() throws IOException {
      try {
        server.get(10, TimeUnit.SECONDS);
        reader.join(10_000);
        assertFalse(reader.isAlive(), this::diagnostic);
        if (readerFailure != null) throw new IOException("client reader failed", readerFailure);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted while stopping session", interrupted);
      } catch (TimeoutException failure) {
        Thread running = serverThread;
        String stack = running == null ? "not started" : Arrays.toString(running.getStackTrace());
        String pumps =
            gate.pumps.stream().map(t -> t.getName() + "=" + t.getState()).toList().toString();
        List<String> trace = List.copyOf(gate.trace);
        throw new IOException(
            "session did not stop; server="
                + server
                + " stack="
                + stack
                + " reader="
                + reader.getState()
                + " pumps="
                + pumps
                + " trace="
                + trace.subList(Math.max(0, trace.size() - 20), trace.size()),
            failure);
      } catch (ExecutionException failure) {
        throw new IOException("session did not stop", failure);
      }
    }
  }

  /// The exact bytes and body of one framed message.
  private static final class Wire {
    private final String kind;
    private final byte[] bytes;
    private final byte[] body;

    Wire(String kind, byte[] bytes, byte[] body) {
      this.kind = kind;
      this.bytes = bytes;
      this.body = body;
    }

    String kind() {
      return kind;
    }

    byte[] bytes() {
      return bytes;
    }

    byte[] body() {
      return body;
    }

    static Wire read(InputStream input, boolean child) throws IOException {
      var headers = new ByteArrayOutputStream();
      while (!headers.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
        int next = input.read();
        if (next < 0 && headers.size() == 0) return null;
        if (next < 0 || headers.size() > 256) throw new IOException("invalid frame header");
        headers.write(next);
      }
      String header = headers.toString(StandardCharsets.US_ASCII);
      String kind = child ? header.substring(10, header.indexOf('\r')) : "message";
      int start = header.indexOf("Content-Length: ") + 16;
      int length = Integer.parseInt(header.substring(start, header.indexOf('\r', start)));
      byte[] body = input.readNBytes(length);
      if (body.length != length) throw new IOException("incomplete frame");
      headers.write(body);
      return new Wire(kind, headers.toByteArray(), body);
    }
  }

  /// Reads only the transfer metadata and top-level fields needed to correlate checkpoints.
  private static final class Transfer {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private long id = -1;
    private long ordinal;
    private int depth;
    private int textDepth;
    private String textEvent = "";
    private String rootKey = "";
    private String nestedKey = "";
    private final StringBuilder text = new StringBuilder();
    private String kind = "";
    private String snapshot = "";
    private long compile = -1;
    private long bufferVersion = -1;
    private long floorVersion = -1;
    private int fragments;

    boolean add(Wire frame) throws IOException {
      bytes.write(frame.bytes());
      if (bytes.size() > 32 * 1024 * 1024) throw new IOException("control transfer too large");
      JsonObject envelope = controlEnvelope(frame.body());
      long identity = number(envelope, "id");
      if (id == -1) id = identity;
      if (identity != id || number(envelope, "version") != 1)
        throw new IOException("transfer identity mismatch");
      if (envelope.members().containsKey("count")) {
        if (number(envelope, "count") != ordinal || ordinal == 0 || depth != 0)
          throw new IOException("transfer count mismatch");
        return true;
      }
      if (number(envelope, "ordinal") != ordinal++)
        throw new IOException("transfer ordinal mismatch");
      observe(event(envelope), envelope.members().get("data"));
      return false;
    }

    private void observe(String event, JsonValue data) throws IOException {
      switch (event) {
        case "object", "array" -> depth++;
        case "key", "string" -> startText(event);
        case "text" -> {
          String value = ((JsonString) data).value();
          if (value.length() == 65_536) fragments++;
          if (textDepth == depth) text.append(value);
        }
        case "scalar" -> {
          if (data instanceof JsonInteger number) observeNumber(number.value());
        }
        case "end" -> {
          if (textDepth == depth) finishText();
          depth--;
        }
        default -> throw new IOException("unknown transfer event: " + event);
      }
    }

    private void startText(String event) {
      boolean rootField =
          depth == 1
              && (event.equals("key") || rootKey.equals("kind") || rootKey.equals("snapshot"));
      boolean nestedField =
          depth == 2
              && event.equals("key")
              && (rootKey.equals("buffer") || rootKey.equals("versions"));
      depth++;
      if (rootField || nestedField) {
        textDepth = depth;
        textEvent = event;
        text.setLength(0);
      }
    }

    private void finishText() {
      String value = text.toString();
      if (depth == 3) nestedKey = value;
      else if (textEvent.equals("key")) rootKey = value;
      else if (rootKey.equals("kind")) kind = value;
      else if (rootKey.equals("snapshot")) snapshot = value;
      textDepth = 0;
    }

    private void observeNumber(long number) {
      if (depth == 1 && rootKey.equals("compile")) compile = number;
      if (depth == 2 && rootKey.equals("buffer") && nestedKey.equals("version")) {
        bufferVersion = number;
      }
      if (depth == 2 && rootKey.equals("versions") && nestedKey.equals(FLOOR)) {
        floorVersion = number;
      }
    }

    private static long number(JsonObject value, String key) {
      return ((JsonInteger) value.members().get(key)).value();
    }
  }

  /// Relays complete original frames while withholding one complete acknowledgment.
  private static final class Gate implements AutoCloseable {
    private final Scenario scenario;
    private final SeedChange seedChange;
    private final CompletableFuture<Process> replacement = new CompletableFuture<>();
    private final CompletableFuture<String> replacementError = new CompletableFuture<>();
    private final CountDownLatch replayHeld = new CountDownLatch(1);
    private final CountDownLatch activationSettled = new CountDownLatch(1);
    private final List<String> trace = new CopyOnWriteArrayList<>();
    private final List<Long> startedVersions = new CopyOnWriteArrayList<>();
    private final AtomicInteger children = new AtomicInteger();
    private final CountDownLatch held = new CountDownLatch(1);
    private final CountDownLatch later = new CountDownLatch(1);
    private final CountDownLatch acceptedVersion3 = new CountDownLatch(1);
    private final List<String> fromChild = new CopyOnWriteArrayList<>();
    private final List<Long> compiled = new CopyOnWriteArrayList<>();
    private final List<Long> preparations = new CopyOnWriteArrayList<>();
    private final List<Long> acknowledgments = new CopyOnWriteArrayList<>();
    private final List<Thread> pumps = new CopyOnWriteArrayList<>();
    private final List<Process> processes = new CopyOnWriteArrayList<>();
    private final Object lock = new Object();
    private volatile Process child;
    private HeldAcknowledgment waiting;
    private volatile String preparedSnapshot = "";
    private volatile List<String> preparationPrefix = List.of();
    private volatile List<Long> preparationCompiled = List.of();
    private volatile int preparationFragments;

    Gate(Scenario scenario, SeedChange seedChange) {
      this.scenario = scenario;
      this.seedChange = seedChange;
    }

    String diagnostic() {
      return "children=" + children + " trace=" + trace + " relay=" + fromChild;
    }

    Process wrap(Process process) throws IOException {
      var generation = new Generation(children.incrementAndGet());
      child = process;
      if (generation.isReplacement() && seedChange != SeedChange.NONE) {
        replacement.complete(process);
        Thread.ofVirtual()
            .start(() -> {
              try {
                replacementError.complete(
                    new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
              } catch (IOException failure) {
                replacementError.completeExceptionally(failure);
              }
            });
      }
      var toGate = new PipedOutputStream();
      var fromFront = new PipedInputStream(toGate, 1 << 20);
      var toFront = new PipedInputStream(1 << 20);
      var fromChildPipe = new PipedOutputStream(toFront);
      startRelay(generation, Direction.TO_CHILD, fromFront, process.getOutputStream());
      startRelay(generation, Direction.FROM_CHILD, process.getInputStream(), fromChildPipe);
      Process wrapper =
          new Process() {
            @Override
            public OutputStream getOutputStream() {
              return toGate;
            }

            @Override
            public InputStream getInputStream() {
              return toFront;
            }

            @Override
            public InputStream getErrorStream() {
              return process.getErrorStream();
            }

            @Override
            public int waitFor() throws InterruptedException {
              return process.waitFor();
            }

            @Override
            public boolean waitFor(long time, TimeUnit unit) throws InterruptedException {
              return process.waitFor(time, unit);
            }

            @Override
            public int exitValue() {
              return process.exitValue();
            }

            @Override
            public void destroy() {
              process.destroy();
              closePipes();
            }

            @Override
            public Process destroyForcibly() {
              process.destroyForcibly();
              closePipes();
              return this;
            }

            private void closePipes() {
              try {
                fromFront.close();
                toGate.close();
                toFront.close();
                fromChildPipe.close();
              } catch (IOException failure) {
                fromChild.add("pipe close failed: " + failure);
              }
            }
          };
      processes.add(wrapper);
      return wrapper;
    }

    private void startRelay(
        Generation generation, Direction direction, InputStream input, OutputStream output) {
      var relay = new Relay(generation, direction, output);
      pumps.add(
          Thread.ofVirtual()
              .name("gate-" + generation.number + "-" + direction)
              .start(() -> relay.pump(input)));
    }

    private void observeReport(Transfer transfer) {
      switch (transfer.kind) {
        case "prepare_bound" -> {
          preparations.add(transfer.compile);
          if (transfer.compile == 3) {
            preparedSnapshot = transfer.snapshot;
            preparationPrefix = List.copyOf(fromChild);
            preparationCompiled = List.copyOf(compiled);
            preparationFragments = transfer.fragments;
          }
        }
        case "compiled" -> compiled.add(transfer.compile);
        case "buffer" -> {
          if (transfer.bufferVersion == 3) acceptedVersion3.countDown();
        }
        default -> {}
      }
    }

    /// The processes at each end write different controls on the relayed pipes.
    private enum Direction {
      TO_CHILD,
      FROM_CHILD
    }

    /// Both halves of a child's relay share the activation barrier for that child.
    private static final class Generation {
      private final int number;
      private volatile boolean activating;

      Generation(int number) {
        this.number = number;
      }

      boolean isReplacement() {
        return number == 2;
      }
    }

    /// Pumps one direction without holding up traffic in the opposite direction.
    private final class Relay {
      private final Generation generation;
      private final Direction direction;
      private final OutputStream output;
      private boolean holdTake;

      Relay(Generation generation, Direction direction, OutputStream output) {
        this.generation = generation;
        this.direction = direction;
        this.output = output;
      }

      private void pump(InputStream input) {
        try (input;
            output) {
          var transfer = new Transfer();
          for (Wire frame = Wire.read(input, true); frame != null; frame = Wire.read(input, true)) {
            switch (frame.kind()) {
              case "message" -> message(frame);
              case "control" -> {
                if (transfer.add(frame)) {
                  control(transfer);
                  transfer = new Transfer();
                }
              }
              default -> throw new IOException("unexpected frame kind: " + frame.kind());
            }
          }
        } catch (IOException | RuntimeException failure) {
          fromChild.add(Thread.currentThread().getName() + " failed: " + failure);
        }
      }

      private void message(Wire frame) throws IOException {
        String body = new String(frame.body(), StandardCharsets.UTF_8);
        if (direction == Direction.FROM_CHILD) {
          fromChild.add(body);
          write(frame.bytes());
          return;
        }
        long version = changeVersion(body);
        if (scenario == Scenario.REPLAY
            && generation.isReplacement()
            && (version == 2 || version == 3)) {
          trace.add("change " + version);
        }
        write(frame.bytes());
        if (version == 3 && held.getCount() == 0) later.countDown();
      }

      private void control(Transfer transfer) throws IOException {
        if (direction == Direction.FROM_CHILD) {
          observeReport(transfer);
        }
        if (scenario == Scenario.REPLAY && replayControl(transfer)) return;
        if (transfer.kind.equals("bound_ack") && direction == Direction.TO_CHILD) {
          acknowledgments.add(transfer.compile);
          if (scenario == Scenario.CHECKPOINT && transfer.compile == 3) {
            holdAcknowledgment(transfer);
            return;
          }
        }
        byte[] bytes = transfer.bytes.toByteArray();
        if (seedChange != SeedChange.NONE
            && generation.isReplacement()
            && direction == Direction.TO_CHILD
            && transfer.kind.equals("begin")) {
          bytes = changedSeed(bytes, seedChange);
        }
        write(bytes);
      }

      private boolean replayControl(Transfer transfer) {
        if (direction == Direction.TO_CHILD) {
          if (generation.isReplacement()) observeReplayInput(transfer);
        } else if (generation.isReplacement()) {
          observeReplayReport(transfer);
        } else {
          if (transfer.kind.equals("buffer")) holdTake = true;
          if (holdTake && transfer.kind.equals("take")) {
            // Keep the accepted buffer in the seed while leaving its following changes queued.
            replayHeld.countDown();
            return true;
          }
        }
        return false;
      }

      private void observeReplayInput(Transfer transfer) {
        switch (transfer.kind) {
          case "begin" -> {
            if (transfer.fragments > 0) trace.add("begin fragmented");
          }
          case "unreadable" -> trace.add("unreadable");
          case "activate" -> {
            trace.add("activate");
            // The take that requested activation has already crossed this relay pair.
            generation.activating = true;
          }
          default -> {}
        }
      }

      private void observeReplayReport(Transfer transfer) {
        switch (transfer.kind) {
          case "started" -> {
            trace.add("started");
            startedVersions.add(transfer.floorVersion);
          }
          case "take" -> {
            if (generation.activating) activationSettled.countDown();
          }
          default -> {}
        }
      }

      private void holdAcknowledgment(Transfer transfer) throws IOException {
        if (!transfer.snapshot.equals(preparedSnapshot)) {
          throw new IOException(
              "acknowledgment mismatch: " + transfer.snapshot + " vs " + preparedSnapshot);
        }
        synchronized (lock) {
          waiting = new HeldAcknowledgment(transfer.bytes, this);
        }
        held.countDown();
      }

      /// Release and ordinary traffic share this output, so each transfer has one writer at a time.
      private synchronized void write(byte[] bytes) throws IOException {
        output.write(bytes);
        output.flush();
      }
    }

    void release() throws IOException {
      HeldAcknowledgment acknowledgment;
      synchronized (lock) {
        acknowledgment = waiting;
        waiting = null;
      }
      if (acknowledgment != null)
        acknowledgment.relay().write(acknowledgment.bytes().toByteArray());
    }

    /// Keeps a held acknowledgment paired with its generation's output and serialization lock.
    private record HeldAcknowledgment(ByteArrayOutputStream bytes, Relay relay) {}

    @Override
    public void close() throws IOException {
      try {
        release();
      } finally {
        awaitStop();
      }
    }

    private void awaitStop() throws IOException {
      try {
        for (Process process : processes) {
          process.destroyForcibly();
          assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        }
        for (Thread pump : pumps) {
          pump.join(10_000);
          assertFalse(pump.isAlive(), pump.getName() + " " + diagnostic());
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted while stopping relay", interrupted);
      }
    }
  }
}
