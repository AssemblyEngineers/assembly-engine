package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.move;
import static org.assemblyengine.serve.Front.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// The worker's list readiness and staged operation refusals for captured loads.
class WorkerTest {
  private static final int WORKER_TIMEOUT_SECONDS = 30;

  private static final String TARGET =
      "\"target\":{\"path\":\"ends.ae\",\"start\":{\"character\":0,\"line\":0}}";

  private final TestPipe toWorker = new TestPipe();
  private final TestPipe fromWorker = new TestPipe();
  private final OutputStream front = toWorker.output();
  private final InputStream answers = fromWorker.input();
  private final CompletableFuture<Integer> status =
      CompletableFuture.supplyAsync(
          () -> {
            try {
              return Worker.run(
                  new ChildChannel(toWorker.input(), fromWorker.output()),
                  (load, member) ->
                      new JsonArray(
                          load.uses().contains("fixture.gate")
                              ? List.of(
                                  new JsonObject(
                                      Map.of(
                                          "component", new JsonString("fixture.gate"),
                                          "name",
                                              new JsonString(
                                                  member.equals("tools") ? "drag" : "profile"))))
                              : List.of()));
            } catch (IOException failure) {
              throw new IllegalStateException(failure);
            }
          },
          Front.OWN_THREAD);

  @AfterEach
  void closeThePipe() throws Exception {
    toWorker.close();
    int ended = Front.within(status::get);
    assertEquals(0, ended);
  }

  private void retained(String snapshot) throws IOException {
    Frames.writeControl(
        front,
        Controls.retained(
            new Delivery.Retained(
                Optional.ofNullable(snapshot),
                false,
                Optional.of(new Delivery.Load(Map.of(), List.of(), java.util.List.of())))));
  }

  /// The worker hears the retained snapshot, if any, and whether a compile of the current inputs
  /// may run.
  private void hear(Delivery.Retained retained) throws IOException {
    Frames.writeControl(front, Controls.retained(retained));
  }

  @Test
  void asynchronousListFailureEndsTheWorker() throws Exception {
    var requests = new TestPipe();
    var responses = new TestPipe();
    var uncaught = new CompletableFuture<Throwable>();
    var authoring =
        Thread.ofPlatform().uncaughtExceptionHandler((_, error) -> uncaught.complete(error));
    try (var executor = Executors.newSingleThreadExecutor(authoring.factory())) {
      var ended =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return Worker.run(
                      new ChildChannel(requests.input(), responses.output()),
                      (load, member) -> {
                        throw new IOException("list failed");
                      },
                      (channel, message, retained) -> {},
                      (channel, message, retained) -> {},
                      executor);
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              },
              Front.OWN_THREAD);
      Frames.writeControl(
          requests.output(),
          Controls.retained(
              new Delivery.Retained(
                  Optional.of("snapshot"),
                  false,
                  Optional.of(new Delivery.Load(Map.of(), List.of(), java.util.List.of())))));
      Frames.writeMessage(
          requests.output(), request("41", "ae/job/list", "").getBytes(StandardCharsets.UTF_8));
      var stopped =
          assertThrows(
              ExecutionException.class, () -> ended.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      assertInstanceOf(UncheckedIOException.class, stopped.getCause());
      var failure =
          assertInstanceOf(
              UncheckedIOException.class, uncaught.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS));
      assertEquals("list failed", failure.getCause().getMessage());
    } finally {
      requests.close();
      responses.close();
    }
  }

  @Test
  void aBlockedCompileRefusesABeginAScratchAndAStartAfterTheirParametersAndBeforeTheSnapshot()
      throws Exception {
    String begin = "\"component\":\"fixture.gate\",\"tool\":\"drag\",";
    String scratch = begin + "\"path\":\"ends.ae\",\"kind\":\"abutment\",\"name\":\"n\"";
    String stopped =
        "{\"error\":{\"code\":-32803,\"data\":{\"reason\":\"time_limit\"},\"message\":\"Compile stopped\"},\"id\":";
    hear(new Delivery.Retained(Optional.empty(), true, Optional.empty()));

    // Parameters come first, then the block, before a snapshot that is none or another.
    assertEquals(
        error("1", -32602, "Invalid params"),
        answer(request("1", "ae/tool/begin", "{\"component\":\"fixture.gate\"," + TARGET + "}")));
    assertEquals(
        stopped + "2,\"jsonrpc\":\"2.0\"}",
        answer(request("2", "ae/tool/begin", "{" + begin + TARGET + "}")));
    hear(new Delivery.Retained(Optional.of("abc"), true, Optional.empty()));
    assertEquals(
        stopped + "3,\"jsonrpc\":\"2.0\"}",
        answer(request("3", "ae/tool/scratch", "{" + scratch + ",\"snapshot\":\"def\"}")));
    assertEquals(
        stopped + "4,\"jsonrpc\":\"2.0\"}",
        answer(
            request(
                "4",
                "ae/job/start",
                "{\"component\":\"fixture.gate\",\"solver\":\"profile\"," + TARGET + "}")));
    retained("abc");
    assertEquals(
        unknown("5", "Unknown tool", "tool", "drag"),
        answer(request("5", "ae/tool/begin", "{" + begin + TARGET + "}")));
  }

  @Test
  void aSurveyStartIsRefusedInTheOrderOfASolveAndSurveysAreListedOnlyWhenThereAreAny()
      throws Exception {
    String params =
        "{\"boxes\":[{\"max\":[0,0,0],\"min\":[0,0,0]}],\"component\":\"fixture.gate\","
            + "\"path\":\"ends.ae\",\"settings\":{},\"survey\":";
    String profile = params + "\"profile\"}";
    hear(new Delivery.Retained(Optional.empty(), true, Optional.empty()));
    assertEquals(
        error("1", -32602, "Invalid params"),
        answer(request("1", "ae/job/start", "{\"survey\":\"profile\"}")));
    assertEquals(
        "{\"error\":{\"code\":-32803,\"data\":{\"reason\":\"time_limit\"},"
            + "\"message\":\"Compile stopped\"},\"id\":2,\"jsonrpc\":\"2.0\"}",
        answer(request("2", "ae/job/start", profile)));
    hear(new Delivery.Retained(Optional.of("abc"), false, Optional.empty()));
    assertEquals(
        error("3", -32801, "Content modified"), answer(request("3", "ae/job/start", profile)));
    hear(
        new Delivery.Retained(
            Optional.of("abc"),
            false,
            Optional.of(
                new Delivery.Load(Map.of(), List.of("fixture.gate"), java.util.List.of()))));
    assertEquals(
        error("4", -32601, "Method not found"), answer(request("4", "ae/job/start", profile)));
    assertEquals(
        unknown("5", "Unknown survey", "survey", "other"),
        answer(request("5", "ae/job/start", params + "\"other\"}")));
    String entry = "[{\"component\":\"fixture.gate\",\"name\":\"profile\"}]";
    assertEquals(
        "{\"id\":6,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":"
            + entry
            + ",\"surveys\":"
            + entry
            + "}}",
        answer(request("6", "ae/job/list", "")));
  }

  /// Sends a message and returns the worker's next message, skipping its asks for input.
  private String answer(String message) throws Exception {
    Frames.writeMessage(front, message.getBytes(StandardCharsets.UTF_8));
    return Front.within(() -> {
      while (true) {
        if (Frames.read(answers, Long.MAX_VALUE).orElseThrow() instanceof Frames.Message reply) {
          return new String(reply.body(), StandardCharsets.UTF_8);
        }
      }
    });
  }

  private static String error(String id, int code, String message) {
    return "{\"error\":{\"code\":"
        + code
        + ",\"message\":\""
        + message
        + "\"},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  private static String unknown(String id, String message, String member, String name) {
    return "{\"error\":{\"code\":-32602,\"data\":{\""
        + member
        + "\":\""
        + name
        + "\"},\"message\":\""
        + message
        + "\"},\"id\":"
        + id
        + ",\"jsonrpc\":\"2.0\"}";
  }

  @Test
  void itListsNoToolAndNoSolverAndRefusesParametersToAList() throws Exception {
    assertEquals(error("0", -32801, "Content modified"), answer(request("0", "ae/tool/list", "")));
    assertEquals(error("9", -32602, "Invalid params"), answer(request("9", "ae/job/list", "{}")));
    retained("abc");
    assertEquals(
        "{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":{\"tools\":[]}}",
        answer(request("1", "ae/tool/list", "")));
    assertEquals(
        "{\"id\":2,\"jsonrpc\":\"2.0\",\"result\":{\"jobs\":[]}}",
        answer(request("2", "ae/job/list", "")));
    assertEquals(error("3", -32602, "Invalid params"), answer(request("3", "ae/tool/list", "{}")));
  }

  @Test
  void aSessionOrAJobItNamesIsUnknownAndAMoveGetsNothing() throws Exception {
    for (String method :
        new String[] {"ae/tool/insert", "ae/tool/remove", "ae/tool/commit", "ae/tool/cancel"}) {
      assertEquals(
          unknown("1", "Unknown session", "session", "4"),
          answer(request("1", method, "{\"session\":\"4\"}")));
    }
    for (String method : new String[] {"ae/job/cancel", "ae/job/result", "ae/job/discard"}) {
      assertEquals(
          unknown("2", "Unknown job", "job", "ab"),
          answer(request("2", method, "{\"job\":\"ab\"}")));
    }

    Frames.writeMessage(front, move("4", "corner", 0).getBytes(StandardCharsets.UTF_8));
    assertEquals(
        error("3", -32602, "Invalid params"),
        answer(request("3", "ae/tool/commit", "{\"session\":4}")));
    assertEquals(error("5", -32601, "Method not found"), answer(request("5", "ae/tool/other", "")));
  }

  @Test
  void aBeginIsRefusedByItsParametersThenByTheSnapshotThenByItsTool() throws Exception {
    String named = "\"component\":\"fixture.gate\",\"tool\":\"drag\",";

    assertEquals(
        error("1", -32602, "Invalid params"),
        answer(request("1", "ae/tool/begin", "{\"component\":\"fixture.gate\"," + TARGET + "}")));
    assertEquals(
        error("2", -32801, "Content modified"),
        answer(request("2", "ae/tool/begin", "{" + named + TARGET + "}")));
    retained("abc");
    assertEquals(
        error("3", -32801, "Content modified"),
        answer(
            request(
                "3",
                "ae/tool/begin",
                "{"
                    + named
                    + "\"target\":{\"path\":\"ends.ae\",\"snapshot\":\"def\",\"start\":{\"character\":0,\"line\":0}}}")));
    assertEquals(
        error("4", -32602, "Invalid params"),
        answer(
            request(
                "4",
                "ae/tool/begin",
                "{"
                    + named
                    + "\"target\":{\"path\":\"ends.ae\",\"snapshot\":5,\"start\":{\"character\":0,\"line\":0}}}")));
    assertEquals(
        error("5", -32602, "Invalid params"),
        answer(
            request(
                "5",
                "ae/tool/begin",
                "{"
                    + named
                    + "\"target\":{\"path\":\"ends.ae\",\"start\":{\"character\":-1,\"line\":0}}}")));
    assertEquals(
        unknown("6", "Unknown tool", "tool", "drag"),
        answer(request("6", "ae/tool/begin", "{" + named + TARGET + "}")));
    assertEquals(
        unknown("7", "Unknown tool", "tool", "drag"),
        answer(
            request(
                "7",
                "ae/tool/begin",
                "{"
                    + named
                    + "\"target\":{\"path\":\"ends.ae\",\"snapshot\":\"abc\",\"start\":{\"character\":0,\"line\":0}}}")));
  }

  @Test
  void aScratchNamesItsFileKindAndNameAndAStartItsSolver() throws Exception {
    retained("abc");
    String scratch =
        "\"component\":\"fixture.gate\",\"tool\":\"drag\",\"path\":\"ends.ae\",\"kind\":\"abutment\"";

    assertEquals(
        error("1", -32602, "Invalid params"),
        answer(request("1", "ae/tool/scratch", "{" + scratch + "}")));
    assertEquals(
        error("2", -32801, "Content modified"),
        answer(
            request(
                "2", "ae/tool/scratch", "{" + scratch + ",\"name\":\"n\",\"snapshot\":\"x\"}")));
    assertEquals(
        unknown("3", "Unknown tool", "tool", "drag"),
        answer(request("3", "ae/tool/scratch", "{" + scratch + ",\"name\":\"n\"}")));
    assertEquals(
        error("4", -32602, "Invalid params"),
        answer(
            request(
                "4", "ae/job/start", "{\"component\":\"fixture.gate\",\"solver\":\"profile\"}")));
    assertEquals(
        unknown("5", "Unknown solver", "solver", "profile"),
        answer(
            request(
                "5",
                "ae/job/start",
                "{\"component\":\"fixture.gate\",\"solver\":\"profile\"," + TARGET + "}")));
  }

  @Test
  void registeredOperationsStopAtTheStagedBoundaryAndUnknownLoadsStayUnknown() throws Exception {
    String tool = "\"component\":\"fixture.gate\",\"tool\":\"drag\",";
    String scratch = tool + "\"path\":\"ends.ae\",\"kind\":\"absent\",\"name\":\"n\"";
    String solver = "\"component\":\"fixture.gate\",\"solver\":\"profile\",";
    hear(new Delivery.Retained(Optional.of("abc"), false, Optional.empty()));
    assertEquals(
        error("1", -32801, "Content modified"),
        answer(request("1", "ae/tool/begin", "{" + tool + TARGET + "}")));
    assertEquals(
        error("2", -32801, "Content modified"),
        answer(request("2", "ae/tool/scratch", "{" + scratch + "}")));
    assertEquals(
        error("3", -32801, "Content modified"),
        answer(request("3", "ae/job/start", "{" + solver + TARGET + "}")));
    hear(
        new Delivery.Retained(
            Optional.of("abc"),
            false,
            Optional.of(
                new Delivery.Load(Map.of(), List.of("fixture.gate"), java.util.List.of()))));
    assertEquals(
        error("4", -32601, "Method not found"),
        answer(request("4", "ae/tool/begin", "{" + tool + TARGET + "}")));
    assertEquals(
        error("5", -32601, "Method not found"),
        answer(request("5", "ae/tool/scratch", "{" + scratch + "}")));
    assertEquals(
        error("6", -32601, "Method not found"),
        answer(request("6", "ae/job/start", "{" + solver + TARGET + "}")));
    assertEquals(
        unknown("7", "Unknown tool", "tool", "other"),
        answer(
            request(
                "7",
                "ae/tool/begin",
                "{\"component\":\"fixture.gate\",\"tool\":\"other\"," + TARGET + "}")));
  }
}
