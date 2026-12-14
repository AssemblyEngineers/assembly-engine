package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Drives a real `ae lsp` process whose first compile has more notifications than the pipe to the
/// client holds, and sends the next message while the server is blocked writing them. The client
/// must then read what it read when the server sent each compile's notifications under the lock
/// that accepted changes take: a request answered from that compile before the parse error and
/// `ae/resync`, and an `ae/setContext` answer after the old context's status and before the new
/// context's.
class LspOrderProcessTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  // Each file has one finding, so the first compile publishes one notification per file, together
  // far more than a pipe holds.
  private static final int FILES_WITH_A_FINDING = 150;

  @TempDir Path site;

  @Test
  void answersARequestFromTheCompileBeforeTheParseError() throws Exception {
    copySite();
    Path big = site.resolve("big.ae");
    Files.writeString(big, bigDesign());
    try (var session = Session.start(site)) {
      session.initialize();
      String text =
          new String(
              CanonicalJson.write(new JsonString(Files.readString(big))), StandardCharsets.UTF_8);
      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":"
              + "{\"uri\":\""
              + big.toUri()
              + "\",\"languageId\":\"ae\",\"version\":1,\"text\":"
              + text
              + "}}}");
      session.send(
          "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"textDocument/formatting\",\"params\":"
              + "{\"textDocument\":{\"uri\":\""
              + big.toUri()
              + "\"},\"options\":{\"tabSize\":2,\"insertSpaces\":true}}}");

      session.whileBlockedInTheFirstCompile(() -> session.send("{"));
      List<String> order =
          session.until(
              List.of(
                  message -> "ae/resync".equals(method(message)),
                  message -> isResponse(message, 2)));
      session.shutdown();

      int answer = order.indexOf("response 2");
      assertTrue(answer >= 0, "formatting was answered with a result: " + shown(order));
      assertTrue(answer < order.indexOf("error -32700"), shown(order));
      assertTrue(order.indexOf("error -32700") < order.indexOf("ae/resync"), shown(order));
    }
  }

  @Test
  void answersAContextChangeBetweenTheOldAndTheNewContextsCompiles() throws Exception {
    copySite();
    try (var session = Session.start(site)) {
      session.initialize();

      session.whileBlockedInTheFirstCompile(() ->
          session.send(
              "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ae/setContext\",\"params\":"
                  + "{\"registry\":\"0fd2\"}}"));
      List<String> order =
          session.until(
              List.of(message ->
                  "ae/status".equals(method(message))
                      && member(member(message, "params"), "compile") instanceof JsonInteger compile
                      && compile.value() == 2));
      session.shutdown();

      int answer = order.indexOf("response 2");
      int oldStatus = order.indexOf("status 1 context 0");
      assertTrue(oldStatus >= 0 && oldStatus < answer, shown(order));
      assertTrue(answer < order.indexOf("status 2 context 1"), shown(order));
    }
  }

  private void copySite() throws IOException {
    try (Stream<Path> files = Files.walk(FIXTURE)) {
      for (Path source : files.sorted(Comparator.naturalOrder()).toList()) {
        Path target = site.resolve(FIXTURE.relativize(source).toString());
        if (Files.isDirectory(source)) {
          Files.createDirectories(target);
        } else {
          Files.copy(source, target);
        }
      }
    }
    for (int i = 0; i < FILES_WITH_A_FINDING; i++) {
      String name = "bad%03d".formatted(i);
      Files.writeString(site.resolve(name + ".ae"), "cells " + name + " {\n  bogus = 1\n}\n");
    }
  }

  /// A valid design large enough that formatting it takes a while.
  private static String bigDesign() {
    var text = new StringBuilder();
    for (int i = 0; i < 4000; i++) {
      text.append("cells big%05d {\n".formatted(i))
          .append("  box = {\n    min = [0, 1, 0]\n    max = [0, 1, 0]\n  }\n")
          .append("  block = \"minecraft:stone\"\n}\n");
    }
    return text.toString();
  }

  private static String method(JsonObject message) {
    return member(message, "method") instanceof JsonString name ? name.value() : "";
  }

  private static boolean isResponse(JsonObject message, long id) {
    return message.members().get("id") instanceof JsonInteger value && value.value() == id;
  }

  private static JsonValue member(JsonValue value, String name) {
    return value instanceof JsonObject object && object.members().containsKey(name)
        ? object.members().get(name)
        : JsonNull.NULL;
  }

  /// The labels in order, each run of diagnostics shown as its length.
  private static String shown(List<String> labels) {
    var shown = new ArrayList<String>();
    int run = 0;
    for (String label : labels) {
      if (label.equals("textDocument/publishDiagnostics")) {
        run++;
        continue;
      }
      if (run > 0) shown.add(run + " diagnostics");
      run = 0;
      shown.add(label);
    }
    if (run > 0) shown.add(run + " diagnostics");
    return String.join(" | ", shown);
  }

  /// A short name for a message, enough to read the order of a session.
  private static String label(JsonObject message) {
    String method = method(message);
    if (method.equals("ae/status")) {
      JsonValue params = member(message, "params");
      return "status "
          + ((JsonInteger) member(params, "compile")).value()
          + " context "
          + ((JsonInteger) member(params, "context")).value();
    }
    if (!method.isEmpty()) {
      return method;
    }
    if (member(message, "error") instanceof JsonObject error) {
      return "error " + ((JsonInteger) member(error, "code")).value();
    }
    return member(message, "id") instanceof JsonInteger id
        ? "response " + id.value()
        : "response " + member(message, "id");
  }

  /// A step the test takes while the server is blocked.
  private interface Step {
    void run() throws IOException;
  }

  /// One `ae lsp` process whose output is read on a thread the test can pause.
  private static final class Session implements AutoCloseable {
    private final Process process;
    private final OutputStream input;
    private final Path site;
    private final BlockingQueue<JsonObject> incoming = new LinkedBlockingQueue<>();
    private final CountDownLatch resume = new CountDownLatch(1);
    private final Thread reader;
    private volatile boolean pausing;

    private Session(Process process, Path site) {
      this.process = process;
      this.input = process.getOutputStream();
      this.site = site;
      this.reader = Thread.ofVirtual().start(this::read);
    }

    /// Starts a fresh JVM running `ae lsp` in the site directory.
    static Session start(Path site) throws IOException {
      var command =
          List.of(
              Path.of(System.getProperty("java.home"), "bin", "java").toString(),
              "-cp",
              System.getProperty("java.class.path"),
              Main.class.getName(),
              "lsp");
      var builder =
          new ProcessBuilder(command)
              .directory(site.toFile())
              .redirectError(ProcessBuilder.Redirect.DISCARD);
      return new Session(builder.start(), site);
    }

    /// Initializes with status notifications, reads the answer and pauses reading at the first
    /// diagnostics of the first compile, which `initialized` starts.
    void initialize() throws Exception {
      pausing = true;
      send(
          "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
              + site.toUri()
              + "\",\"capabilities\":{\"experimental\":{\"ae\":{\"status\":true}}}}}");
      next(message -> isResponse(message, 1));
      send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
    }

    /// Waits until the first compile has published and its notifications fill the pipe, takes the
    /// step, gives the server time to read it, and resumes reading.
    void whileBlockedInTheFirstCompile(Step step) throws Exception {
      next(message -> "textDocument/publishDiagnostics".equals(method(message)));
      step.run();
      Thread.sleep(1500);
      resume.countDown();
    }

    /// Reads until every condition has been met by some message, and returns the labels of all the
    /// messages read since the pause, in order.
    List<String> until(List<Predicate<JsonObject>> conditions) throws Exception {
      var labels = new ArrayList<String>();
      var open = new ArrayList<>(conditions);
      while (!open.isEmpty()) {
        JsonObject message = next(_ -> true);
        labels.add(label(message));
        open.removeIf(condition -> condition.test(message));
      }
      return labels;
    }

    /// Ends the session with the lifecycle and checks the exit status.
    void shutdown() throws Exception {
      send("{\"jsonrpc\":\"2.0\",\"id\":99,\"method\":\"shutdown\"}");
      next(message -> isResponse(message, 99));
      send("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
      input.close();
      assertTrue(process.waitFor(30, TimeUnit.SECONDS));
      assertEquals(0, process.exitValue());
    }

    /// Sends one framed body, which need not be valid JSON.
    void send(String body) throws IOException {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      input.write(
          ("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      input.write(bytes);
      input.flush();
    }

    /// The next message that meets the condition, skipping the others.
    private JsonObject next(Predicate<JsonObject> condition) throws Exception {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
      while (System.nanoTime() < deadline) {
        JsonObject message = incoming.poll(100, TimeUnit.MILLISECONDS);
        if (message != null && condition.test(message)) {
          return message;
        }
      }
      throw new AssertionError("no matching message from the server");
    }

    /// Reads frames, stopping after the first diagnostics until the test resumes it.
    private void read() {
      InputStream output = process.getInputStream();
      try {
        while (true) {
          var header = new ByteArrayOutputStream();
          while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
            int next = output.read();
            if (next < 0) return;
            header.write(next);
          }
          String text = header.toString(StandardCharsets.US_ASCII);
          int length = Integer.parseInt(text.substring(16, text.length() - 4));
          byte[] body = output.readNBytes(length);
          if (CanonicalJson.readValue(body) instanceof ReadResult.Accepted accepted
              && accepted.value() instanceof JsonObject object) {
            incoming.add(object);
            if (pausing && "textDocument/publishDiagnostics".equals(method(object))) {
              pausing = false;
              resume.await();
            }
          }
        }
      } catch (IOException _) {
        // The process ended; the test sees the missing messages as a timeout.
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
    }

    @Override
    public void close() throws IOException {
      resume.countDown();
      process.destroyForcibly();
      try {
        process.waitFor(5, TimeUnit.SECONDS);
        reader.join(5000);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted while stopping the server", interrupted);
      }
    }
  }
}
