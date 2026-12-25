package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Sessions of one shared host, each through a real client process: a session answers as `ae serve`
/// does, sessions keep to their own sites, and one whose client is killed leaves the others alone.
class EngineHostTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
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
    Process host = start(folder, java(EngineHost.class, socket.toString()));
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

    var real = new Session(start(site, java(Main.class, "serve")));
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

    killed.process.destroyForcibly().waitFor();

    assertTrue(other.findings("second_wrong.ae").contains("second_wrong"));
    assertEquals(0, other.end());
    var next = hosted(first);
    next.initialize(first);
    assertTrue(next.findings("first_wrong.ae").contains("first_wrong"));
    assertEquals(0, next.end());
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
                + site.resolve("wrong.ae").toUri()
                + "\"},\"options\":{\"tabSize\":2,\"insertSpaces\":true}}"));
    return said;
  }

  /// A site with one file that has a finding.
  private Path site(String name, String wrong) throws IOException {
    Path site = folder.resolve(name);
    try (Stream<Path> files = Files.walk(FIXTURE)) {
      for (Path source : files.sorted().toList()) {
        Path target = site.resolve(FIXTURE.relativize(source).toString());
        if (Files.isDirectory(source)) {
          Files.createDirectories(target);
        } else {
          Files.copy(source, target);
        }
      }
    }
    Files.writeString(site.resolve(wrong + ".ae"), "cells " + wrong + " {\n  bogus = 1\n}\n");
    return site.toRealPath();
  }

  private Session hosted(Path site) throws IOException {
    return new Session(
        start(site, List.of(System.getProperty("assembly.hostClient"), socket.toString())));
  }

  private Process start(Path directory, List<String> command) throws IOException {
    Process process =
        new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    started.add(process);
    return process;
  }

  private static List<String> java(Class<?> main, String argument) {
    return List.of(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-cp",
        System.getProperty("java.class.path"),
        main.getName(),
        argument);
  }

  /// A client's side of one session.
  private static final class Session {
    private final Process process;
    private final BlockingQueue<JsonObject> messages = new LinkedBlockingQueue<>();

    Session(Process process) {
      this.process = process;
      Thread.ofPlatform().daemon().start(this::read);
    }

    String initialize(Path site) throws Exception {
      String answer = ask(1, "initialize", "{\"rootUri\":\"" + site.toUri() + "\"}");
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
      assertTrue(process.waitFor(HANGS_AFTER_SECONDS, TimeUnit.SECONDS), "the session never ended");
      return process.exitValue();
    }

    private JsonObject next(String awaited) throws InterruptedException {
      JsonObject message = messages.poll(HANGS_AFTER_SECONDS, TimeUnit.SECONDS);
      assertTrue(message != null, "never read " + awaited);
      return message;
    }

    private void send(String message) throws IOException {
      byte[] body = message.getBytes(StandardCharsets.UTF_8);
      var output = process.getOutputStream();
      output.write(
          ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      output.write(body);
      output.flush();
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
