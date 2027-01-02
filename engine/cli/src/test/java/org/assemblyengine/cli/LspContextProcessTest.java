package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Drives a real `ae lsp` process over standard input and output: startup with no stored files,
/// then selecting, rejecting and clearing them during the session.
class LspContextProcessTest {
  private static final String SNAPSHOT =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";

  @TempDir Path site;

  @Test
  void startsWithoutStoredFilesAndFollowsTheClientsContext() throws Exception {
    copySite();
    try (var session = Session.start(site, List.of())) {
      session.initialize(true);

      JsonObject first = session.notification("ae/status", status -> true);
      assertEquals("unselected", text(first, "snapshot", "state"));
      assertEquals("unselected", text(first, "registry", "state"));
      assertEquals("passed", check(first, "source"));
      assertEquals("passed", check(first, "references"));
      assertEquals("unavailable", check(first, "world"));
      assertEquals(
          "[\"snapshot\",\"registry\"]", missing(first, "world"), "world needs both stored files");

      JsonObject elements = session.request("ae/elements", null);
      String unlowered = body(elements);
      assertTrue(unlowered.contains("\"lowered\":false"), unlowered);
      assertFalse(unlowered.contains("\"box\""), unlowered);

      JsonObject selected =
          session.request("ae/setContext", "{\"snapshot\":\"bda5\",\"registry\":\"sha256:0fd2\"}");
      assertEquals(1, integer(result(selected), "generation"));
      assertEquals(SNAPSHOT, text(result(selected), "snapshot", "selector"));
      assertEquals("client", text(result(selected), "snapshot", "origin"));
      assertEquals(REGISTRY, text(result(selected), "registry", "selector"));

      JsonObject world = session.notification("ae/status", status -> context(status) == 1);
      assertEquals("loaded", text(world, "snapshot", "state"));
      assertEquals(SNAPSHOT, text(world, "snapshot", "digest"));
      assertEquals("passed", check(world, "world"));
      assertEquals("[]", body(member(world, "unavailable")));

      JsonObject lowered = session.request("ae/elements", null);
      assertTrue(body(lowered).contains("\"lowered\":true"), body(lowered));
      String cellsSnapshot = text(result(lowered), "snapshot");

      JsonObject rejected = session.request("ae/setContext", "{\"snapshot\":\"ffff\"}");
      assertEquals(-32803, integer(member(rejected, "error"), "code"));
      assertEquals(
          "{\"problems\":[{\"candidates\":[],\"cause\":\"unknown\",\"input\":\"snapshot\","
              + "\"selector\":\"ffff\"}]}",
          body(member(member(rejected, "error"), "data")));
      assertEquals(1, integer(result(session.request("ae/context", null)), "generation"));

      JsonObject cleared = session.request("ae/setContext", "{\"registry\":null}");
      assertEquals(2, integer(result(cleared), "generation"));
      assertEquals("null", body(member(result(cleared), "registry")));
      JsonObject withoutRegistry =
          session.notification("ae/status", status -> context(status) == 2);
      assertEquals("unavailable", check(withoutRegistry, "world"));
      assertEquals("[\"registry\"]", missing(withoutRegistry, "world"));

      JsonObject stale =
          session.request(
              "ae/elementCells",
              "{\"path\":\"bay/floor.ae\",\"start\":{\"line\":0,\"character\":0},\"snapshot\":\""
                  + cellsSnapshot
                  + "\"}");
      assertEquals(-32801, integer(member(stale, "error"), "code"));

      session.shutdown();
    }
  }

  @Test
  void reportsSourceFindingsWithNoStoredFileAndKeepsCommandLineSelections() throws Exception {
    copySite();
    try (var session = Session.start(site, List.of("--registry", "0fd2"))) {
      session.initialize(true);
      JsonObject status = session.notification("ae/status", value -> true);
      assertEquals("loaded", text(status, "registry", "state"));
      assertEquals("0fd2", text(status, "registry", "selector"));
      assertEquals("[\"snapshot\"]", missing(status, "world"));

      JsonObject context = result(session.request("ae/context", null));
      assertEquals("command_line", text(context, "registry", "origin"));
      assertEquals("null", body(member(context, "snapshot")));

      session.send(
          "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":"
              + "{\"uri\":\""
              + site.resolve("bay/floor.ae").toUri()
              + "\",\"languageId\":\"ae\",\"version\":1,\"text\":\"cells floor { box = \"}}}");
      JsonObject diagnostics =
          session.notification(
              "textDocument/publishDiagnostics", value -> body(value).contains("AE1001"));
      assertTrue(body(diagnostics).contains("\"version\":1"), body(diagnostics));
      JsonObject syntax = session.notification("ae/status", value -> true);
      assertEquals("problems", check(syntax, "source"));
      assertEquals("blocked", check(syntax, "references"));
      session.shutdown();
    }
  }

  @Test
  void aClientThatKnowsNoExtensionGetsNoStatusNotification() throws Exception {
    copySite();
    try (var session = Session.start(site, List.of())) {
      session.initialize(false);
      JsonObject elements = session.request("ae/elements", null);
      assertTrue(body(elements).contains("\"lowered\":false"), body(elements));
      JsonObject status = session.request("ae/status", null);
      assertEquals("unavailable", check(result(status), "world"));
      session.shutdown();
      assertTrue(
          session.received().stream().noneMatch(message -> body(message).contains("ae/status")),
          "no ae/status notification without the client's opt-in");
    }
  }

  private void copySite() throws IOException {
    PlanHashTest.oneBoxWorld(site);
  }

  /// One `ae lsp` process and the messages it has sent so far.
  static final class Session implements AutoCloseable {
    private final Process process;
    private final OutputStream input;
    private final Path site;
    private final BlockingQueue<JsonObject> incoming = new LinkedBlockingQueue<>();
    private final List<JsonObject> received = new ArrayList<>();
    private final Thread reader;
    private int nextId = 1;

    private Session(Process process, Path site) {
      this.process = process;
      this.input = process.getOutputStream();
      this.site = site;
      // Reading a pipe holds a virtual thread's carrier on Windows, so a few sessions left open
      // would keep every later reader from starting.
      this.reader = Thread.ofPlatform().daemon().start(this::read);
    }

    /// Starts a fresh JVM running `ae lsp` with the given options in the site directory.
    static Session start(Path site, List<String> options) throws IOException {
      return start(site, "lsp", options);
    }

    /// Starts a fresh JVM running the `ae` command that speaks the protocol, `lsp` or `serve`.
    static Session start(Path site, String protocol, List<String> options) throws IOException {
      var command = new ArrayList<String>();
      command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
      command.add("-cp");
      command.add(System.getProperty("java.class.path"));
      command.add(Main.class.getName());
      command.add(protocol);
      command.addAll(options);
      return new Session(new ProcessBuilder(command).directory(site.toFile()).start(), site);
    }

    /// Initializes, opting into status notifications or not, and sends `initialized`.
    void initialize(boolean status) throws Exception {
      String capabilities = status ? "{\"experimental\":{\"ae\":{\"status\":true}}}" : "{}";
      JsonObject reply =
          request(
              "initialize",
              "{\"rootUri\":\"" + site.toUri() + "\",\"capabilities\":" + capabilities + "}");
      assertTrue(body(reply).contains("\"experimental\":{\"ae\""), body(reply));
      send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
    }

    /// Sends a request and waits for the response with its id.
    JsonObject request(String method, String params) throws Exception {
      int id = nextId++;
      send(
          "{\"jsonrpc\":\"2.0\",\"id\":"
              + id
              + ",\"method\":\""
              + method
              + "\""
              + (params == null ? "" : ",\"params\":" + params)
              + "}");
      return await(message ->
          message.members().get("id") instanceof JsonInteger value && value.value() == id);
    }

    /// Waits for a notification of a method whose parameters match a test, and returns them.
    JsonObject notification(String method, Predicate<JsonObject> test) throws Exception {
      JsonObject message =
          await(candidate ->
              candidate.members().get("method") instanceof JsonString name
                  && name.value().equals(method)
                  && member(candidate, "params") instanceof JsonObject params
                  && test.test(params));
      return (JsonObject) member(message, "params");
    }

    /// Ends the session with the lifecycle and checks the exit status and silent standard error.
    void shutdown() throws Exception {
      request("shutdown", null);
      send("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}");
      input.close();
      assertTrue(process.waitFor(10, TimeUnit.SECONDS));
      assertEquals(0, process.exitValue());
      assertEquals("", new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    List<JsonObject> received() {
      return List.copyOf(received);
    }

    void send(String message) throws IOException {
      byte[] body = message.getBytes(StandardCharsets.UTF_8);
      input.write(
          ("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
      input.write(body);
      input.flush();
    }

    private JsonObject await(Predicate<JsonObject> test) throws Exception {
      for (JsonObject seen : received) {
        if (test.test(seen)) {
          received.remove(seen);
          return seen;
        }
      }
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (System.nanoTime() < deadline) {
        JsonObject next = incoming.poll(100, TimeUnit.MILLISECONDS);
        if (next == null) continue;
        if (test.test(next)) return next;
        received.add(next);
      }
      throw new AssertionError("no matching message; received " + received + state());
    }

    /// What the silent server is doing and what it wrote to standard error.
    private String state() throws Exception {
      boolean alive = process.isAlive();
      String threads = "";
      if (alive) {
        long self = ProcessHandle.current().pid();
        Path own = site.resolveSibling(site.getFileName() + "-threads.txt");
        threads =
            "SCHEDULER " + jcmd(self, "Thread.vthread_scheduler")
                + jcmd(self, "Thread.dump_to_file", own.toString())
                + "\nOWN THREADS " + Files.readString(own)
                + "\nSERVER THREADS " + jcmd(process.pid(), "Thread.print")
                + "\nWAITING BYTES " + waitingBytes();
        Files.delete(own);
        process.destroyForcibly();
      }
      process.waitFor(5, TimeUnit.SECONDS);
      String errors = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
      return "; alive " + alive + "; errors " + errors + "; reader " + reader.getState() + "; "
          + threads;
    }

    /// How much the server has sent that nobody read. A reader inside its read keeps the lock.
    private String waitingBytes() {
      return CompletableFuture.supplyAsync(
              () -> {
                try {
                  return Integer.toString(process.getInputStream().available());
                } catch (IOException failure) {
                  return failure.toString();
                }
              },
              work -> Thread.ofPlatform().daemon().start(work))
          .completeOnTimeout("unknown, the reader holds the stream", 5, TimeUnit.SECONDS)
          .join();
    }

    private static String jcmd(long pid, String... words) throws IOException {
      var command = new ArrayList<String>();
      command.add(Path.of(System.getProperty("java.home"), "bin", "jcmd").toString());
      command.add(Long.toString(pid));
      command.addAll(List.of(words));
      var answer = new ProcessBuilder(command).redirectErrorStream(true).start();
      return new String(answer.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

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
          }
        }
      } catch (IOException _) {
        // The process ended; the test sees the missing messages as a timeout.
      }
    }

    @Override
    public void close() throws IOException {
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

  private static JsonObject result(JsonObject response) {
    return (JsonObject) member(response, "result");
  }

  private static JsonValue member(JsonValue value, String name) {
    return ((JsonObject) value).members().get(name);
  }

  private static String text(JsonValue value, String... path) {
    JsonValue current = value;
    for (String name : path) current = member(current, name);
    return ((JsonString) current).value();
  }

  private static long integer(JsonValue value, String name) {
    return ((JsonInteger) member(value, name)).value();
  }

  private static long context(JsonObject status) {
    return integer(status, "context");
  }

  private static JsonObject checkObject(JsonObject status, String name) {
    for (JsonValue check : ((JsonArray) member(status, "checks")).elements()) {
      if (text(check, "name").equals(name)) return (JsonObject) check;
    }
    throw new AssertionError("no check " + name + " in " + body(status));
  }

  private static String check(JsonObject status, String name) {
    return text(checkObject(status, name), "state");
  }

  private static String missing(JsonObject status, String name) {
    return body(member(checkObject(status, name), "missing"));
  }

  private static String body(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }
}
