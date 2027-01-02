package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Sessions of one shared host, each through a real client process: a session answers as `ae serve`
/// does, sessions keep to their own sites, and one whose client is killed leaves the others alone.
@DisabledOnOs(
    value = OS.WINDOWS,
    disabledReason = "The client of the shared host is a C program for Unix.")
class EngineHostTest {
  // Only ends a test that hangs. A busy machine can take many seconds over a working session.
  private static final long HANGS_AFTER_SECONDS = 90;

  // The system's folder for temporary files can have a longer path than a socket may have.
  private Path sockets;
  private Path socket;

  @TempDir Path folder;

  private final List<Process> started = new ArrayList<>();

  @BeforeEach
  void startHost() throws Exception {
    sockets = Files.createTempDirectory(Path.of("/tmp"), "aeh");
    socket = sockets.resolve("s");
    // Little enough that one message can exhaust it.
    Process host = start(folder, java("-Xmx64m", EngineHost.class, socket.toString()));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANGS_AFTER_SECONDS);
    while (!Files.exists(socket)) {
      assertTrue(host.isAlive(), "the host ended before it listened");
      assertTrue(System.nanoTime() < deadline, "the host never listened");
      Thread.sleep(20);
    }
  }

  @AfterEach
  void endWhatIsLeft() throws Exception {
    for (Process process : started) {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly();
      process.waitFor();
    }
    Files.deleteIfExists(socket);
    Files.delete(sockets);
  }

  @Test
  void aSessionAnswersAndEndsAsAServeProcessDoes() throws Exception {
    Path site = site("site", "wrong");

    var real = new Session(start(site, java("-Xmx64m", Main.class, "serve")), errors());
    List<String> expected = conversation(real, site);
    int expectedStatus = real.end();
    var hosted = hosted(site);
    List<String> actual = conversation(hosted, site);
    int actualStatus = hosted.end();

    assertEquals(expected, actual);
    assertEquals(expectedStatus, actualStatus);
  }

  @Test
  void sessionsAtTheSameTimeReportOnlyTheirOwnSites() throws Exception {
    Path first = site("first", "first_wrong");
    Path second = site("second", "second_wrong");
    var one = hosted(first);
    var other = hosted(second);

    one.initialize(first);
    other.initialize(second);
    String ofFirst = one.findings("first_wrong.ae");
    String ofSecond = other.findings("second_wrong.ae");

    assertFalse(ofFirst.contains("second"), ofFirst);
    assertFalse(ofSecond.contains("first"), ofSecond);
    assertEquals(0, one.end());
    assertEquals(0, other.end());
  }

  @Test
  void aKilledClientLeavesTheOtherSessionsRunning() throws Exception {
    Path first = site("first", "first_wrong");
    Path second = site("second", "second_wrong");
    var killed = hosted(first);
    var other = hosted(second);
    killed.initialize(first);
    other.initialize(second);
    // With no findings left to send, only the end of its input can end the session.
    killed.findings("first_wrong.ae");
    // A session holds this file from its start to its end.
    Path ledger = first.resolve(".ae-world/jobs/serve-1");
    assertTrue(Files.exists(ledger));

    killed.process.destroyForcibly().waitFor();

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANGS_AFTER_SECONDS);
    while (Files.exists(ledger)) {
      assertTrue(System.nanoTime() < deadline, "the killed client's session never ended");
      Thread.sleep(20);
    }
    assertTrue(other.findings("second_wrong.ae").contains("second_wrong"));
    assertEquals(0, other.end());
    var next = hosted(first);
    next.initialize(first);
    assertTrue(next.findings("first_wrong.ae").contains("first_wrong"));
    assertEquals(0, next.end());
  }

  @Test
  void anErrorWhileReadingEndsOnlyItsOwnSession() throws Exception {
    Path first = site("first", "first_wrong");
    Path second = site("second", "second_wrong");
    var failing = hosted(first);
    var other = hosted(second);
    failing.initialize(first);
    other.initialize(second);
    // Neither session has work left that could be the one to find the heap full.
    failing.findings("first_wrong.ae");
    other.findings("second_wrong.ae");

    // Aside, for a session that stops reading and stays would hold the writing for good.
    CompletableFuture<Void> _ =
        CompletableFuture.runAsync(() -> {
          try {
            failing.write("Content-Length: 200000000\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            for (int sent = 0; sent < 100; sent++) failing.write(new byte[1 << 20]);
          } catch (IOException ended) {
            // The session ended while the message was on its way.
          }
        });

    assertEquals(3, failing.status());
    assertEquals(
        List.of("engine fault OutOfMemoryError: Java heap space"),
        Files.readAllLines(failing.errors));
    assertEquals(0, other.end());
  }

  @Test
  void inputBehindTheExitDoesNotChangeTheStatus() throws Exception {
    Path site = site("site", "wrong");
    var session = hosted(site);
    session.initialize(site);
    session.ask(2, "shutdown", "null");

    var ending = new ByteArrayOutputStream();
    ending.writeBytes(framed("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
    ending.writeBytes(new byte[400_000]);
    try {
      session.write(ending.toByteArray());
    } catch (IOException ended) {
      // The session did not wait for all of it, and neither does a real one.
    }

    assertEquals(0, session.status());
  }

  @Test
  void aClientTakesInputWhileNobodyReadsItsOutput() throws Exception {
    Path site = site("site", "wrong");
    var session = hosted(site);
    // Both the requests and their answers are more than the pipes between hold.
    String request = "{\"jsonrpc\":\"2.0\",\"id\":%d,\"method\":\"" + "unknown".repeat(200) + "\"}";
    CompletableFuture<Void> written =
        CompletableFuture.runAsync(() -> {
          try {
            session.send(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"rootUri\":\""
                    + site.toUri()
                    + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}}}}");
            for (int id = 100; id < 2000; id++) session.send(request.formatted(id));
            session.awaitFullOutput();
            for (int id = 2000; id < 4000; id++) session.send(request.formatted(id));
          } catch (IOException | InterruptedException failure) {
            throw new IllegalStateException(failure);
          }
        });

    // Nothing is read before all of it is written: the first answer awaited starts the reading.
    written.get(HANGS_AFTER_SECONDS, TimeUnit.SECONDS);

    assertEquals(0, session.end());
  }

  /// What a client reads that does not depend on timing: its answers and one file's findings.
  private static List<String> conversation(Session session, Path site) throws Exception {
    var said = new ArrayList<String>();
    said.add(session.initialize(site));
    said.add(session.findings("wrong.ae"));
    said.add(
        session.ask(
            2,
            "textDocument/formatting",
            "{\"textDocument\":{\"uri\":\""
                + site.resolve("bay/wrong.ae").toUri()
                + "\"},\"options\":{\"tabSize\":2,\"insertSpaces\":true}}"));
    return said;
  }

  /// A site with one file that has a finding.
  private Path site(String name, String wrong) throws IOException {
    Path site = folder.resolve(name);
    Files.createDirectories(site.resolve("bay"));
    Files.createDirectories(site.resolve(".ae-world"));
    Files.writeString(site.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        site.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(
        site.resolve("bay/" + wrong + ".ae"), "cells " + wrong + " {\n  bogus = 1\n}\n");
    return site.toRealPath();
  }

  private Session hosted(Path site) throws IOException {
    return new Session(
        start(site, List.of(System.getProperty("assembly.hostClient"), socket.toString())),
        errors());
  }

  private static byte[] framed(String message) {
    int length = message.getBytes(StandardCharsets.UTF_8).length;
    return ("Content-Length: " + length + "\r\n\r\n" + message).getBytes(StandardCharsets.UTF_8);
  }

  /// Where the process started last writes its standard error.
  private Path errors() {
    return folder.resolve("errors-" + started.size());
  }

  private Process start(Path directory, List<String> command) throws IOException {
    Process process =
        new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectError(folder.resolve("errors-" + (started.size() + 1)).toFile())
            .start();
    started.add(process);
    return process;
  }

  private static List<String> java(String heap, Class<?> main, String argument) {
    return List.of(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        heap,
        "-cp",
        System.getProperty("java.class.path"),
        main.getName(),
        argument);
  }

  /// A client's side of one session.
  private static final class Session {
    private final Process process;
    private final Path errors;
    private final BlockingQueue<JsonObject> messages = new LinkedBlockingQueue<>();
    private final Thread reader = Thread.ofPlatform().daemon().unstarted(this::read);

    Session(Process process, Path errors) {
      this.process = process;
      this.errors = errors;
    }

    String initialize(Path site) throws Exception {
      String answer =
          ask(
              1,
              "initialize",
              "{\"rootUri\":\""
                  + site.toUri()
                  + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}}}");
      send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      return answer;
    }

    /// The first notice of findings in the file.
    String findings(String file) throws Exception {
      while (true) {
        JsonObject message = next("findings of " + file);
        if (string(message, "method").equals("textDocument/publishDiagnostics")
            && message.members().get("params") instanceof JsonObject params
            && string(params, "uri").endsWith("/" + file)) {
          return text(message);
        }
      }
    }

    String ask(int id, String method, String params) throws Exception {
      send(
          "{\"jsonrpc\":\"2.0\",\"id\":"
              + id
              + ",\"method\":\""
              + method
              + "\",\"params\":"
              + params
              + "}");
      while (true) {
        JsonObject message = next("the answer to " + method);
        if (!message.members().containsKey("method")
            && message.members().get("id") instanceof JsonInteger answered
            && answered.value() == id) {
          return text(message);
        }
      }
    }

    /// Ends the session as a client does, and gives the exit status.
    int end() throws Exception {
      ask(99, "shutdown", "null");
      send("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
      return status();
    }

    /// The exit status, once the session has ended.
    int status() throws InterruptedException {
      assertTrue(process.waitFor(HANGS_AFTER_SECONDS, TimeUnit.SECONDS), "the session never ended");
      return process.exitValue();
    }

    private JsonObject next(String awaited) throws Exception {
      if (reader.getState() == Thread.State.NEW) reader.start();
      JsonObject message = messages.poll(HANGS_AFTER_SECONDS, TimeUnit.SECONDS);
      assertTrue(message != null, "never read " + awaited + ": " + Files.readString(errors));
      return message;
    }

    /// Waits until the output nobody reads holds answers and takes no more. A pause in the answers
    /// can end this early, which leaves the test easier to pass and never fails it.
    void awaitFullOutput() throws IOException, InterruptedException {
      InputStream output = process.getInputStream();
      for (int held = -1; held <= 0 || held < output.available(); ) {
        held = output.available();
        Thread.sleep(200);
      }
    }

    private void send(String message) throws IOException {
      write(framed(message));
    }

    private void write(byte[] bytes) throws IOException {
      try {
        process.getOutputStream().write(bytes);
        process.getOutputStream().flush();
      } catch (IOException refused) {
        // The input closes as the process ends, a moment before its status is known.
        String status = process.onExit().thenApply(ended -> "" + ended.exitValue()).join();
        throw new IOException(
            "the client ended with status " + status + ": " + Files.readString(errors), refused);
      }
    }

    private void read() {
      try (InputStream input = process.getInputStream()) {
        for (int length = length(input); length >= 0; length = length(input)) {
          if (CanonicalJson.read(input.readNBytes(length))
              instanceof ReadResult.Accepted(JsonObject message)) {
            messages.add(message);
          }
        }
      } catch (IOException ended) {
        // The process was killed. A test that still waits for a message says which one.
      }
    }

    /// The length the next header gives, or -1 at the end of the stream.
    private static int length(InputStream input) throws IOException {
      var header = new StringBuilder();
      while (!header.toString().endsWith("\r\n\r\n")) {
        int next = input.read();
        if (next < 0) return -1;
        header.append((char) next);
      }
      return Integer.parseInt(header.substring("Content-Length: ".length()).strip());
    }

    private static String string(JsonObject object, String name) {
      return object.members().get(name) instanceof JsonString value ? value.value() : "";
    }

    private static String text(JsonValue value) {
      return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
    }
  }
}
