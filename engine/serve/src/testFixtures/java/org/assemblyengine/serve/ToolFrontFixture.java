package org.assemblyengine.serve;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.serve.Launcher.Role;

/// Exercises gesture framing, readiness, job precedence and overlay validation through real
/// boundaries.
public final class ToolFrontFixture {
  private static final long BOUND = 1 << 20;
  private static final String JOB = "1".repeat(64);

  private ToolFrontFixture() {}

  /// The refusal condition the symbolic fixture asks the front to establish.
  public enum Condition {
    BEFORE_INITIALIZE,
    PENDING_JOB,
    JOB_RUNNING,
    NONE
  }

  /// Reads the actual message frames written by a worker, excluding its lifecycle controls.
  public static List<JsonObject> messages(byte[] bytes) throws IOException {
    var input = new ByteArrayInputStream(bytes);
    var messages = new ArrayList<JsonObject>();
    for (var frame = Frames.read(input, BOUND);
        frame.isPresent();
        frame = Frames.read(input, BOUND)) {
      if (frame.orElseThrow() instanceof Frames.Message message) {
        messages.add(object(message.body()));
      }
    }
    return List.copyOf(messages);
  }

  /// Applies the same wire and mark checks as the router to a handle-bearing state.
  public static boolean overlay(byte[] state) {
    return CanonicalJson.readValue(state) instanceof ReadResult.Accepted(JsonObject value)
        && ToolOverlay.valid(value);
  }

  /// What reaches a client when the worker of a waiting tool request writes these bytes, its reply
  /// or a notification, which need not be a message the front can read.
  public static List<String> answered(String written) throws Exception {
    var front = Front.initialized(BOUND);
    try {
      front.send(Front.request("1", "ae/tool/range", "{\"session\":\"1\"}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.write(written.getBytes(StandardCharsets.UTF_8));
      // A message that passes is the one message; a refused one fails the request and is announced.
      return front.await(1).getFirst().equals(written) ? front.waiting() : front.await(2);
    } finally {
      front.router.finish();
    }
  }

  /// What waits for a client that reads nothing while its worker sends these previews.
  public static List<String> unread(List<String> previews) throws Exception {
    var front = Front.initialized(BOUND);
    try {
      front.send(Front.request("1", "ae/tool/begin", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.channel().toolOpened("1");
      front.reply(worker, Front.result("1", "{}"));
      front.read();

      // The response after the previews shows that the front has routed all of them.
      front.send(Front.request("2", "ae/tool/range", "{\"session\":\"1\"}"));
      front.take(worker);
      for (String preview : previews) {
        worker.write(preview.getBytes(StandardCharsets.UTF_8));
      }
      String last = Front.result("2", "null");
      front.reply(worker, last);
      List<String> waiting = front.awaitLast(last);
      return List.copyOf(waiting.subList(0, waiting.size() - 1));
    } finally {
      front.router.finish();
    }
  }

  /// Whether the router would pass on this message of a worker.
  public static boolean passes(byte[] message) {
    return Messages.sent(message).filter(ToolOverlay::valid).isPresent();
  }

  /// Returns the front's actual refusal, translating the fixture's symbolic job id only.
  public static JsonObject refusal(Path site, String method, String params, Condition condition)
      throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front =
          condition == Condition.BEFORE_INITIALIZE
              ? new Front(BOUND, ledger)
              : Front.initialized(BOUND, ledger);
      try {
        if (condition == Condition.JOB_RUNNING || condition == Condition.PENDING_JOB) {
          front.send(Front.request("1", "ae/job/start", "{}"));
          var worker = front.worker();
          front.take(worker);
          front.take(worker);
          worker.channel().registerJob(new JsonInteger(1), JOB);
          front.reply(worker, Front.result("1", "{\"job\":\"" + JOB + "\"}"));
          front.read();
        }
        if (condition == Condition.PENDING_JOB) {
          front.send("not json");
          var compile = front.compile();
          front.take(compile);
          compile.channel().resynchronizationTakenWaiting();
          var _ = front.ask(compile);
          front.read();
          front.read();
        }
        front.send(Front.request("2", method, params));
        return object(front.read().replace(JOB, "1").getBytes(StandardCharsets.UTF_8));
      } finally {
        front.router.finish();
      }
    }
  }

  /// A well-framed placement notification is ignored rather than starting a worker.
  public static boolean ignoresPlacementNotification(String params) throws Exception {
    var front = Front.initialized(BOUND);
    try {
      front.send(Front.notification("ae/tool/gesture", params));
      return front.children.of(Role.WORKER).isEmpty() && front.waiting().isEmpty();
    } finally {
      front.router.finish();
    }
  }

  /// The client's error and stop notification for a failed gesture in an existing session.
  public record PlacementFailure(JsonObject response, JsonObject stopped) {}

  /// Stops a worker with an open tool session when its gesture callback fails.
  public static PlacementFailure placementFailure(String params) throws Exception {
    var front = Front.initialized(BOUND);
    try {
      front.send(Front.request("1", "ae/tool/begin", "{}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      worker.channel().toolOpened("1");
      front.reply(worker, Front.result("1", "{\"session\":\"1\",\"handles\":[],\"overlay\":[]}"));
      front.read();

      front.send(Front.request("2", "ae/tool/gesture", params));
      front.take(worker);
      worker.channel().toolFailed();
      JsonObject response = object(front.read().getBytes(StandardCharsets.UTF_8));
      JsonObject stopped = object(front.read().getBytes(StandardCharsets.UTF_8));
      if (!worker.destroyed()) {
        throw new AssertionError("failed placement worker survived");
      }
      return new PlacementFailure(response, stopped);
    } finally {
      front.router.finish();
    }
  }

  /// Observes worker failure and recovery without starting a replacement eagerly.
  public static JsonObject failure(String method, boolean malformedOverlay) throws Exception {
    var front = Front.initialized(BOUND);
    try {
      front.send(Front.request("1", "ae/tool/" + method, "{\"session\":\"1\"}"));
      var worker = front.worker();
      front.take(worker);
      front.take(worker);
      front.send(Front.request("2", "ae/tool/list", "{}"));
      if (malformedOverlay) {
        front.reply(
            worker,
            Front.result(
                "1",
                "{\"handles\":[],\"overlay\":[{\"type\":\"line\",\"points\":[],\"style\":\"guide\"}]}"));
      } else {
        worker.channel().toolFailed();
      }
      front.await(3);
      List<String> messages = front.waiting();
      if (!worker.destroyed()
          || messages.stream().anyMatch(message -> message.contains("\"edit\""))) {
        throw new AssertionError("failed worker survived or published an edit: " + messages);
      }
      // The stop notice is published during the exit callback, before its launch decision.
      synchronized (front.router) {
        if (front.children.of(Role.WORKER).size() != 1) {
          throw new AssertionError("worker recovery was eager");
        }
        front.send(Front.request("3", "ae/tool/list", "{}"));
      }
      var replacement = front.worker();
      front.take(replacement);
      front.take(replacement);
      if (replacement == worker || front.children.of(Role.WORKER).size() != 2) {
        throw new AssertionError("next request did not recover the worker");
      }
      return object(messages.getFirst().getBytes(StandardCharsets.UTF_8));
    } finally {
      front.router.finish();
    }
  }

  private static JsonObject object(byte[] bytes) {
    if (CanonicalJson.readValue(bytes) instanceof ReadResult.Accepted(JsonObject value)) {
      return value;
    }
    throw new AssertionError("the worker wrote unreadable JSON");
  }
}
