package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.world.WorldConversion;
import org.assemblyengine.lsp.CompileChannel.Resynchronization;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.CompileDeadlineFixture;
import org.assemblyengine.serve.Launcher;
import org.assemblyengine.serve.ServeServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine.Help.Ansi;

/// `ae serve` run whole: its own `initialize` answer, a compile process and a worker that are
/// processes of their own, a compile process that ends by itself started again by the next request,
/// and the arguments a child takes.
class ServeCommandTest {
  private static final int DOCUMENT_VERSION = 1;
  private static final int CHILD_EXIT_TIMEOUT_SECONDS = 30;
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");

  @TempDir Path site;

  @TempDir Path registeredInThisJvm;

  @BeforeEach
  void putTheMarkerOfAPartRegisteredInThisJvmBesideTheSite() throws IOException {
    site = site.toRealPath();
    // A worker child runs in the site's directory, where the part's default marker lands, so the
    // site's marker says what a child registered and this JVM's own captures leave it alone.
    System.setProperty(
        "assembly.rolesMarker", registeredInThisJvm.resolve("roads-registered").toString());
  }

  @AfterEach
  void clearTheMarkerLocation() {
    System.clearProperty("assembly.rolesMarker");
  }

  /// A CLI session and its client's ends of standard input and output.
  private final class Session implements AutoCloseable {
    private final OutputStream client;
    private final InputStream server;
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();
    // The piped streams use the reader thread's liveness to tell whether the reader went away.
    private final ExecutorService threads =
        Executors.newFixedThreadPool(2, Thread.ofPlatform().name("serve-test-", 1).factory());
    private final Future<Integer> status;
    private final Process process;

    Session() throws IOException {
      this(site, List.of("serve"));
    }

    /// A session of `ae` with these arguments, in this site directory.
    Session(Path directory, List<String> arguments) throws IOException {
      this(directory, arguments, null);
    }

    Session(Path directory, List<String> arguments, Launcher launcher) throws IOException {
      this((input, output, error) ->
          launcher == null
              ? Ae.run(arguments, directory, input, new Ae.Output(output, error, Ansi.OFF))
              : ServeServer.runWorld(
                  new ServeServer.Streams(input, output, error),
                  new RelayedProtocol(directory),
                  launcher,
                  org.assemblyengine.engine.WorldLayout.open(directory)));
    }

    /// Starts a front in this JVM with the supplied client streams.
    Session(StartSession start) throws IOException {
      var pipe = new PipedOutputStream();
      var replies = new PipedInputStream(1 << 20);
      client = pipe;
      server = replies;
      var input = new PipedInputStream(pipe, 1 << 20);
      var output = new PrintStream(new PipedOutputStream(replies), true, StandardCharsets.UTF_8);
      var error = new PrintStream(errors, true, StandardCharsets.UTF_8);
      process = null;
      status =
          threads.submit(() -> {
            try (input;
                output;
                error) {
              return start.run(input, output, error);
            }
          });
    }

    Session(Process process) {
      this.process = process;
      client = process.getOutputStream();
      server = process.getInputStream();
      status = process.onExit().thenApply(Process::exitValue);
    }

    void send(String message) throws IOException {
      byte[] body = message.getBytes(StandardCharsets.UTF_8);
      client.write(
          ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      client.write(body);
      client.flush();
    }

    /// Sends an ASCII frame without holding the whole client body in the server's JVM.
    void sendPadded(String start, int padding, String end) throws IOException {
      byte[] prefix = start.getBytes(StandardCharsets.US_ASCII);
      byte[] suffix = end.getBytes(StandardCharsets.US_ASCII);
      int length = prefix.length + padding + suffix.length;
      client.write(("Content-Length: " + length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      client.write(prefix);

      byte[] chunk = "x".repeat(8192).getBytes(StandardCharsets.US_ASCII);
      for (int remaining = padding; remaining > 0; remaining -= Math.min(remaining, chunk.length)) {
        client.write(chunk, 0, Math.min(remaining, chunk.length));
      }
      client.write(suffix);
      client.flush();
    }

    /// Reads messages until one contains `text`, and returns every one read.
    List<String> until(String text) throws Exception {
      var read = new ArrayList<String>();
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
      while (read.isEmpty() || !read.getLast().contains(text)) {
        Future<String> frame = threads.submit(() -> next(server));
        try {
          read.add(frame.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS));
        } catch (ExecutionException | TimeoutException failure) {
          throw new AssertionError(
              "waiting for "
                  + text
                  + " after "
                  + read
                  + "\nstderr:\n"
                  + errors.toString(StandardCharsets.UTF_8),
              failure instanceof ExecutionException ? failure.getCause() : failure);
        } finally {
          frame.cancel(true);
        }
      }
      return read;
    }

    @Override
    public void close() throws IOException, ExecutionException, TimeoutException {
      try {
        try (server;
            client) {
          if (status.isDone()) {
            throw new IOException("serve session ended before exit with status " + status.get());
          }
          send("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
          status.get(CHILD_EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } finally {
          stopThreadsAndProcess();
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("the session's end was interrupted", interrupted);
      }
    }

    private void stopThreadsAndProcess()
        throws InterruptedException, ExecutionException, TimeoutException {
      threads.shutdownNow();
      if (process != null && process.isAlive()) {
        List<ProcessHandle> children = process.descendants().toList();
        process.destroyForcibly();
        children.forEach(ProcessHandle::destroyForcibly);
        var exits =
            Stream.concat(Stream.of(process.toHandle()), children.stream())
                .map(ProcessHandle::onExit)
                .toArray(CompletableFuture<?>[]::new);
        CompletableFuture.allOf(exits).get(CHILD_EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      }
      assertTrue(
          threads.awaitTermination(CHILD_EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS),
          "serve session threads did not terminate");
    }
  }

  /// Starts the front on the test's client streams.
  @FunctionalInterface
  private interface StartSession {
    int run(InputStream input, PrintStream output, PrintStream error) throws IOException;
  }

  /// Holds the first real child's output until the server ends that child.
  private static final class HeldChild extends Process {
    private final Process child;
    private final CountDownLatch ended = new CountDownLatch(1);

    HeldChild(Process child) {
      this.child = child;
    }

    @Override
    public InputStream getInputStream() {
      return new FilterInputStream(child.getInputStream()) {
        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
          try {
            ended.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
          }
          return super.read(bytes, offset, length);
        }
      };
    }

    @Override
    public OutputStream getOutputStream() {
      return child.getOutputStream();
    }

    @Override
    public InputStream getErrorStream() {
      return child.getErrorStream();
    }

    @Override
    public int waitFor() throws InterruptedException {
      return child.waitFor();
    }

    @Override
    public int exitValue() {
      return child.exitValue();
    }

    @Override
    public void destroy() {
      ended.countDown();
      child.destroy();
    }

    @Override
    public Process destroyForcibly() {
      ended.countDown();
      child.destroyForcibly();
      return this;
    }
  }

  private static String next(InputStream input) throws IOException {
    var header = new ByteArrayOutputStream();
    while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
      int next = input.read();
      if (next == -1) {
        throw new EOFException("session ended before the next complete response header");
      }
      header.write(next);
    }
    String text = header.toString(StandardCharsets.US_ASCII);
    int length = Integer.parseInt(text.substring("Content-Length: ".length(), text.indexOf('\r')));
    byte[] body = input.readNBytes(length);
    if (body.length != length) {
      throw new EOFException(
          "session ended after " + body.length + " of " + length + " body bytes");
    }
    return new String(body, StandardCharsets.UTF_8);
  }

  private void copySite() throws IOException {
    WorkerListFixtures.world(site, "min = [0, 0, 0] max = [15, 15, 15]", "");
    Files.copy(FIXTURE.resolve("floor.ae"), site.resolve("bay/floor.ae"));
  }

  private void copyInputs() throws IOException {
    for (String folder : List.of("snapshots", "registry")) {
      copy(FIXTURE.resolve(".ae").resolve(folder), site.resolve(".ae-world").resolve(folder));
    }
  }

  private String initialize() {
    return WorkerListFixtures.initialize(site, "");
  }

  @Test
  void rejectsAMismatchedAssemblyBeforeOpeningTheJobLedger() throws Exception {
    installRouteSolverSite();
    var scene = Files.createDirectories(site.resolve(".ae-world/scene"));
    var scratch = Files.writeString(scene.resolve("scratch-0-0-0.tmp"), "partial");
    try (var session = new Session()) {
      session.send(initialize().replace("\"assembly\":\"bay\"", "\"assembly\":\"other\""));
      String refused = session.until("\"id\":1").getLast();
      assertTrue(refused.contains("\"code\":-32602"), refused);
      assertTrue(
          refused.contains("The selected world or assembly differs from the inspection."), refused);
      assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
      assertTrue(Files.notExists(site.resolve(".ae")));
      assertEquals("partial", Files.readString(scratch));
    }
  }

  @Test
  void aClientMayNameTheWorldByAPathBelowALink(@TempDir Path elsewhere) throws Exception {
    var fingerprints = WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.ORIGINAL);
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"fixture.earthworks\":\""
            + fingerprints.get("fixture.earthworks")
            + "\"},\"libraries\":{}}");
    installHeaders("\"fixture.earthworks\"");
    String source = "bank bank1 { width = 41 }\n";
    Files.writeString(site.resolve("bay/bank.ae"), source);
    Path link = Files.createSymbolicLink(elsewhere.resolve("link"), site.getParent());
    Path named = link.resolve(site.getFileName());
    try (var session = new Session()) {
      session.send(WorkerListFixtures.initialize(named, ""));
      String reply = session.until("\"id\":1").getLast();
      assertTrue(reply.contains("\"result\""), reply);
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send(open(named.resolve("bay/bank.ae"), 9, source));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      assertTrue(elements.contains("\"stale\":false"), elements);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bay/bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}");
      String begun = session.until("\"id\":3").getLast();
      assertTrue(begun.contains("\"position\":[41,17,39]"), begun);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}");
      String committed = session.until("\"id\":4").getLast();
      // The client knows its documents by the path it opened them with.
      assertTrue(committed.contains(named.resolve("bay/bank.ae").toUri().toString()), committed);
    }
  }

  @Test
  void refusesAClientOfAnotherFolderOrOfALinkToTheWorld(@TempDir Path elsewhere) throws Exception {
    copySite();
    WorkerListFixtures.world(elsewhere, "min = [0, 0, 0] max = [15, 15, 15]", "");
    Path link = Files.createSymbolicLink(elsewhere.resolve("link"), site);
    for (Path folder :
        List.of(elsewhere, elsewhere.resolve("missing"), site.resolve("bay"), link)) {
      try (var session = new Session()) {
        session.send(WorkerListFixtures.initialize(folder, ""));
        String refused = session.until("\"id\":1").getLast();
        assertTrue(refused.contains("\"message\":\"Invalid params\""), refused);
        assertTrue(Files.notExists(site.resolve(".ae-world/jobs")));
      }
    }
  }

  @Test
  void recoversWorldScratchBeforeReplyingToAnAcceptedInitialization() throws Exception {
    copySite();
    var scene = Files.createDirectories(site.resolve(".ae-world/scene"));
    var scratch = Files.writeString(scene.resolve("scratch-0-0-0.tmp"), "partial");
    try (var session = new Session()) {
      session.send(initialize());
      var reply = session.until("\"id\":1").getLast();
      assertTrue(reply.contains("\"result\""), reply);
      assertTrue(Files.notExists(scratch));
    }
  }

  @Test
  void undoRestoresTheSiteAfterOpeningAndDrawingIt() throws Exception {
    copy(FIXTURE, site);
    var preview = WorldConversion.preview(site, "bay");
    var converted = WorldConversion.convert(site, "bay", confirmation(preview));
    assertEquals(new JsonString("converted"), converted.members().get("status"));
    Path floor = site.resolve("bay/floor.ae");
    try (var session =
        new Session(site, List.of("serve", "--snapshot", "bda5", "--registry", "0fd2"))) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send(open(floor, 1, Files.readString(floor)));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      var match =
          java.util.regex.Pattern.compile("\"snapshot\":\"([0-9a-f]{64})\"").matcher(elements);
      assertTrue(match.find(), elements);
      String params =
          "\"compile\":\"" + match.group(1) + "\",\"region\":{\"min\":[0,0,0],\"max\":[15,15,15]}";
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/designCells\",\"params\":{"
              + params
              + "}}");
      String cells = session.until("\"id\":3").getLast();
      assertTrue(cells.contains("\"built\":true"), cells);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/scene/tiles\",\"params\":{"
              + params
              + ",\"assets\":null,\"detail\":0,\"layers\":[\"design\",\"world\"],\"registry\":null,\"snapshot\":\"bda553f\"}}");
      String tiles = session.until("\"id\":4").getLast();
      assertTrue(tiles.contains("\"built\":true"), tiles);
      assertTrue(tiles.contains("\"layer\":\"world\""), tiles);
    }
    assertTrue(Files.isDirectory(site.resolve(".ae-world/jobs")));
    var undo = WorldConversion.undoPreview(site);
    var restored = WorldConversion.undo(site, confirmation(undo));
    assertEquals(new JsonString("restored"), restored.members().get("status"), undo.toString());
    assertFalse(Files.exists(site.resolve(".ae-world")));
    try (var paths = Files.walk(FIXTURE)) {
      for (Path path : paths.filter(Files::isRegularFile).toList()) {
        assertEquals(
            -1, Files.mismatch(path, site.resolve(FIXTURE.relativize(path))), path.toString());
      }
    }
  }

  private static String confirmation(JsonObject preview) {
    return ((JsonString) preview.members().get("fingerprint")).value();
  }

  @Test
  void sceneRequestsUseTheRetainedDesignAndItsFreshness() throws Exception {
    copySite();
    copyInputs();
    Path inputs = Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles", "inputs");
    Files.copy(inputs.resolve("assets.zip"), site.resolve("assets.zip"));
    Path snapshots = Files.createDirectories(site.resolve(".ae-world/snapshots"));
    String snapshot = "17308509efb0907bd041c240b45fe42b080eff358c71dda3c7b924229d89d54c.json";
    Files.copy(inputs.resolve("snapshots").resolve(snapshot), snapshots.resolve(snapshot));
    Path floor = site.resolve("bay/floor.ae");
    try (var session =
        new Session(site, List.of("serve", "--snapshot", "bda5", "--registry", "0fd2"))) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send(open(floor, 5, Files.readString(floor)));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      var match =
          java.util.regex.Pattern.compile("\\\"snapshot\\\":\\\"([0-9a-f]{64})\\\"")
              .matcher(elements);
      assertTrue(match.find(), elements);
      String identity = match.group(1);
      String region = "{\"min\":[0,0,0],\"max\":[63,15,63]}";
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":"
              + region
              + "}}");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
              + floor.toUri()
              + "\",\"version\":6},\"contentChanges\":[{\"text\":\"invalid {\"}]}}");
      String cells = session.until("\"id\":3").getLast();
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/scene/tiles\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":"
              + region
              + ",\"assets\":\"assets.zip\",\"detail\":0,\"layers\":[\"design\",\"world\"],\"registry\":null,\"snapshot\":\"1730850\"}}");
      String tiles = session.until("\"id\":4").getLast();

      assertTrue(cells.contains("\"stale\":false"), cells);
      assertTrue(cells.contains("\"versions\":{\"bay/floor.ae\":5}"), cells);
      assertTrue(cells.contains(".ae-world/scene/cells/"), cells);
      var path = java.util.regex.Pattern.compile("\\\"path\\\":\\\"([^\\\"]+)\\\"").matcher(cells);
      assertTrue(path.find(), cells);
      assertTrue(Files.size(site.resolve(path.group(1))) > 0);
      assertTrue(tiles.contains("\"layer\":\"design\""), tiles);
      assertTrue(tiles.contains("\"layer\":\"world\""), tiles);
      assertTrue(tiles.contains("\"versions\":{\"bay/floor.ae\":5}"), tiles);

      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":"
              + region
              + "}}");
      String stale = session.until("\"id\":5").getLast();
      assertTrue(stale.contains("\"stale\":true"), stale);
      assertTrue(stale.contains("\"versions\":{\"bay/floor.ae\":5}"), stale);
      children("compile").forEach(ProcessHandle::destroyForcibly);
      session.until("ae/compile/stopped");
      Files.delete(site.resolve(path.group(1)));
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":"
              + region
              + "}}");
      String restored = session.until("\"id\":6").getLast();
      assertTrue(restored.contains("\"stale\":true"), restored);
      assertTrue(restored.contains("\"versions\":{\"bay/floor.ae\":5}"), restored);
      assertTrue(restored.contains("\"path\":\"" + path.group(1) + "\""), restored);
      assertTrue(restored.contains("\"built\":true"), restored);
    }
  }

  @Test
  void sceneRefusalsAndWorldOnlyTilesDoNotRequireALoweredDesign() throws Exception {
    copySite();
    Path inputs = Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles", "inputs");
    Files.copy(inputs.resolve("assets.zip"), site.resolve("assets.zip"));
    Path snapshots = Files.createDirectories(site.resolve(".ae-world/snapshots"));
    String snapshot = "17308509efb0907bd041c240b45fe42b080eff358c71dda3c7b924229d89d54c.json";
    Files.copy(inputs.resolve("snapshots").resolve(snapshot), snapshots.resolve(snapshot));
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      var match =
          java.util.regex.Pattern.compile("\\\"snapshot\\\":\\\"([0-9a-f]{64})\\\"")
              .matcher(elements);
      assertTrue(match.find(), elements);
      String identity = match.group(1);
      String region = "{\"min\":[0,0,0],\"max\":[63,15,63]}";
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":"
              + region
              + "}}");
      String refused = session.until("\"id\":3").getLast();
      assertTrue(refused.contains("\"cause\":\"no_design\""), refused);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":{\"min\":[1,0,0],\"max\":[0,0,0]}}}");
      String regionRefusal = session.until("\"id\":4").getLast();
      assertTrue(regionRefusal.contains("\"cause\":\"region\""), regionRefusal);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/scene/tiles\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":"
              + region
              + ",\"assets\":\"missing.zip\",\"detail\":0,\"layers\":[\"design\"],\"registry\":null,\"snapshot\":\"ffffffff\"}}");
      String missingSnapshot = session.until("\"id\":6").getLast();
      assertTrue(missingSnapshot.contains("\"code\":\"AE8003\""), missingSnapshot);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ae/scene/tiles\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":"
              + region
              + ",\"assets\":\"missing.zip\",\"detail\":0,\"layers\":[\"design\"],\"registry\":null,\"snapshot\":\"1730850\"}}");
      String missingAssets = session.until("\"id\":7").getLast();
      assertTrue(missingAssets.contains("\"code\":\"AE7003\""), missingAssets);
      assertTrue(Files.notExists(site.resolve(".ae-world/scene")));

      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/scene/tiles\",\"params\":{\"compile\":null,\"region\":"
              + region
              + ",\"assets\":\"assets.zip\",\"detail\":0,\"layers\":[\"world\"],\"registry\":null,\"snapshot\":\"1730850\"}}");
      String world = session.until("\"id\":5").getLast();
      assertTrue(world.contains("\"layer\":\"world\""), world);
      assertTrue(world.contains("\"compile\":null"), world);
    }
  }

  @Test
  void plainLspDoesNotAnswerSceneMethodsOrWriteSceneFiles() throws Exception {
    copySite();
    try (var session = new Session(site, List.of("lsp"))) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/scene/designCells\",\"params\":{}}");
      String cells = session.until("\"id\":2").getLast();
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/tiles\",\"params\":{}}");
      String tiles = session.until("\"id\":3").getLast();
      assertTrue(cells.contains("\"code\":-32601"), cells);
      assertTrue(tiles.contains("\"code\":-32601"), tiles);
      assertTrue(Files.notExists(site.resolve(".ae-world/scene")));
    }
  }

  @Test
  void packagedServeComparesSavedEvidenceBeforeCompilation() throws Exception {
    Files.copy(FIXTURE.resolve("site.ae"), site.resolve("site.ae"));
    Path fixtures = FIXTURE.getParent().getParent();
    String snapshot = "4dcfc7f221a6a211d44f38f3754c7da0b689da23c63d9f44f2a391ffe39cf3c0";
    Path snapshots = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.copy(
        fixtures.resolve("index/snapshots").resolve(snapshot + ".json"),
        snapshots.resolve(snapshot + ".json"));
    copy(fixtures.resolve("receipt/live-rolled-back-left/receipts"), site.resolve("receipts"));
    convertSavedReceipts();
    String reversal =
        "{\"receipt_id\":\"r-000000000002\",\"request\":\"sha256:b7d1fbc66dcc0fc9dd00b4800ed4a961e8704f233abc5341dad73f0d44f4ef1c\",\"rolls_back\":\"r-000000000001\"}";
    String request =
        """
        {"jsonrpc":"2.0","id":%d,"method":"ae/receipts/compareRollback","params":{"plan_id":"p-0d8de32b011a9134","server":"live","snapshot":"%s","receipts":[%s]}}
        """;
    var before = siteContents();
    Process front = startServeProcess(ProcessBuilder.Redirect.INHERIT);
    try (var session = new Session(front)) {
      session.send(initialize());
      session.until("\"id\":1,");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/receipts/compareRollback\"}");
      assertEquals(
          "{\"error\":{\"code\":-32602,\"message\":\"Invalid params\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
          session.until("\"id\":2,").getLast());
      session.send(request.formatted(3, snapshot, reversal));
      assertEquals(
          """
          {"id":3,"jsonrpc":"2.0","result":{"compared":2,"different":1,"dimension":"minecraft:overworld","examples":[[0,0,0]],"left":1,"outcome":"compared","plan_id":"p-0d8de32b011a9134","receipts":[%s],"server":"live","snapshot":"%s","tick":1728103}}
          """
              .formatted(reversal, snapshot)
              .strip(),
          session.until("\"id\":3,").getLast());
      String missing = "0".repeat(64);
      session.send(request.formatted(4, missing, reversal));
      assertEquals(
          """
          {"id":4,"jsonrpc":"2.0","result":{"outcome":"unavailable","plan_id":"p-0d8de32b011a9134","reason":"snapshot","receipts":[%s],"server":"live","snapshot":"%s"}}
          """
              .formatted(reversal, missing)
              .strip(),
          session.until("\"id\":4,").getLast());
      session.send("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"shutdown\"}");
      session.until("\"id\":5,");
    }
    assertEquals(before, siteContents());
  }

  /// Preserve the original receipts byte for byte through the same conversion a client runs.
  private void convertSavedReceipts() {
    var output = new ByteArrayOutputStream();
    var stream = new PrintStream(output, true, StandardCharsets.UTF_8);
    var command = List.of("world", "convert", "--assembly", "bay");
    var preview = new ArrayList<>(command);
    preview.addAll(List.of("--preview", "--json"));
    assertEquals(0, Ae.run(preview, site, stream, stream), output::toString);
    String text = output.toString(StandardCharsets.UTF_8);
    assertTrue(text.endsWith("\n"), text);
    var result =
        (JsonObject)
            ((ReadResult.Accepted)
                    CanonicalJson.read(
                        text.substring(0, text.length() - 1).getBytes(StandardCharsets.UTF_8)))
                .value();
    String fingerprint = ((JsonString) result.members().get("fingerprint")).value();
    var confirm = new ArrayList<>(command);
    confirm.addAll(List.of("--confirm", fingerprint));
    output.reset();
    assertEquals(0, Ae.run(confirm, site, stream, stream), output::toString);
  }

  @Test
  void plainLspDoesNotDispatchRollbackComparison() throws Exception {
    copySite();
    try (var session = new Session(site, List.of("lsp"))) {
      session.send(initialize());
      session.until("\"id\":1,");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/receipts/compareRollback\",\"params\":{}}");
      assertEquals(
          "{\"error\":{\"code\":-32601,\"message\":\"Method not found\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
          session.until("\"id\":2,").getLast());
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}");
      session.until("\"id\":3,");
    }
  }

  @Test
  void replacementRestoresTheComposedConflictAfterSourcesChange() throws Exception {
    copySite();
    copyInputs();
    Files.writeString(
        site.resolve("bay/other.ae"),
        "cells other { box = { min = [0, 0, 0] max = [0, 0, 0] } block = \"minecraft:dirt\" }\n");
    try (var session =
        new Session(site, List.of("serve", "--snapshot", "bda5", "--registry", "0fd2"))) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      var match =
          java.util.regex.Pattern.compile("\\\"snapshot\\\":\\\"([0-9a-f]{64})\\\"")
              .matcher(elements);
      assertTrue(match.find(), elements);
      String identity = match.group(1);

      session.send(open(site.resolve("bay/floor.ae"), 1, "invalid {"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/elements\"}");
      String stale = session.until("\"id\":4").getLast();
      assertTrue(stale.contains("\"stale\":true"), stale);
      assertTrue(stale.contains(identity), stale);
      Files.delete(site.resolve("bay/other.ae"));
      Files.writeString(
          site.resolve("bay/floor.ae"),
          "cells floor { box = { min = [1, 0, 0] max = [1, 0, 0] } block = \"minecraft:stone\" }\n");
      List<ProcessHandle> original = children("compile");
      assertEquals(1, original.size(), original.toString());
      original.forEach(ProcessHandle::destroyForcibly);
      session.until("ae/compile/stopped");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + identity
              + "\",\"region\":{\"min\":[0,0,0],\"max\":[0,0,0]}}}");
      String cells = session.until("\"id\":3").getLast();
      var path = java.util.regex.Pattern.compile("\\\"path\\\":\\\"([^\\\"]+)\\\"").matcher(cells);
      assertTrue(path.find(), cells);
      assertTrue(cells.contains(identity), cells);
      assertTrue(children("compile").stream().noneMatch(original::contains));
      assertEquals(
          "{\"region\":{\"max\":[0,0,0],\"min\":[0,0,0]},\"runs\":[{\"elements\":[\"bay.floor\",\"bay.other\"],\"length\":1,\"role\":\"conflict\",\"x\":0,\"y\":0,\"z\":0}]}",
          Files.readString(site.resolve(path.group(1))));
    }
  }

  @Test
  void sceneCellsContainTheComposedConflict() throws Exception {
    copySite();
    copyInputs();
    Files.writeString(
        site.resolve("bay/other.ae"),
        "cells other { box = { min = [0, 0, 0] max = [0, 0, 0] } block = \"minecraft:dirt\" }\n");
    try (var session =
        new Session(site, List.of("serve", "--snapshot", "bda5", "--registry", "0fd2"))) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      var match =
          java.util.regex.Pattern.compile("\\\"snapshot\\\":\\\"([0-9a-f]{64})\\\"")
              .matcher(elements);
      assertTrue(match.find(), elements);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + match.group(1)
              + "\",\"region\":{\"min\":[0,0,0],\"max\":[15,15,15]}}}");
      String cells = session.until("\"id\":3").getLast();
      var path = java.util.regex.Pattern.compile("\\\"path\\\":\\\"([^\\\"]+)\\\"").matcher(cells);
      assertTrue(path.find(), cells);
      String output = Files.readString(site.resolve(path.group(1)));
      assertTrue(output.contains("\"role\":\"conflict\""), output);
      assertTrue(output.contains("\"bay.floor\""), output);
      assertTrue(output.contains("\"bay.other\""), output);
    }
  }

  @Test
  void sceneCellsAcceptAnEmptyLoweredDesign() throws Exception {
    copySite();
    copyInputs();
    Files.delete(site.resolve("bay/floor.ae"));
    try (var session =
        new Session(site, List.of("serve", "--snapshot", "bda5", "--registry", "0fd2"))) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      var match =
          java.util.regex.Pattern.compile("\\\"snapshot\\\":\\\"([0-9a-f]{64})\\\"")
              .matcher(elements);
      assertTrue(match.find(), elements);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/scene/designCells\",\"params\":{\"compile\":\""
              + match.group(1)
              + "\",\"region\":{\"min\":[0,0,0],\"max\":[15,15,15]}}}");
      String cells = session.until("\"id\":3").getLast();
      assertTrue(cells.contains("\"runs\":0"), cells);
      assertTrue(cells.contains("\"stale\":false"), cells);
    }
  }

  @Test
  void theSessionCompilesInAProcessOfItsOwnAndListsNoToolInAnother() throws Exception {
    copySite();
    try (var session = new Session()) {
      session.send(initialize());
      String answer = session.until("\"id\":1").getLast();
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":2").getLast();
      assertEquals(List.of(), children("worker"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/list\"}");
      String tools = session.until("\"id\":3").getLast();
      List<ProcessHandle> worker = children("worker");
      assertEquals(1, worker.size());
      session.send("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/job/list\"}");
      String jobs = session.until("\"id\":5").getLast();
      assertEquals(worker, children("worker"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"shutdown\"}");
      session.until("\"id\":4");

      assertTrue(
          answer.contains(
              "\"serve\":{\"namespaces\":[\"job\",\"scene\",\"tool\",\"workspace\"],\"protocol\":1}"),
          answer);
      assertTrue(elements.contains("\"stale\":false"), elements);
      assertEquals("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[]}}", tools);
      assertEquals("{\"id\":5,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[]}}", jobs);
      assertEquals(2, children("compile", "worker").size());
    }
  }

  @Test
  void realWorkerRunsToolSessionsAndReturnsCanonicalEdits() throws Exception {
    var fingerprints = WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.ORIGINAL);
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"fixture.earthworks\":\""
            + fingerprints.get("fixture.earthworks")
            + "\"},\"libraries\":{}}");
    String source = "bank bank1 { width = 41 }\n";
    String disk = "bank disk { width = 9 }\n";
    installHeaders("\"fixture.earthworks\"");
    Files.writeString(site.resolve("bay/bank.ae"), disk);
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send(open(site.resolve("bay/bank.ae"), 9, source));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      assertTrue(session.until("\"id\":2").getLast().contains("\"stale\":false"));
      Map<String, String> before = siteContents();
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bay/bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}");
      String opened = session.until("\"id\":3").getLast();
      assertTrue(opened.contains("\"position\":[41,17,39]"), opened);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"ae/tool/remove\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":1}}");
      String invalid = session.until("\"id\":9").getLast();
      assertTrue(invalid.contains("\"message\":\"Invalid params\""), invalid);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[370,88,610]}}");
      assertTrue(session.until("ae/tool/preview").getLast().contains("\"position\":[250,17,500]"));
      long started = System.nanoTime();
      for (int index = 0; index < 100; index++) {
        session.send(
            "{\"jsonrpc\":\"2.0\",\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":["
                + index
                + ",17,0]}}");
        session.until("ae/tool/preview");
      }
      long elapsed = System.nanoTime() - started;
      System.out.printf(
          java.util.Locale.ROOT,
          "packaged drag: 100 sequential moves, %.3f ms%n",
          elapsed / 1_000_000.0);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/tool/insert\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":1,\"position\":[490,31,740]}}");
      assertTrue(session.until("\"id\":4").getLast().contains("\"position\":[500,31,750]"));
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/tool/remove\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0}}");
      assertTrue(session.until("\"id\":5").getLast().contains("\"position\":[501,31,750]"));
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}");
      String committed = session.until("\"id\":6").getLast();
      assertTrue(committed.contains("width = 501"), committed);
      assertTrue(committed.contains("\"version\":9"), committed);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"path\":\"bay/bank.ae\",\"kind\":\"bank\",\"name\":\"bank2\"}}");
      assertTrue(session.until("\"id\":7").getLast().contains("\"session\":\"2\""));
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"ae/tool/cancel\",\"params\":{\"session\":\"2\"}}");
      assertTrue(session.until("\"id\":8").getLast().contains("\"result\":null"));
      assertEquals(before, siteContents(), "tool sessions must not write workspace files");
    }
    assertEquals(disk, Files.readString(site.resolve("bay/bank.ae")));
  }

  @Test
  void firstSettingCreatesAnAssemblyDesignAndIgnoresTheRootNamesake() throws Exception {
    WorkerListFixtures.world(site, "min = [0,0,0] max = [15,15,15]", "\"fixture.transport\"");
    WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.FALLBACK_ORIGINAL);
    Files.writeString(site.resolve("settings.ae"), "outside");
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send(
          """
          {"jsonrpc":"2.0","id":2,"method":"ae/workspace/print","params":{
            "target":{"group":"transport_settings"},"member":"limit","value":4}}
          """
              .strip());
      var reply = session.until("\"id\":2").getLast();
      assertTrue(reply.contains("\"kind\":\"create\""), reply);
      assertTrue(reply.contains("/bay/settings.ae"), reply);
      assertFalse(Files.exists(site.resolve("bay/settings.ae")));
      assertEquals("outside", Files.readString(site.resolve("settings.ae")));
    }
  }

  @Test
  void aScratchGestureUsesTheOrdinaryPreviewAndCommitWithoutWriting() throws Exception {
    WorkerGestureFixture.installWorld(site, WorkerGestureFixture.PLACEMENT);
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      assertTrue(session.until("\"id\":2").getLast().contains("\"stale\":false"));
      Map<String, String> before = siteContents();

      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/list\"}");
      String listed = session.until("\"id\":3").getLast();
      assertTrue(listed.contains("\"gesture\":{\"type\":\"box\"}"), listed);
      assertTrue(
          listed.contains(
              "\"gesture\":{\"closed\":true,\"max\":3,\"min\":3,\"type\":\"sequence\"}"),
          listed);
      for (String header : List.of("world.ae", "bay/assembly.ae")) {
        session.send(
            """
            {"jsonrpc":"2.0","id":9,"method":"ae/tool/scratch","params":{
              "component":"fixture.placement","tool":"box","path":"%s","kind":"route","name":"new_item"}}
            """
                .formatted(header)
                .strip());
        var reply = session.until("\"id\":9").getLast();
        assertTrue(reply.contains("\"error\""), reply);
      }
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.placement\",\"tool\":\"box\",\"path\":\"bay/route.ae\",\"kind\":\"route\",\"name\":\"new_item\"}}");
      String opened = session.until("\"id\":4").getLast();
      assertTrue(opened.contains("\"session\":\"1\""), opened);

      String gesture =
          """
          {"jsonrpc":"2.0","id":5,"method":"ae/tool/gesture","params":{"session":"1","gesture":{"type":"box","first":[4,3,2],"second":[-1,0,1]}}}
          """
              .strip();
      Path route = site.resolve("bay/route.ae");
      session.send(open(route, 1, "route edited {}\n"));
      session.send(gesture.replace("\"id\":5", "\"id\":7"));
      String refused = session.until("\"id\":7").getLast();
      assertTrue(refused.contains("\"message\":\"Content modified\""), refused);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didClose\",\"params\":{\"textDocument\":{\"uri\":\""
              + route.toUri()
              + "\"}}}");

      session.send(gesture);
      List<String> replies = session.until("\"id\":5");
      JsonObject preview = jobResult(replies.getLast());
      assertEquals(new JsonString("1"), preview.members().get("session"));
      assertTrue(replies.getLast().contains("shape = [[4, 3, 2], [-1, 0, 1]]"), replies.toString());
      assertTrue(
          replies.stream().noneMatch(line -> line.contains("ae/tool/preview")), replies.toString());
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}");
      assertEquals(
          preview.members().get("edit"),
          jobResult(session.until("\"id\":6").getLast()).members().get("edit"));
      assertEquals(before, siteContents());
    }
  }

  @Test
  void aToolReadsAPickedRoadAndItsRefusalTextReachesTheClient() throws Exception {
    WorkerGestureFixture.installWorld(site, WorkerGestureFixture.PICKED);
    WorkerGestureFixture.lockWorldLibrary(site, WorkerGestureFixture.PICKED_LIBRARY);
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      assertTrue(session.until("\"id\":2").getLast().contains("\"stale\":false"));
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/scratch\",\"params\":{\"component\":\"fixture.picked\",\"tool\":\"elements\",\"path\":\"bay/route.ae\",\"kind\":\"road\",\"name\":\"drawing\"}}");
      String opened = session.until("\"id\":3").getLast();
      assertTrue(opened.contains("\"session\":\"1\""), opened);

      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/tool/pick\",\"params\":{\"session\":\"1\",\"pick\":\"targets\",\"elements\":[\"bay.b\"]}}");
      String picked = session.until("\"id\":4").getLast();
      assertTrue(picked.contains("\"lines\":[{\"cells\":[[0,1,6],[1,1,6],[2,1,6]]"), picked);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/tool/pick\",\"params\":{\"session\":\"1\",\"pick\":\"targets\",\"elements\":[\"bay.own\"]}}");
      String refused = session.until("\"id\":5").getLast();
      assertTrue(
          refused.contains(
              "\"data\":{\"pick\":\"targets\",\"text\":\"This bridge has a path of its own. Remove the path to put it on a road.\"}"),
          refused);
    }
  }

  @Test
  void realWorkerExitsOnAsynchronousJobDirectoryFailure() throws Exception {
    installRouteSolverSite();
    Path error = site.resolve("worker-stderr");
    Process front = startServeProcess(ProcessBuilder.Redirect.to(error.toFile()));
    try (var session = new Session(front)) {
      bindRouteSolver(session);
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/job/list\"}");
      session.until("\"id\":3");
      ProcessHandle first = onlyChild(front, "worker");
      Files.move(site.resolve(".ae-world/jobs"), site.resolve(".ae-world/jobs-saved"));
      Files.writeString(site.resolve(".ae-world/jobs"), "not a directory");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"bay/track.ae\",\"start\":{\"line\":0,\"character\":0}}}}");
      String stopped = session.until("ae/worker/stopped").getLast();
      // The front can reap the broken worker before its stderr is flushed. The stop notice
      // and the next worker's successful list are the observable guarantees.
      assertTrue(
          stopped.contains("\"reason\":\"exited\""), stopped + "\n" + Files.readString(error));
      first.onExit().get(CHILD_EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      Files.delete(site.resolve(".ae-world/jobs"));
      Files.move(site.resolve(".ae-world/jobs-saved"), site.resolve(".ae-world/jobs"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/job/list\"}");
      assertTrue(session.until("\"id\":5").getLast().contains("\"route\""));
      assertFalse(onlyChild(front, "worker").equals(first));
    }
  }

  @Test
  void realWorkerReturnsCompletedJobAfterUnexpectedReplacement() throws Exception {
    installRouteSolverSite();
    Files.writeString(site.resolve("solve-done"), "done");
    Path error = site.resolve("worker-stderr");
    Process front = startServeProcess(ProcessBuilder.Redirect.to(error.toFile()));
    try (var session = new Session(front)) {
      bindRouteSolver(session);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\",\"target\":{\"path\":\"bay/track.ae\",\"start\":{\"line\":0,\"character\":0}}}}");
      var started = jobResult(session.until("\"id\":3").getLast());
      String job = ((JsonString) started.members().get("job")).value();
      Path directory = site.resolve(".ae-world/jobs/" + job);

      JsonObject original = readJobResult(session, 4, job);
      assertEquals(new JsonString("done"), original.members().get("outcome"));
      SolveCommandTest.assertWorldOffer(site, original);
      assertTrue(original.members().get("edit") instanceof JsonObject, original.toString());
      assertFalse(original.members().containsKey("refused"), original.toString());
      assertEquals(
          new JsonArray(
              List.of(
                  new JsonString(".ae-world/jobs/" + job + "/bindings.json"),
                  new JsonString(".ae-world/jobs/" + job + "/evidence.json"),
                  new JsonString(".ae-world/jobs/" + job + "/solution"))),
          original.members().get("files"));
      assertEquals(
          "solver stdout\nsolver stderr\n", Files.readString(directory.resolve("worker.log")));

      ProcessHandle first = onlyChild(front, "worker");
      killChild(first);
      String stopped = session.until("ae/worker/stopped").getLast();
      assertTrue(stopped.contains("\"reason\":\"exited\""), stopped);
      assertTrue(Files.exists(directory.resolve("solution")));
      assertEquals(original, readJobResult(session, 5, job));
      assertFalse(onlyChild(front, "worker").equals(first));

      assertJobRefusalSurvivesChildReplacement(session, front, job);

      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
              + site.resolve("bay/track.ae").toUri()
              + "\",\"version\":2},\"contentChanges\":[{\"text\":\"transport track {}\\n\"}]}}");
      String cleared = session.until("textDocument/publishDiagnostics").getLast();
      assertTrue(cleared.contains("track.ae"), cleared);
      assertTrue(cleared.contains("\"diagnostics\":[]"), cleared);
      var accepted = readJobResult(session, 10, job);
      assertTrue(accepted.members().get("edit") instanceof JsonObject, accepted.toString());
      assertFalse(accepted.members().containsKey("refused"), accepted.toString());
      String discarded = jobRequest(session, 6, "ae/job/discard", job);
      assertTrue(discarded.contains("\"result\":null"), discarded);
      assertTrue(Files.notExists(directory));
    }
    // The solver's output belongs to the job log, even if its worker had to be replaced.
    var diagnostic = Files.readString(error);
    assertFalse(
        diagnostic.contains("solver stdout") || diagnostic.contains("solver stderr"), diagnostic);
  }

  private void installRouteSolverSite() throws Exception {
    TransportJobSite.installWorld(site, WorkerListFixtures.Variant.SOLVE, "transport track {}\n");
  }

  private void installHeaders(String uses) throws IOException {
    WorkerListFixtures.world(site, "min = [0, 0, 0] max = [15, 15, 15]", uses);
  }

  private void bindRouteSolver(Session session) throws Exception {
    session.send(initialize());
    session.until("\"id\":1");
    session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
    session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
    String elements = session.until("\"id\":2").getLast();
    assertTrue(elements.contains("\"stale\":false"), elements);
  }

  private void assertJobRefusalSurvivesChildReplacement(Session session, Process front, String job)
      throws Exception {
    session.send(open(site.resolve("bay/track.ae"), DOCUMENT_VERSION, "this is not a design {"));
    String diagnostics = session.until("textDocument/publishDiagnostics").getLast();
    assertTrue(diagnostics.contains("track.ae"), diagnostics);
    assertTrue(diagnostics.contains("AE1001"), diagnostics);
    var refused = readJobResult(session, 7, job);
    assertEquals(JsonNull.NULL, refused.members().get("edit"));
    assertEquals(
        new JsonString("syntax"),
        ((JsonObject) refused.members().get("refused")).members().get("reason"));

    ProcessHandle oldCompile = onlyChild(front, "compile");
    killChild(oldCompile);
    session.until("ae/compile/stopped");
    killChild(onlyChild(front, "worker"));
    session.until("ae/worker/stopped");
    // The front must retain the refusal both before and after restarting its compile child.
    assertEquals(refused, readJobResult(session, 8, job));
    session.send("{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"ae/elements\"}");
    session.until("\"id\":9");
    assertFalse(onlyChild(front, "compile").equals(oldCompile));
    assertEquals(refused, readJobResult(session, 11, job));
  }

  private static void killChild(ProcessHandle child) throws Exception {
    assertTrue(child.destroyForcibly(), () -> "failed to stop child " + child.pid());
    child.onExit().get(CHILD_EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
  }

  private static JsonObject readJobResult(Session session, int id, String job) throws Exception {
    return jobResult(jobRequest(session, id, "ae/job/result", job));
  }

  private static String jobRequest(Session session, int id, String method, String job)
      throws Exception {
    session.send(
        "{\"jsonrpc\":\"2.0\",\"id\":%s,\"method\":\"%s\",\"params\":{\"job\":\"%s\"}}"
            .formatted(id, method, job));
    return session.until("\"id\":" + id + ",").getLast();
  }

  /// Reads one job response for structural comparisons across worker processes.
  private static JsonObject jobResult(String response) {
    var accepted =
        assertInstanceOf(
            ReadResult.Accepted.class,
            CanonicalJson.readValue(response.getBytes(StandardCharsets.UTF_8)),
            response);
    var message = assertInstanceOf(JsonObject.class, accepted.value(), response);
    return assertInstanceOf(JsonObject.class, message.members().get("result"), response);
  }

  /// Fingerprints every site file so tool tests detect any workspace write. A session's ledger is
  /// recorded by its length, because Windows refuses to read it while the session holds its lock.
  private Map<String, String> siteContents() throws IOException {
    var contents = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (Path path : paths.filter(Files::isRegularFile).toList()) {
        boolean ledger =
            path.getParent().endsWith("jobs") && path.getFileName().toString().startsWith("serve-");
        contents.put(
            site.relativize(path).toString(),
            ledger ? Files.size(path) + " bytes" : Fingerprint.of(Files.readAllBytes(path)).text());
      }
    }
    return contents;
  }

  @Test
  void realWorkerRefusesChangedClosedAndOpenTextBeforeCommit() throws Exception {
    var fingerprints = WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.ORIGINAL);
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"fixture.earthworks\":\""
            + fingerprints.get("fixture.earthworks")
            + "\"},\"libraries\":{}}");
    String source = "bank bank1 { width = 41 }\n";
    installHeaders("\"fixture.earthworks\"");
    Path design = site.resolve("bay/bank.ae");
    Files.writeString(design, source);
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      session.until("\"id\":2");
      String begin =
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bay/bank.ae\",\"start\":{\"line\":0,\"character\":0}}}}";
      session.send(begin);
      String first = session.until("\"id\":3").getLast();
      assertTrue(first.contains("\"session\":\"1\""), first);
      Files.writeString(design, "changed");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"1\"}}");
      String closed = session.until("\"id\":4").getLast();
      assertTrue(closed.contains("\"message\":\"Content modified\""), closed);
      Files.writeString(design, source);
      session.send(open(design, 1, source));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/elements\"}");
      session.until("\"id\":5");
      session.send(begin.replace("\"id\":3", "\"id\":6"));
      String second = session.until("\"id\":6").getLast();
      assertTrue(second.contains("\"session\":\"2\""), second);
      assertTrue(second.contains("\"position\":[41,17,39]"), second);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didChange\",\"params\":{\"textDocument\":{\"uri\":\""
              + design.toUri()
              + "\",\"version\":2},\"contentChanges\":[{\"text\":\"bank bank1 { width = 42 }\\n\"}]}}");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"2\"}}");
      String opened = session.until("\"id\":7").getLast();
      assertTrue(opened.contains("\"message\":\"Content modified\""), opened);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"ae/tool/commit\",\"params\":{\"session\":\"2\"}}");
      assertTrue(session.until("\"id\":8").getLast().contains("\"message\":\"Unknown session\""));
    }
  }

  @Test
  void realWorkerReportsFailuresAndKeepsSessionIdsAcrossReplacement() throws Exception {
    WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.ORIGINAL);
    installHeaders("\"fixture.earthworks\"");
    Files.writeString(site.resolve("bay/bad.ae"), "bank bad { width = 666 }\n");
    Files.writeString(site.resolve("bay/good.ae"), "bank good { width = 41 }\n");
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      session.until("\"id\":2");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bay/bad.ae\",\"start\":{\"line\":0,\"character\":0}}}}");
      List<String> failedBegin = session.until("ae/worker/stopped");
      assertTrue(
          failedBegin.toString().contains("\"message\":\"Worker stopped\""),
          failedBegin.toString());
      assertTrue(
          failedBegin.getLast().contains("\"reason\":\"tool_failure\""), failedBegin.toString());
      assertTrue(failedBegin.getLast().contains("\"sessions\":[]"), failedBegin.toString());
      String goodBegin =
          "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.earthworks\",\"tool\":\"zeta\",\"target\":{\"path\":\"bay/good.ae\",\"start\":{\"line\":0,\"character\":0}}}}";
      session.send(goodBegin);
      String opened = session.until("\"id\":4").getLast();
      assertTrue(opened.contains("\"session\":\"1\""), opened);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"ae/tool/move\",\"params\":{\"session\":\"1\",\"handle\":\"height\",\"index\":0,\"position\":[750,17,0]}}");
      String stopped = session.until("ae/worker/stopped").getLast();
      assertTrue(stopped.contains("\"reason\":\"tool_failure\""), stopped);
      assertTrue(stopped.contains("\"sessions\":[\"1\"]"), stopped);
      session.send(goodBegin.replace("\"id\":4", "\"id\":5"));
      String reopened = session.until("\"id\":5").getLast();
      assertTrue(reopened.contains("\"session\":\"2\""), reopened);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/tool/cancel\",\"params\":{\"session\":\"2\"}}");
      session.until("\"id\":6");
    }
  }

  @Test
  void listsTheToolsAndSolversOfUsedComponentsInTheRealWorker() throws Exception {
    WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.ORIGINAL);
    installHeaders("\"fixture.transport\", \"fixture.infrastructure\", \"fixture.earthworks\"");
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      List<String> messages = session.until("\"id\":2");
      String elements = messages.getLast();
      assertTrue(elements.contains("\"stale\":false"), messages.toString());
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/list\"}");
      String tools = session.until("\"id\":3").getLast();
      assertEquals(
          "{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[{\"component\":\"fixture.earthworks\",\"handles\":[],\"kinds\":[\"slope\"],\"name\":\"alpha\",\"picks\":[],\"ranges\":[]},{\"component\":\"fixture.earthworks\",\"handles\":[{\"axes\":[\"x\",\"z\"],\"name\":\"height\",\"snap\":250}],\"kinds\":[\"bank\",\"slope\"],\"name\":\"zeta\",\"picks\":[],\"ranges\":[]},{\"component\":\"fixture.infrastructure\",\"handles\":[],\"kinds\":[\"support\"],\"name\":\"middle\",\"picks\":[],\"ranges\":[]},{\"component\":\"fixture.transport\",\"handles\":[],\"kinds\":[\"rail\"],\"name\":\"track\",\"picks\":[],\"ranges\":[]}]}}",
          tools);
      assertTrue(Files.exists(site.resolve("roads-registered")), "the unused component registered");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/job/list\"}");
      assertEquals(
          "{\"id\":4,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[{\"component\":\"fixture.earthworks\",\"kinds\":[\"slope\"],\"name\":\"grade\"},{\"component\":\"fixture.infrastructure\",\"kinds\":[\"support\"],\"name\":\"middle\"},{\"component\":\"fixture.transport\",\"kinds\":[\"rail\"],\"name\":\"route\"}]}}",
          session.until("\"id\":4").getLast());
    }
  }

  @Test
  void aChangedValidJarLoadsNoAuthoringPartInTheRealWorker() throws Exception {
    var mapping = WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.ORIGINAL);
    installHeaders("\"fixture.transport\"");
    Path error = site.resolve("worker-stderr");
    try (var session = new Session(startServeProcess(ProcessBuilder.Redirect.to(error.toFile())))) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      List<String> messages = session.until("\"id\":2");
      assertTrue(messages.getLast().contains("\"stale\":false"), messages.toString());
      Path components = site.resolve(".ae-world/components");
      Path changed = components.resolve(mapping.get("fixture.transport").substring(7) + ".jar");
      Path sibling = components.resolve(mapping.get("fixture.roads").substring(7) + ".jar");
      Files.copy(sibling, changed, StandardCopyOption.REPLACE_EXISTING);
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/list\"}");
      assertEquals(
          "{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[]}}",
          session.until("\"id\":3").getLast());
      assertTrue(Files.notExists(site.resolve("roads-registered")), "no sibling part registered");
    }
    var diagnostic = Files.readString(error);
    assertTrue(diagnostic.contains("AE8006 fingerprint_mismatch"), diagnostic);
  }

  @Test
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The test makes the jar unreadable with Unix file permissions.")
  void anUnreadableCapturedJarLeavesTheWorkerRunningWithNoRegistrations() throws Exception {
    var mapping = WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.SOLVE);
    installHeaders("\"fixture.transport\"");
    Files.writeString(site.resolve("bay/track.ae"), "transport track {}\n");
    assertTrue(WorkerSolve.capture(WorkerListFixtures.checkpoint(site)).isPresent());
    Path error = site.resolve("worker-stderr");
    Process front = startServeProcess(ProcessBuilder.Redirect.to(error.toFile()));
    try (var session = new Session(front)) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      assertTrue(session.until("\"id\":2").getLast().contains("\"stale\":false"));
      Path jar =
          site.resolve(".ae-world/components")
              .resolve(mapping.get("fixture.transport").substring(7) + ".jar");
      var permissions = Files.getPosixFilePermissions(jar);
      try {
        Files.setPosixFilePermissions(jar, Set.of());
        session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/list\"}");
        assertEquals(
            "{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[]}}",
            session.until("\"id\":3").getLast());
        session.send("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/job/list\"}");
        assertEquals(
            "{\"id\":4,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[]}}",
            session.until("\"id\":4").getLast());
        String target =
            "\"target\":{\"path\":\"bay/track.ae\",\"start\":{\"line\":0,\"character\":0}}";
        session.send(
            "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.transport\",\"tool\":\"track\","
                + target
                + "}}");
        assertTrue(session.until("\"id\":5").getLast().contains("\"message\":\"Unknown tool\""));
        session.send(
            "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/job/start\",\"params\":{\"component\":\"fixture.transport\",\"solver\":\"route\","
                + target
                + "}}");
        String response = session.until("\"id\":6").getLast();
        assertEquals(
            "{\"error\":{\"code\":-32602,\"data\":{\"solver\":\"route\"},\"message\":\"Unknown solver\"},\"id\":6,\"jsonrpc\":\"2.0\"}",
            response);
        assertTrue(front.isAlive());
        assertTrue(
            front
                .toHandle()
                .descendants()
                .filter(ProcessHandle::isAlive)
                .anyMatch(child ->
                    child.info().arguments().stream()
                        .flatMap(Arrays::stream)
                        .anyMatch("worker"::equals)));
        assertEquals("", Files.readString(site.resolve(".ae-world/jobs/serve-1")));
        assertTrue(Files.notExists(site.resolve("roads-registered")));
      } finally {
        Files.setPosixFilePermissions(jar, permissions);
      }
    }
    String diagnostic = Files.readString(error);
    assertTrue(diagnostic.contains("reading the jar failed: AccessDeniedException"), diagnostic);
  }

  @Test
  void changedIdleLoadRetiresWorkerAndStartsReplacement() throws Exception {
    var original = WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.ORIGINAL);
    installHeaders("\"fixture.transport\"");
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      List<String> bound = session.until("\"id\":2");
      assertTrue(bound.getLast().contains("\"stale\":false"), bound.toString());
      assertEquals(List.of(), children("worker"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/tool/list\"}");
      assertTrue(session.until("\"id\":3").getLast().contains("\"name\":\"track\""));
      ProcessHandle first = children("worker").getFirst();
      session.send("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/job/list\"}");
      session.until("\"id\":4");
      assertEquals(List.of(first), children("worker"));

      String watched =
          "{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\",\"params\":{\"changes\":[{\"uri\":\""
              + site.resolve("world.lock").toUri()
              + "\",\"type\":2}]}}";
      session.send(watched);
      session.send("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ae/elements\"}");
      List<String> sameBound = session.until("\"id\":7");
      assertTrue(sameBound.getLast().contains("\"stale\":false"), sameBound.toString());
      session.send("{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"ae/tool/list\"}");
      List<String> sameReplies = session.until("\"id\":8");
      assertTrue(sameReplies.getLast().contains("\"name\":\"track\""), sameReplies.toString());
      assertEquals(List.of(first), children("worker"));

      var changed = WorkerListFixtures.installWorld(site, WorkerListFixtures.Variant.CHANGED);
      assertEquals(original.get("fixture.earthworks"), changed.get("fixture.earthworks"));
      assertTrue(!original.get("fixture.transport").equals(changed.get("fixture.transport")));
      session.send(watched);
      session.send("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/elements\"}");
      List<String> changedBound = session.until("\"id\":5");
      assertTrue(changedBound.getLast().contains("\"stale\":false"), changedBound.toString());
      assertTrue(
          changedBound.stream().noneMatch(message -> message.contains("ae/worker/stopped")),
          changedBound.toString());
      first.onExit().get(10, TimeUnit.SECONDS);
      session.send("{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"ae/tool/list\"}");
      List<String> replies = session.until("\"id\":6");
      assertTrue(replies.getLast().contains("\"name\":\"replacement\""), replies.toString());
      assertTrue(
          replies.stream().noneMatch(message -> message.contains("ae/worker/stopped")),
          replies.toString());
      ProcessHandle replacement = children("worker").getFirst();
      assertTrue(!replacement.equals(first));
    }
  }

  /// A `didOpen` of a design of the site with its text.
  private static String open(Path file, int version, String text) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\""
        + file.toUri()
        + "\",\"languageId\":\"ae\",\"version\":"
        + version
        + ",\"text\":"
        + new String(CanonicalJson.write(new JsonString(text)), StandardCharsets.UTF_8)
        + "}}}";
  }

  @Test
  void aToolDoesNotBeginOnASiteWhoseKitHasAFinding() throws Exception {
    TransportJobSite.installWorld(
        site,
        WorkerListFixtures.Variant.GENERATION,
        """
        transport rail { width = 1 raw = "kits/rail.aekit" dependency = peer }
        transport peer { length = 4 }
        """);
    Path kit = Files.createDirectories(site.resolve("bay/data/kits")).resolve("rail.aekit");
    Files.writeString(kit, "kit plain {}\n");
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.until("unreadable_kit");

      session.send(inspectRail(2));
      String refused = session.until("\"id\":2").getLast();
      assertTrue(refused.contains("\"message\":\"Content modified\""), refused);

      // With the finding gone the same request reaches the tool. It fails there, since the worker
      // process is not told which file the tool's callback writes to.
      Files.writeString(kit, "kit plain { version = 1 roles = {} legend = {} }\n");
      session.send(changed(kit));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/elements\"}");
      String listed = session.until("\"id\":3").getLast();
      assertTrue(listed.contains("\"stale\":false"), listed);
      session.send(inspectRail(4));
      String reached = session.until("\"id\":4").getLast();
      assertTrue(reached.contains("\"reason\":\"tool_failure\""), reached);

      // A kit that breaks after a compile that bound it refuses the tool as well.
      Files.writeString(kit, "kit plain {}\n");
      session.send(changed(kit));
      session.until("unreadable_kit");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"ae/elements\"}");
      String stale = session.until("\"id\":5").getLast();
      assertTrue(stale.contains("\"stale\":true"), stale);
      session.send(inspectRail(6));
      String after = session.until("\"id\":6").getLast();
      assertTrue(after.contains("\"message\":\"Content modified\""), after);
    }
  }

  private static String inspectRail(int id) {
    return "{\"jsonrpc\":\"2.0\",\"id\":"
        + id
        + ",\"method\":\"ae/tool/begin\",\"params\":{\"component\":\"fixture.transport\",\"tool\":\"inspect\",\"target\":{\"path\":\"bay/track.ae\",\"start\":{\"line\":0,\"character\":0}}}}";
  }

  private static String changed(Path file) {
    return "{\"jsonrpc\":\"2.0\",\"method\":\"workspace/didChangeWatchedFiles\",\"params\":{\"changes\":[{\"uri\":\""
        + file.toUri()
        + "\",\"type\":2}]}}";
  }

  @Test
  void aCompileProcessThatEndsByItselfIsStartedAgainByTheNextRequestWithTheOpenBuffers()
      throws Exception {
    copySite();
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.send(
          open(site.resolve("bay/floor.ae"), 5, Files.readString(site.resolve("bay/floor.ae"))));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      session.until("\"id\":2");

      List<ProcessHandle> compile = children("compile");
      compile.forEach(ProcessHandle::destroyForcibly);
      String stopped = session.until("ae/compile/stopped").getLast();
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/elements\"}");
      String again = session.until("\"id\":3").getLast();

      assertTrue(stopped.contains("\"reason\":\"exited\""), stopped);
      assertTrue(stopped.contains("\"versions\":{\"bay/floor.ae\":5}"), stopped);
      // The new process compiles the buffer the ended one had accepted.
      assertTrue(again.contains("\"stale\":false"), again);
      assertTrue(again.contains("\"versions\":{\"bay/floor.ae\":5}"), again);
      assertTrue(children("compile").stream().noneMatch(compile::contains));
    }
  }

  /// An open kit that no file can be read at is one that is not saved yet, so compiles go on.
  @Test
  void aCompileGoesOnWithOpenKitsAtPathsThatHoldNoFile() throws Exception {
    copySite();
    Path kits = Files.createDirectories(site.resolve("bay/data/kits"));
    Files.writeString(
        kits.resolve("wall.aekit"), "kit wall { version = 1 roles = {} legend = {} }");
    Path below = Files.createDirectories(kits.resolve("sub"));
    Path moved = Files.writeString(below.resolve("a.aekit"), "section deck {}\n");
    List<Path> unsaved =
        List.of(
            kits.resolve("wall.aekit").resolve("y.aekit"),
            kits.resolve("n".repeat(300) + ".aekit"),
            moved);
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      for (Path kit : unsaved) session.send(open(kit, 1, "section deck {}\n"));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      var read = new ArrayList<>(session.until("\"id\":2"));

      // The folder of an open kit gives way to a file of its name.
      Files.delete(moved);
      Files.delete(below);
      Files.writeString(below, "");
      session.send(changed(below));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"ae/elements\"}");
      read.addAll(session.until("\"id\":3"));
      String listed = read.getLast();

      assertTrue(listed.contains("\"stale\":false"), listed);
      assertTrue(listed.contains("\"bay/data/kits/sub/a.aekit\":1"), listed);
      assertTrue(
          read.stream().noneMatch(frame -> frame.contains("ae/compile/stopped")), () -> "" + read);
      for (Path kit : unsaved) {
        String uri = "\"uri\":\"" + kit.toUri() + "\"";
        assertTrue(read.stream().anyMatch(frame -> frame.contains(uri)), () -> uri + " in " + read);
      }
    }
  }

  /// Copies a directory with its hidden files over what `to` holds.
  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path path : paths.toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  @Test
  void aCompilePastTheLimitEndsItsProcessAndItsInputsAreNotCompiledAgainUntilTheyChange()
      throws Exception {
    Path limits = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-time-limits");
    WorkerListFixtures.world(site, "min = [0,-1,0] max = [15,15,15]", "\"fixture.timelimit\"");
    Path base = limits.resolve("base/site");
    for (String folder : List.of("snapshots", "registry", "components")) {
      copy(base.resolve(".ae").resolve(folder), site.resolve(".ae-world").resolve(folder));
    }
    Files.copy(base.resolve("ae.lock"), site.resolve("world.lock"));
    for (String file : List.of("stuck.ae", "ok.ae")) {
      Files.copy(limits.resolve("timed-out/site").resolve(file), site.resolve("bay").resolve(file));
    }
    var startup = new EditorInputs(DigestPrefix.parse("bda5"), DigestPrefix.parse("505d"));
    var launcher = new ChildLauncher(site, startup);
    var deadline = new CompileDeadlineFixture();
    try (var session =
        new Session((input, output, error) ->
            deadline.run(
                site,
                new ServeServer.Streams(input, output, error),
                new RelayedProtocol(site),
                launcher))) {
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri()
              + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\",\"serve\":{\"compileLimit\":1}}}}}");
      session.until("\"id\":1");
      List<ProcessHandle> first =
          children("compile").stream()
              .filter(child ->
                  child.info().arguments().stream()
                      .map(List::of)
                      .anyMatch(args ->
                          args.containsAll(List.of("--snapshot", "bda5", "--registry", "505d"))))
              .toList();
      assertEquals(1, first.size());
      ProcessHandle original = first.getFirst();
      assertTrue(original.isAlive());
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");

      // The spin element's lowerer never returns, so the compile runs past the limit of 1 s.
      String stopped = session.until("ae/compile/stopped").getLast();
      original.onExit().get(60, TimeUnit.SECONDS);
      session.send("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/elements\"}");
      String refused = session.until("\"id\":2").getLast();
      Path stuck = site.resolve("bay/stuck.ae");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"textDocument/formatting\",\"params\":{\"textDocument\":{\"uri\":\""
              + stuck.toUri()
              + "\"},\"options\":{\"tabSize\":2,\"insertSpaces\":true}}}");
      String formatted = session.until("\"id\":3").getLast();
      assertEquals(1, deadline.armedCompileDeadlines(), "unchanged stuck inputs compiled again");
      deadline.holdCompileDeadlines();
      // The author makes the stuck element one whose lowering ends.
      session.send(open(stuck, 1, Files.readString(stuck).replace("spin", "slab")));
      session.send("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"ae/elements\"}");
      String elements = session.until("\"id\":4").getLast();

      assertTrue(stopped.contains("\"reason\":\"time_limit\""), stopped);
      assertTrue(stopped.contains("\"seconds\":1"), stopped);
      assertFalse(original.isAlive());
      assertEquals(
          "{\"error\":{\"code\":-32803,\"data\":{\"reason\":\"time_limit\"},\"message\":\"Compile stopped\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
          refused);
      assertTrue(formatted.startsWith("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":"), formatted);
      assertTrue(elements.contains("\"stale\":false"), elements);
      assertTrue(elements.contains("\"versions\":{\"bay/stuck.ae\":1}"), elements);
    }
  }

  @Test
  void aCompileQueueThatOverflowsBeforeItsProcessAsksIsReplacedAndTheClientAskedForItsText()
      throws Exception {
    copySite();
    var real = new ChildLauncher(site, EditorInputs.NONE);
    var first = new java.util.concurrent.atomic.AtomicBoolean(true);
    var original = new CompletableFuture<Process>();
    var replacement = new CompletableFuture<Process>();
    Launcher launcher =
        role -> {
          Process child = real.start(role);
          if (role == Launcher.Role.COMPILE) {
            if (first.getAndSet(false)) {
              original.complete(child);
              return new HeldChild(child);
            }
            replacement.complete(child);
          }
          return child;
        };
    try (var session = new Session(site, List.of("serve"), launcher)) {
      session.send(initialize());
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      // The first child cannot ask for input until the cumulative queue overflow ends it.
      for (int index = 0; index < 5; index++) {
        session.send("x".repeat(30 << 20));
      }

      List<String> read = session.until("\"reason\":\"overflow\"");
      String next = session.until("").getLast();

      assertTrue(read.getLast().contains("ae/compile/stopped"), read.getLast());
      assertEquals("{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}", next);
      assertTrue(original.get(60, TimeUnit.SECONDS).waitFor(60, TimeUnit.SECONDS));
      assertNotSame(original.get(60, TimeUnit.SECONDS), replacement.get(60, TimeUnit.SECONDS));
    }
  }

  @Test
  void aRequestTooLongForAnyQueueIsAnsweredAsAnOverflowAndTheSessionGoesOn() throws Exception {
    copySite();
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      // A body one byte past the 64 MiB a queue holds, with its id and method after its params.
      String start = "{\"params\":{\"pad\":\"";
      String end = "\"},\"method\":\"textDocument/hover\",\"id\":2,\"jsonrpc\":\"2.0\"}";
      session.sendPadded(start, (64 << 20) + 1 - start.length() - end.length(), end);
      List<String> answered = session.until("\"id\":2");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}");
      String shutdown = session.until("\"id\":3").getLast();

      assertEquals(
          "{\"error\":{\"code\":-32803,\"data\":{\"reason\":\"overflow\"},\"message\":\"Compile stopped\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
          answered.getLast());
      assertEquals("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":null}", shutdown);
    }
  }

  @Test
  void aMalformedBodyTooLongForTheQueueGetsAParseErrorAndTheSessionGoesOn() throws Exception {
    copySite();
    try (var session = new Session()) {
      session.send(initialize());
      session.until("\"id\":1");
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      String malformed = "{\"foo\":{\"x\":\"id\"}:123}";
      session.send(malformed + " ".repeat((64 << 20) + 1 - malformed.length()));
      List<String> answered = session.until("ae/compile/stopped");
      session.send("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}");
      List<String> rest = session.until("\"id\":3");

      String error =
          "{\"error\":{\"code\":-32700,\"message\":\"Parse error\"},\"id\":null,\"jsonrpc\":\"2.0\"}";
      String resync = "{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}";
      assertTrue(answered.indexOf(error) >= 0, answered.toString());
      assertEquals(answered.indexOf(error) + 1, answered.indexOf(resync));
      assertEquals(1, answered.stream().filter(error::equals).count());
      assertEquals(1, answered.stream().filter(resync::equals).count());
      assertEquals(0, rest.stream().filter(error::equals).count());
      assertEquals(1, rest.stream().filter(resync::equals).count());
      assertEquals("{\"id\":3,\"jsonrpc\":\"2.0\",\"result\":null}", rest.getLast());
    }
  }

  @Test
  void aChildRunsTheCompileProcessOrTheWorkerAndNothingElse() {
    var channel = new ChildChannel(InputStream.nullInputStream(), OutputStream.nullOutputStream());

    assertThrows(IllegalArgumentException.class, () -> ServeChild.run(List.of(), channel));
    assertThrows(IllegalArgumentException.class, () -> ServeChild.run(List.of("lsp"), channel));
    assertThrows(
        IllegalArgumentException.class,
        () -> ServeChild.run(List.of("compile", "--json", "ab"), channel));
    assertThrows(
        IllegalArgumentException.class,
        () -> ServeChild.run(List.of("compile", "--snapshot"), channel));
  }

  @Test
  void theCompileRelayReportsBothStatesAfterTakingResynchronization() throws Exception {
    var output = new ByteArrayOutputStream();
    var relay = new CompileRelay(new ChildChannel(InputStream.nullInputStream(), output));
    var expectedOutput = new ByteArrayOutputStream();
    var expectedChannel = new ChildChannel(InputStream.nullInputStream(), expectedOutput);

    relay.resynchronizationTaken(Resynchronization.WAITING);
    relay.resynchronizationTaken(Resynchronization.DONE);
    expectedChannel.resynchronizationTakenWaiting();
    expectedChannel.resynchronizationTakenDone();

    assertArrayEquals(expectedOutput.toByteArray(), output.toByteArray());
  }

  /// The live child processes of this JVM whose arguments name any of the roles.
  private static List<ProcessHandle> children(String... roles) {
    return childrenOf(ProcessHandle.current(), roles);
  }

  private static ProcessHandle onlyChild(Process front, String role) {
    List<ProcessHandle> children = childrenOf(front.toHandle(), role);
    assertEquals(1, children.size(), () -> "expected one " + role + " in " + children);
    return children.getFirst();
  }

  private static List<ProcessHandle> childrenOf(ProcessHandle parent, String... roles) {
    return parent
        .children()
        .filter(ProcessHandle::isAlive)
        .filter(child ->
            child.info().arguments().stream()
                .flatMap(Arrays::stream)
                .anyMatch(argument -> List.of(roles).contains(argument)))
        .toList();
  }

  /// Starts the packaged CLI so each session owns its children and uses the real launch options.
  private Process startServeProcess(ProcessBuilder.Redirect error) throws IOException {
    SourceLauncher.assumeRunnable();
    Path engine = Path.of(System.getProperty("assembly.fixtureRoot")).getParent().getParent();
    String modules =
        Stream.concat(
                Stream.of(
                        "cli",
                        "authoring",
                        "authoring-api",
                        "lsp",
                        "serve",
                        "workspace",
                        "engine",
                        "canonical-json",
                        "extension-api",
                        "logging",
                        "sync-protocol",
                        "world")
                    .map(name -> engine.resolve(name + "/build/libs/" + name + ".jar")),
                Stream.of(engine.resolve("cli/build/library-jars")))
            .map(Path::toString)
            .collect(Collectors.joining(File.pathSeparator));
    return new ProcessBuilder(
            engine.resolveSibling("bin").resolve("ae-java").toString(),
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            modules,
            "serve")
        .directory(site.toFile())
        .redirectError(error)
        .start();
  }
}
