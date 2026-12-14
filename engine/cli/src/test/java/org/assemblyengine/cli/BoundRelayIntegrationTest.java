package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EditorInputs;
import org.assemblyengine.serve.Launcher;
import org.assemblyengine.serve.ServeServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises a real front and compile process across a delayed checkpoint acknowledgment.
class BoundRelayIntegrationTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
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
      try (var paths = Files.walk(FIXTURE)) {
        for (Path path : paths.toList()) {
          Path target = directory.resolve(FIXTURE.relativize(path));
          if (Files.isDirectory(path)) Files.createDirectories(target);
          else Files.copy(path, target);
        }
      }

      try (var session = new Session(directory, false, change)) {
        session.send(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                + directory.toUri()
                + "\"}}");
        session.await(s -> s.contains("\"id\":1"));
        session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
        session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
        String elements = session.await(s -> s.contains("\"id\":2"));
        String identity = ((JsonString) result(elements).members().get("snapshot")).value();
        String uri = directory.resolve("floor.ae").toUri().toString();

        session.send(open(uri, 1, "invalid {"));
        session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/elements\"}");
        String stale = session.await(s -> s.contains("\"id\":3"));
        assertTrue(stale.contains("\"stale\":true") && stale.contains(identity), stale);

        session.gate.child.destroyForcibly();
        session.await(s -> s.contains("ae/compile/stopped"));
        session.send(
            "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
                + identity
                + "\",\"region\":{\"min\":[0,0,0],\"max\":[0,0,0]}}}");
        Process replacement = session.gate.replacement.get(30, TimeUnit.SECONDS);
        if (change == SeedChange.LEGACY) {
          String answer = session.await(s -> s.contains("\"id\":4"));
          assertTrue(
              answer.contains("\"code\":-32801") && answer.contains("Content modified"), answer);
          assertTrue(replacement.isAlive());
        } else {
          String answer = session.await(s -> s.contains("\"id\":4"));
          assertEquals(
              "{\"error\":{\"code\":-32803,\"data\":{\"reason\":\"exited\"},\"message\":\"Compile stopped\"},\"id\":4,\"jsonrpc\":\"2.0\"}",
              answer);
          assertTrue(replacement.waitFor(30, TimeUnit.SECONDS), change.toString());
          assertEquals(3, replacement.exitValue(), change.toString());
          assertTrue(
              session
                  .gate
                  .replacementError
                  .get(30, TimeUnit.SECONDS)
                  .contains("engine fault recipe-codec:"),
              change.toString());
        }
      }
    }
  }

  @Test
  void closesTheClientReaderOnlyAfterDrainingTheLastReply() throws Exception {
    Files.copy(FIXTURE.resolve("site.ae"), site.resolve("site.ae"));
    var session = new Session(site);
    try (session) {
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri()
              + "\"}}");
    }
    assertTrue(
        session.received.stream().anyMatch(s -> s.contains("\"id\":1") && s.contains("\"result\"")),
        session.received.toString());
    assertTrue(
        session.messages.stream().noneMatch(s -> s.startsWith("reader failed:")),
        session.messages.toString());
  }

  @Test
  void aBoundCompileWaitsForAcknowledgmentBeforeEditorPublicationAndAnswer() throws Exception {
    for (String name : List.of("site.ae", "floor.ae")) {
      Files.copy(FIXTURE.resolve(name), site.resolve(name));
    }
    try (var session = new Session(site)) {
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri()
              + "\",\"capabilities\":{\"experimental\":{\"ae\":{\"status\":true}}}}}");
      session.await(s -> s.contains("\"id\":1"));
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.await(s -> s.contains("\"method\":\"ae/status\"") && s.contains("\"compile\":1"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String a = session.await(s -> s.contains("\"id\":2") && s.contains("\"stale\":false"));

      String uri = site.resolve("floor.ae").toUri().toString();
      String valid = Files.readString(site.resolve("floor.ae"));
      session.send(open(uri, 1, "cells floor {\n"));
      session.await(s -> s.contains("AE1001") && s.contains("\"version\":1"));
      session.await(s -> s.contains("\"method\":\"ae/status\"") && s.contains("\"compile\":2"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/elements\"}");
      String stale = session.await(s -> s.contains("\"id\":4"));
      assertTrue(stale.contains("\"stale\":true"), stale);
      assertEquals(result(a).members().get("snapshot"), result(stale).members().get("snapshot"));
      session.send(change(uri, 2, valid + " ".repeat(70_000)));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/workspace/settings\"}");
      assertTrue(
          session.gate.held.await(30, TimeUnit.SECONDS),
          "B acknowledgment did not reach the gate: " + session.gate.fromChild);
      List<String> prefix = session.gate.preparationPrefix;
      assertFalse(
          prefix.stream()
              .anyMatch(s ->
                  s.contains("\"id\":3")
                      || s.contains("\"compile\":3")
                      || (s.contains("\"version\":2") && s.contains("publishDiagnostics"))),
          prefix.toString());
      assertFalse(
          session.gate.preparationCompiled.contains(3L),
          session.gate.preparationCompiled.toString());
      assertTrue(
          session.gate.preparationFragments > 0, "B checkpoint did not contain fragmented text");
      assertEquals(List.of(1L, 3L), session.gate.preparations);
      assertEquals(List.of(1L, 3L), session.gate.acknowledgments);

      session.send(change(uri, 3, valid + " ".repeat(70_001)));
      assertTrue(
          session.gate.later.await(30, TimeUnit.SECONDS), "later input did not cross the pipe");
      assertFalse(
          session.received.stream().anyMatch(s -> s.contains("\"id\":3")),
          session.received.toString());
      session.gate.release();

      session.await(s ->
          s.contains("publishDiagnostics")
              && s.contains("\"version\":2")
              && s.contains("\"diagnostics\":[]"));
      session.await(s -> s.contains("\"method\":\"ae/status\"") && s.contains("\"compile\":3"));
      String answer = session.await(s -> s.contains("\"id\":3"));
      assertTrue(
          answer.contains("\"compile\":3")
              && answer.contains("\"stale\":false")
              && answer.contains("\"floor.ae\":2"),
          answer);
      session.await(s -> s.contains("\"method\":\"ae/status\"") && s.contains("\"compile\":4"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/workspace/settings\"}");
      String c = session.await(s -> s.contains("\"id\":5"));
      assertTrue(c.contains("\"compile\":4") && c.contains("\"floor.ae\":3"), c);
      assertEquals(1, session.gate.compiled.stream().filter(n -> n == 3).count());
      assertEquals(
          1,
          session.received.stream()
              .filter(s ->
                  s.contains("publishDiagnostics")
                      && s.contains("\"version\":2")
                      && s.contains("\"diagnostics\":[]"))
              .count());
      assertEquals(
          1,
          session.received.stream()
              .filter(s -> s.contains("\"method\":\"ae/status\"") && s.contains("\"compile\":3"))
              .count());
      assertEquals(1, session.received.stream().filter(s -> s.contains("\"id\":3")).count());
      assertTrue(session.gate.acceptedVersion3.await(30, TimeUnit.SECONDS));
    }
  }

  @Test
  void aReplacementRestoresBeforeReplayingChangesAndStartsWithTheirVersions() throws Exception {
    for (String name : List.of("site.ae", "floor.ae")) {
      Files.copy(FIXTURE.resolve(name), site.resolve(name));
    }
    try (var session = new Session(site, true)) {
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri()
              + "\",\"capabilities\":{\"experimental\":{\"ae\":{\"status\":true}}}}}");
      session.await(s -> s.contains("\"id\":1"));
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.await(s -> s.contains("\"method\":\"ae/status\"") && s.contains("\"compile\":1"));
      String uri = site.resolve("floor.ae").toUri().toString();
      String design = Files.readString(site.resolve("floor.ae")) + " ".repeat(70_000);
      session.send(open(uri, 1, design));
      assertTrue(
          session.gate.replayHeld.await(30, TimeUnit.SECONDS), session.gate.trace.toString());

      session.send(change(uri, 2, design + " "));
      session.send("{");
      session.await(s -> s.contains("Parse error"));
      session.await(s -> s.contains("\"method\":\"ae/resync\""));
      session.send(change(uri, 3, design + "  "));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"ae/tool/list\"}");
      session.await(s -> s.contains("\"id\":9"));
      session.gate.child.destroyForcibly();
      session.await(s -> s.contains("\"method\":\"ae/compile/stopped\""));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/settings\"}");
      String answer = session.await(s -> s.contains("\"id\":2"));
      assertTrue(answer.contains("\"floor.ae\":3"), answer);
      assertEquals(List.of(3L), session.gate.startedVersions, session.gate.diagnostic());

      List<String> trace = List.copyOf(session.gate.trace);
      assertTrue(trace.indexOf("begin fragmented") >= 0, trace.toString());
      assertTrue(trace.indexOf("begin fragmented") < trace.indexOf("change 2"), trace.toString());
      assertTrue(trace.indexOf("change 2") < trace.indexOf("unreadable"), trace.toString());
      assertTrue(trace.indexOf("unreadable") < trace.indexOf("change 3"), trace.toString());
      assertTrue(trace.indexOf("change 3") < trace.indexOf("activate"), trace.toString());
      assertTrue(trace.indexOf("activate") < trace.indexOf("started"), trace.toString());
      assertEquals(1, session.received.stream().filter(s -> s.contains("Parse error")).count());
      assertEquals(
          1, session.received.stream().filter(s -> s.contains("\"method\":\"ae/resync\"")).count());

      session.send(change(uri, 4, design + "   "));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/workspace/settings\"}");
      String later = session.await(s -> s.contains("\"id\":3"));
      assertTrue(later.contains("\"floor.ae\":4"), later);
      assertEquals(1, session.received.stream().filter(s -> s.contains("Parse error")).count());
      assertEquals(
          1, session.received.stream().filter(s -> s.contains("\"method\":\"ae/resync\"")).count());
    }
  }

  @Test
  void overflowReplaysPendingAndFreshResynchronizationsBeforeActivation() throws Exception {
    for (String name : List.of("site.ae", "floor.ae")) {
      Files.copy(FIXTURE.resolve(name), site.resolve(name));
    }
    try (var session = new Session(site, true)) {
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri()
              + "\"}}");
      session.await(s -> s.contains("\"id\":1"));
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      String uri = site.resolve("floor.ae").toUri().toString();
      String design = Files.readString(site.resolve("floor.ae")) + " ".repeat(70_000);
      session.send(open(uri, 1, design));
      assertTrue(session.gate.replayHeld.await(30, TimeUnit.SECONDS), session.gate.diagnostic());

      String change2 = change(uri, 2, design + " ");
      String change3 = change(uri, 3, design + "  ");
      session.send(change2);
      session.send("{");
      session.await(s -> s.contains("Parse error"));
      session.await(s -> s.contains("\"method\":\"ae/resync\""));
      session.send(change3);
      String large = design + " ".repeat(978_000);
      long queued =
          change2.getBytes(StandardCharsets.UTF_8).length
              + 1L
              + change3.getBytes(StandardCharsets.UTF_8).length;
      long bound = 64L * 1024 * 1024;
      for (int version = 4; version <= 67; version++) {
        long size = change(uri, version, large).getBytes(StandardCharsets.UTF_8).length;
        if (version < 67) assertTrue(queued + size <= bound);
        else assertTrue(queued + size > bound);
        queued += size;
        session.send(change(uri, version, large));
      }
      session.await(s -> s.contains("\"method\":\"ae/resync\""));
      assertTrue(
          session.gate.activationSettled.await(60, TimeUnit.SECONDS),
          session.gate.diagnostic() + " client=" + session.received + " front=" + session.errors);
      assertTrue(
          session.received.stream().anyMatch(s -> s.contains("\"reason\":\"overflow\"")),
          session.received.toString());
      assertEquals(
          1, session.received.stream().filter(s -> s.contains("\"reason\":\"overflow\"")).count());

      List<String> trace = List.copyOf(session.gate.trace);
      assertTrue(trace.contains("begin fragmented"), trace.toString());
      assertTrue(trace.indexOf("begin fragmented") < trace.indexOf("change 2"), trace.toString());
      assertTrue(trace.indexOf("change 2") < trace.indexOf("unreadable"), trace.toString());
      assertTrue(trace.indexOf("unreadable") < trace.indexOf("change 3"), trace.toString());
      assertTrue(trace.indexOf("change 3") < trace.lastIndexOf("unreadable"), trace.toString());
      assertTrue(trace.lastIndexOf("unreadable") < trace.indexOf("activate"), trace.toString());
      assertEquals(2, trace.stream().filter("unreadable"::equals).count());
      assertFalse(trace.contains("started"), trace.toString());
      assertEquals(1, session.received.stream().filter(s -> s.contains("Parse error")).count());
      assertEquals(
          2, session.received.stream().filter(s -> s.contains("\"method\":\"ae/resync\"")).count());

      session.send(change(uri, 100, design + "   "));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/workspace/settings\"}");
      String answer = session.await(s -> s.contains("\"id\":2"));
      assertTrue(answer.contains("\"floor.ae\":100"), answer);
      assertEquals(List.of(100L), session.gate.startedVersions, session.gate.diagnostic());
      assertEquals(1, session.received.stream().filter(s -> s.contains("Parse error")).count());
      assertEquals(
          2, session.received.stream().filter(s -> s.contains("\"method\":\"ae/resync\"")).count());
    }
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

  private static String json(String text) {
    return new String(CanonicalJson.write(new JsonString(text)), StandardCharsets.UTF_8);
  }

  private static JsonObject result(String message) {
    var parsed = (ReadResult.Accepted) CanonicalJson.read(message.getBytes(StandardCharsets.UTF_8));
    return (JsonObject) ((JsonObject) parsed.value()).members().get("result");
  }

  private static byte[] changedSeed(byte[] bytes, SeedChange change) throws IOException {
    var frames = new ArrayList<JsonObject>();
    var input = new ByteArrayInputStream(bytes);
    for (Wire frame = Wire.read(input, true); frame != null; frame = Wire.read(input, true)) {
      frames.add((JsonObject) ((ReadResult.Accepted) CanonicalJson.read(frame.body())).value());
    }

    int key = -1;
    String wanted = change == SeedChange.LEGACY ? "design" : "recipe";
    for (int index = 1; index < frames.size(); index++) {
      if (new JsonString(wanted).equals(frames.get(index).members().get("data"))
          && new JsonString("key").equals(frames.get(index - 1).members().get("event"))) {
        if (key >= 0) throw new IOException("seed contains repeated " + wanted);
        key = index - 1;
      }
    }
    if (key < 0) throw new IOException("seed has no " + wanted);

    if (change == SeedChange.LEGACY) {
      int end = key + 3;
      int depth = 0;
      do {
        String event = ((JsonString) frames.get(end++).members().get("event")).value();
        if (List.of("object", "array", "key", "string").contains(event)) depth++;
        if (event.equals("end")) depth--;
      } while (depth > 0);
      frames.subList(key, end).clear();
    } else {
      int text = key + 4;
      JsonObject frame = frames.get(text);
      String encoded = ((JsonString) frame.members().get("data")).value();
      String replacement = "!";
      if (change == SeedChange.UNSUPPORTED) {
        String recipe = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        String changed = recipe.replace("\"version\":1", "\"version\":2");
        if (changed.equals(recipe)) throw new IOException("recipe version not found");
        replacement = Base64.getEncoder().encodeToString(changed.getBytes(StandardCharsets.UTF_8));
      }
      var members = new LinkedHashMap<>(frame.members());
      members.put("data", new JsonString(replacement));
      frames.set(text, new JsonObject(members));
    }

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

  /// A client session with a gate around the real compile child.
  private static final class Session implements AutoCloseable {
    private final PipedOutputStream client = new PipedOutputStream();
    private final InputStream output;
    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final List<String> received = new CopyOnWriteArrayList<>();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    private final Gate gate;
    private final CompletableFuture<Integer> server;
    private final Thread reader;
    private volatile Thread serverThread;

    Session(Path site) throws IOException {
      this(site, false);
    }

    Session(Path site, boolean replay) throws IOException {
      this(site, replay, SeedChange.NONE);
    }

    Session(Path site, boolean replay, SeedChange seedChange) throws IOException {
      gate = new Gate(replay, seedChange);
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
          CompletableFuture.supplyAsync(() -> {
            serverThread = Thread.currentThread();
            try (serverOutput) {
              return ServeServer.run(
                  new ServeServer.Streams(input, serverOutput, new PrintStream(errors)),
                  new RelayedProtocol(),
                  role -> {
                    Process child;
                    if (role == Launcher.Role.COMPILE
                        && seedChange != SeedChange.NONE
                        && !compileCommand.isEmpty()) {
                      child = new ProcessBuilder(compileCommand).directory(site.toFile()).start();
                    } else {
                      child = launcher.start(role);
                      if (role == Launcher.Role.COMPILE && seedChange != SeedChange.NONE) {
                        ProcessHandle.Info info = child.info();
                        compileCommand.add(info.command().orElseThrow());
                        compileCommand.addAll(List.of(info.arguments().orElseThrow()));
                      }
                    }
                    return role == Launcher.Role.COMPILE ? gate.wrap(child) : child;
                  });
            } catch (IOException failure) {
              throw new IllegalStateException(failure);
            }
          });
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
                  messages.add("reader failed: " + failure);
                }
              });
    }

    void send(String body) throws IOException {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      client.write(
          ("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      client.write(bytes);
      client.flush();
    }

    String await(Predicate<String> match) throws InterruptedException {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (true) {
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new AssertionError("missing message; received " + received);
        String next = messages.poll(left, TimeUnit.NANOSECONDS);
        if (next == null) throw new AssertionError("missing message; received " + received);
        if (match.test(next)) return next;
      }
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
        assertFalse(reader.isAlive());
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
    private String mode = "";
    private String key = "";
    private final StringBuilder text = new StringBuilder();
    private String kind = "";
    private String snapshot = "";
    private long compile = -1;
    private boolean version3;
    private boolean versionKey;
    private boolean floorKey;
    private long floorVersion = -1;
    private int fragments;

    boolean add(Wire frame) throws IOException {
      bytes.write(frame.bytes());
      if (bytes.size() > 32 * 1024 * 1024) throw new IOException("control transfer too large");
      JsonObject e = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(frame.body())).value();
      long identity = number(e, "id");
      if (id == -1) id = identity;
      if (identity != id || number(e, "version") != 1)
        throw new IOException("transfer identity mismatch");
      if (e.members().containsKey("count")) {
        if (number(e, "count") != ordinal || ordinal == 0)
          throw new IOException("transfer count mismatch");
        return true;
      }
      if (number(e, "ordinal") != ordinal++) throw new IOException("transfer ordinal mismatch");
      String event = ((JsonString) e.members().get("event")).value();
      if (event.equals("text")
          && e.members().get("data") instanceof JsonString value
          && value.value().length() == 65_536) fragments++;
      if (event.equals("object")
          || event.equals("array")
          || event.equals("key")
          || event.equals("string")) {
        if (depth == 1 && (event.equals("key") || event.equals("string"))) {
          mode = event;
          text.setLength(0);
        }
        depth++;
      } else if (event.equals("end")) {
        if (depth == 2 && !mode.isEmpty()) {
          if (mode.equals("key")) key = text.toString();
          else if (key.equals("kind")) kind = text.toString();
          else if (key.equals("snapshot")) snapshot = text.toString();
          mode = "";
        }
        depth--;
      } else if (depth == 2 && event.equals("text") && !mode.isEmpty()) {
        text.append(((JsonString) e.members().get("data")).value());
      } else if (depth == 1 && event.equals("scalar") && key.equals("compile")) {
        compile = ((JsonInteger) e.members().get("data")).value();
      }
      if (event.equals("text")
          && e.members().get("data") instanceof JsonString s
          && s.value().equals("version")) versionKey = true;
      if (versionKey && event.equals("scalar")) {
        version3 = e.members().get("data") instanceof JsonInteger n && n.value() == 3;
        versionKey = false;
      }
      if (event.equals("text")
          && e.members().get("data") instanceof JsonString s
          && s.value().equals("floor.ae")) floorKey = true;
      if (floorKey && event.equals("scalar")) {
        if (e.members().get("data") instanceof JsonInteger n) floorVersion = n.value();
        floorKey = false;
      }
      return false;
    }

    private static long number(JsonObject value, String key) {
      return ((JsonInteger) value.members().get(key)).value();
    }
  }

  /// Relays complete original frames while withholding one complete acknowledgment.
  private static final class Gate implements AutoCloseable {
    private final boolean replay;
    private final SeedChange seedChange;
    private final CompletableFuture<Process> replacement = new CompletableFuture<>();
    private final CompletableFuture<String> replacementError = new CompletableFuture<>();
    private final CountDownLatch replayHeld = new CountDownLatch(1);
    private final CountDownLatch activationSettled = new CountDownLatch(1);
    private final List<String> trace = new CopyOnWriteArrayList<>();
    private final List<Long> startedVersions = new CopyOnWriteArrayList<>();
    private int children;
    private boolean activationSent;
    private final CountDownLatch held = new CountDownLatch(1);
    private final CountDownLatch later = new CountDownLatch(1);
    private final CountDownLatch acceptedVersion3 = new CountDownLatch(1);
    private final List<String> fromChild = new CopyOnWriteArrayList<>();
    private final List<Long> compiled = new CopyOnWriteArrayList<>();
    private final List<Long> preparations = new CopyOnWriteArrayList<>();
    private final List<Long> acknowledgments = new CopyOnWriteArrayList<>();
    private final List<Thread> pumps = new ArrayList<>();
    private final List<Process> processes = new ArrayList<>();
    private final Object lock = new Object();
    private volatile Process child;
    private HeldAcknowledgment waiting;
    private volatile String preparedSnapshot = "";
    private volatile List<String> preparationPrefix = List.of();
    private volatile List<Long> preparationCompiled = List.of();
    private volatile int preparationFragments;

    Gate(boolean replay, SeedChange seedChange) {
      this.replay = replay;
      this.seedChange = seedChange;
    }

    String diagnostic() {
      return "children=" + children + " trace=" + trace + " relay=" + fromChild;
    }

    Process wrap(Process process) throws IOException {
      int generation = ++children;
      child = process;
      if (generation == 2 && seedChange != SeedChange.NONE) {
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
      var generationLock = new Object();
      pumps.add(
          Thread.ofVirtual()
              .name("gate-" + generation + "-to-child")
              .start(() ->
                  pump(fromFront, process.getOutputStream(), true, generation, generationLock)));
      pumps.add(
          Thread.ofVirtual()
              .name("gate-" + generation + "-from-child")
              .start(() ->
                  pump(
                      process.getInputStream(), fromChildPipe, false, generation, generationLock)));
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

    private void pump(
        InputStream input,
        OutputStream output,
        boolean towardChild,
        int generation,
        Object generationLock) {
      try (input;
          output) {
        Transfer transfer = new Transfer();
        boolean holdTake = false;
        for (Wire frame = Wire.read(input, true); frame != null; frame = Wire.read(input, true)) {
          if (frame.kind().equals("message")) {
            String body = new String(frame.body(), StandardCharsets.UTF_8);
            if (replay && generation == 2 && towardChild && body.contains("didChange")) {
              if (body.contains("\"version\":2")) trace.add("change 2");
              if (body.contains("\"version\":3")) trace.add("change 3");
            }
            if (!towardChild) fromChild.add(body);
            write(output, frame.bytes(), generationLock);
            if (towardChild && held.getCount() == 0 && body.contains("\"version\":3"))
              later.countDown();
          } else if (transfer.add(frame)) {
            if (generation == 2
                && towardChild
                && transfer.kind.equals("begin")
                && seedChange != SeedChange.NONE) {
              write(output, changedSeed(transfer.bytes.toByteArray(), seedChange), generationLock);
              transfer = new Transfer();
              continue;
            }
            if (replay && generation == 1 && !towardChild && transfer.kind.equals("buffer")) {
              holdTake = true;
            }
            if (replay
                && generation == 1
                && !towardChild
                && holdTake
                && transfer.kind.equals("take")) {
              replayHeld.countDown();
              transfer = new Transfer();
              continue;
            }
            if (replay && generation == 2) {
              if (towardChild && transfer.kind.equals("begin") && transfer.fragments > 0)
                trace.add("begin fragmented");
              if (towardChild && transfer.kind.equals("unreadable")) trace.add("unreadable");
              if (towardChild && transfer.kind.equals("activate")) trace.add("activate");
              if (!towardChild && transfer.kind.equals("started")) {
                trace.add("started");
                startedVersions.add(transfer.floorVersion);
              }
              if (!towardChild && transfer.kind.equals("take")) {
                synchronized (generationLock) {
                  if (activationSent) activationSettled.countDown();
                }
              }
              if (towardChild && transfer.kind.equals("activate")) {
                synchronized (generationLock) {
                  write(output, transfer.bytes.toByteArray(), generationLock);
                  activationSent = true;
                }
                transfer = new Transfer();
                continue;
              }
            }
            if (!towardChild && transfer.kind.equals("prepare_bound"))
              preparations.add(transfer.compile);
            if (towardChild && transfer.kind.equals("bound_ack"))
              acknowledgments.add(transfer.compile);
            if (!towardChild && transfer.kind.equals("prepare_bound") && transfer.compile == 3) {
              preparedSnapshot = transfer.snapshot;
              preparationPrefix = List.copyOf(fromChild);
              preparationCompiled = List.copyOf(compiled);
              preparationFragments = transfer.fragments;
            }
            if (!towardChild && transfer.kind.equals("compiled")) compiled.add(transfer.compile);
            if (!towardChild && transfer.kind.equals("buffer") && transfer.version3)
              acceptedVersion3.countDown();
            if (!replay
                && towardChild
                && transfer.kind.equals("bound_ack")
                && transfer.compile == 3) {
              if (!transfer.snapshot.equals(preparedSnapshot))
                throw new IOException("acknowledgment mismatch");
              synchronized (lock) {
                waiting = new HeldAcknowledgment(transfer.bytes, output, generationLock);
              }
              held.countDown();
            } else {
              write(output, transfer.bytes.toByteArray(), generationLock);
            }
            transfer = new Transfer();
          }
        }
      } catch (IOException failure) {
        fromChild.add("relay " + generation + " " + towardChild + " failed: " + failure);
      }
    }

    private void write(OutputStream output, byte[] bytes, Object generationLock)
        throws IOException {
      synchronized (generationLock) {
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
        write(
            acknowledgment.output(),
            acknowledgment.bytes().toByteArray(),
            acknowledgment.generationLock());
    }

    /// Keeps a held acknowledgment paired with its generation's output and serialization lock.
    private record HeldAcknowledgment(
        ByteArrayOutputStream bytes, OutputStream output, Object generationLock) {}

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
