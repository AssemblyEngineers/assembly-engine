package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.Launcher;
import org.assemblyengine.serve.ServeServer;
import org.assemblyengine.serve.WorkerTestWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the same running solve across two numbered bindings through the serve protocol.
class WorkerJobRepeatTest {
  private static final RelayedProtocol PROTOCOL = new RelayedProtocol();
  private static final int TIMEOUT_SECONDS = 15;
  private static final String SOURCE = "transport track {}\n";

  @TempDir Path site;

  @Test
  void unchangedSaveJoinsTheRunningJobBeforeTheSolverExits() throws Exception {
    TransportJobSite.install(site, WorkerListFixtures.Variant.SOLVE).writeTrackSite(SOURCE);
    Files.createFile(site.resolve("solve-progress"));
    Path hold = Files.createFile(site.resolve("solve-hold"));
    try (var session = new Session(site)) {
      String uri = site.resolve("track.ae").toUri().toString();
      var initial = openTrack(session, uri);
      String snapshot = ((JsonString) initial.elements().members().get("snapshot")).value();
      session.send(start(3, snapshot));
      var first = object(session.reply(3), "result");
      String job = ((JsonString) first.members().get("job")).value();
      session.through(message -> method(message, "ae/job/progress"));

      session.send(
          """
          {"jsonrpc":"2.0","method":"textDocument/didSave","params":{"textDocument":{"uri":"%s"}}}
          """
              .formatted(uri));
      var saved = binding(session, initial.number(), 4);
      assertTrue(saved.number() > initial.number());
      assertEquals(initial.elements(), saved.elements());

      session.send(start(5, snapshot));
      // The unknown job is answered on the same reader after it has handled the repeat.
      session.send(request(6, "ae/job/result", "{\"job\":\"" + "0".repeat(64) + "\"}"));
      var beforeRelease = session.through(message -> response(message, 6));
      assertEquals(
          new JsonString("Unknown job"),
          object(beforeRelease.getLast(), "error").members().get("message"));
      var joined = beforeRelease.stream().filter(message -> response(message, 5)).findFirst();
      Files.delete(hold);

      var second = joined.isPresent() ? joined.orElseThrow() : session.reply(5);
      assertEquals(first, object(second, "result"));
      // Listing runs on the authoring executor after any rerun queued by the reader.
      session.send("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ae/job/list\"}");
      object(session.reply(7), "result");
      var registrations =
          WorkerTestWire.registrationsBeforeReply(session.transcript.toByteArray(), 7);
      assertTrue(
          joined.isPresent(),
          () -> "repeat waited for the solver; registrations: " + registrations);
      assertEquals(List.of(job), registrations);
    } finally {
      Files.deleteIfExists(hold);
    }
  }

  private Binding openTrack(Session session, String uri) throws Exception {
    session.send(
        request(
            1,
            "initialize",
            """
            {"rootUri":"%s","capabilities":{"experimental":{"ae":{"status":true}}}}
            """
                .formatted(site.toUri())));
    session.reply(1);
    session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
    session.send(
        """
        {"jsonrpc":"2.0","method":"textDocument/didOpen","params":{"textDocument":{
          "uri":"%s","languageId":"ae","version":1,"text":%s}}}
        """
            .formatted(
                uri,
                new String(CanonicalJson.write(new JsonString(SOURCE)), StandardCharsets.UTF_8)));
    return binding(session, 0, 2);
  }

  /// Observes the published compile number and the elements of its retained snapshot.
  private record Binding(long number, JsonObject elements) {}

  /// A status with the open version can only follow acknowledgment of the numbered checkpoint.
  private static Binding binding(Session session, long after, long requestId) throws Exception {
    var ready =
        session
            .through(message -> {
              if (!method(message, "ae/status")) return false;
              var status = object(message, "params");
              return compile(status) > after
                  && new JsonInteger(1)
                      .equals(object(status, "versions").members().get("track.ae"));
            })
            .getLast();
    session.send(
        """
        {"jsonrpc":"2.0","id":%d,"method":"ae/elements"}
        """
            .formatted(requestId));
    return new Binding(
        compile(object(ready, "params")), object(session.reply(requestId), "result"));
  }

  private static long compile(JsonObject status) {
    return ((JsonInteger) status.members().get("compile")).value();
  }

  private static String start(long id, String snapshot) {
    return request(
        id,
        "ae/job/start",
        """
        {"component":"fixture.transport","solver":"route","target":{
          "path":"track.ae","snapshot":"%s","start":{"line":0,"character":0}}}
        """
            .formatted(snapshot));
  }

  private static String request(long id, String method, String params) {
    return """
    {"jsonrpc":"2.0","id":%d,"method":"%s","params":%s}
    """
        .formatted(id, method, params);
  }

  private static boolean method(JsonObject message, String method) {
    return new JsonString(method).equals(message.members().get("method"));
  }

  private static boolean response(JsonObject message, long id) {
    return new JsonInteger(id).equals(message.members().get("id"));
  }

  private static JsonObject object(JsonObject message, String member) {
    return assertInstanceOf(JsonObject.class, message.members().get(member), message::toString);
  }

  /// Runs the real front and children, recording the worker reports the front reads.
  private static final class Session implements AutoCloseable {
    private final WorkerTestWire.Pipe client = WorkerTestWire.pipe();
    private final WorkerTestWire.Pipe replies = WorkerTestWire.pipe();
    private final ByteArrayOutputStream transcript = new ByteArrayOutputStream();
    private final CompletableFuture<Integer> status;

    private Session(Path site) {
      var launcher = new ChildLauncher(site, EditorInputs.NONE);
      status =
          CompletableFuture.supplyAsync(
              () -> {
                try (OutputStream output = replies.output();
                    var errors = new PrintStream(OutputStream.nullOutputStream())) {
                  return ServeServer.run(
                      new ServeServer.Streams(client.input(), output, errors),
                      PROTOCOL,
                      role -> {
                        Process child = launcher.start(role);
                        return role == Launcher.Role.WORKER
                            ? new RecordedWorker(child, transcript)
                            : child;
                      },
                      site);
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              },
              Thread.ofVirtual()::start);
    }

    private void send(String body) throws IOException {
      PROTOCOL.write(client.output(), body.getBytes(StandardCharsets.UTF_8));
    }

    private JsonObject reply(long id) throws Exception {
      return through(message -> response(message, id)).getLast();
    }

    private List<JsonObject> through(Predicate<JsonObject> end) throws Exception {
      return CompletableFuture.supplyAsync(() -> readThrough(end), Thread.ofVirtual()::start)
          .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private List<JsonObject> readThrough(Predicate<JsonObject> end) {
      var messages = new ArrayList<JsonObject>();
      try {
        for (var frame = PROTOCOL.read(replies.input());
            frame.isPresent();
            frame = PROTOCOL.read(replies.input())) {
          var accepted = (ReadResult.Accepted) CanonicalJson.readValue(frame.orElseThrow());
          var message = (JsonObject) accepted.value();
          messages.add(message);
          if (end.test(message)) return messages;
        }
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
      throw new AssertionError("serve output ended after " + messages);
    }

    @Override
    public void close() throws IOException {
      try (InputStream _ = replies.input()) {
        client.output().close();
        status.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted while ending serve", failure);
      } catch (ExecutionException | TimeoutException failure) {
        throw new IOException("serve did not finish", failure);
      }
    }
  }

  /// Records the worker's pipe without changing what the front reads or when the worker exits.
  private static final class RecordedWorker extends Process {
    private final Process child;
    private final InputStream reports;

    private RecordedWorker(Process child, ByteArrayOutputStream transcript) {
      this.child = child;
      reports =
          new FilterInputStream(child.getInputStream()) {
            @Override
            public int read() throws IOException {
              int value = super.read();
              if (value >= 0) transcript.write(value);
              return value;
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
              int read = super.read(bytes, offset, length);
              if (read > 0) transcript.write(bytes, offset, read);
              return read;
            }
          };
    }

    @Override
    public InputStream getInputStream() {
      return reports;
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
      child.destroy();
    }

    @Override
    public Process destroyForcibly() {
      child.destroyForcibly();
      return this;
    }
  }
}
