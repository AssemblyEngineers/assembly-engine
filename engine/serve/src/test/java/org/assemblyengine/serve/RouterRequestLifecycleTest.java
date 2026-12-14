package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.notification;
import static org.assemblyengine.serve.Front.request;
import static org.assemblyengine.serve.Front.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises request ownership through the front and both child channels.
class RouterRequestLifecycleTest {
  private static final int BOUND = 1000;
  private static final Duration STALL = Duration.ofSeconds(30);

  @Test
  void anOutstandingIdCannotBeTakenByAnotherDestination() throws Exception {
    var front = Front.initialized(BOUND);
    try {
      var compile = front.compile();
      String hover = request("null", "textDocument/hover", "{}");
      String list = request("null", "ae/job/list", "");
      String cancel = notification("$/cancelRequest", "{\"id\":null}");
      front.send(hover);
      assertEquals(hover, front.take(compile));

      front.send(list);
      assertEquals(error("null", -32600, "Invalid Request"), front.read());
      assertTrue(front.children.of(Launcher.Role.WORKER).isEmpty());
      front.send(cancel);
      assertEquals(cancel, front.take(compile));
      compile.channel().send(Messages.error(JsonNull.NULL, -32800, "Request cancelled"));
      assertEquals(error("null", -32800, "Request cancelled"), front.read());

      front.send(list);
      var worker = front.worker();
      assertEquals("retained none", front.take(worker));
      assertEquals(list, front.take(worker));
      front.reply(compile, result("null", "false"));
      String marker = notification("ae/test", "");
      front.reply(compile, marker);
      assertEquals(marker, front.read());
      front.reply(worker, result("null", "[]"));
      assertEquals(result("null", "[]"), front.read());
    } finally {
      front.router.finish();
    }
  }

  @Test
  void replyingReleasesQueuedCancellationBytesBeforeAnIdIsReused() throws Exception {
    var front = Front.initialized(BOUND);
    try {
      var compile = front.compile();
      String hover = request("1", "textDocument/hover", "{}");
      front.send(hover);
      assertEquals(hover, front.take(compile));
      front.send(notification("$/cancelRequest", "{\"id\":1}"));
      front.reply(compile, result("1", "null"));
      assertEquals(result("1", "null"), front.read());

      String base = request("1", "textDocument/hover", "{\"pad\":\"\"}");
      String reused =
          request(
              "1", "textDocument/hover", "{\"pad\":\"" + "x".repeat(BOUND - base.length()) + "\"}");
      front.send(reused);
      assertEquals(reused, front.take(compile));
      assertFalse(compile.destroyed());
      front.reply(compile, result("1", "true"));
      assertEquals(result("1", "true"), front.read());
    } finally {
      front.router.finish();
    }
  }

  @Test
  void responsesForAnIdStillQueuedCannotReleaseItsJobStartBarrier() throws Exception {
    var front = Front.initialized(BOUND);
    try {
      String previous = request("1", "ae/job/list", "");
      front.send(previous);
      var worker = front.worker();
      front.take(worker);
      assertEquals(previous, front.take(worker));
      front.reply(worker, result("1", "[]"));
      assertEquals(result("1", "[]"), front.read());

      String start = request("1", "ae/job/start", "{}");
      front.send(start);
      front.reply(worker, result("1", "null"));
      front.reply(worker, result("1", "\"" + "x".repeat(BOUND) + "\""));
      String marker = notification("ae/test", "");
      front.reply(worker, marker);
      assertEquals(marker, front.read());
      front.send(request("2", "ae/tool/list", ""));
      assertEquals(
          "{\"error\":{\"code\":-32803,\"data\":{\"start\":1},\"message\":\"Job running\"},"
              + "\"id\":2,\"jsonrpc\":\"2.0\"}",
          front.read());
      assertEquals(start, front.take(worker));
      front.reply(worker, result("1", "null"));
      assertEquals(result("1", "null"), front.read());
    } finally {
      front.router.finish();
    }
  }

  @Test
  void cancellingAContextBeforeAnUnreadableBodyKeepsTheResyncBarrierReachable() throws Exception {
    var front = Front.initialized(BOUND);
    try {
      var compile = front.compile();
      front.send(request("1", "ae/setContext", "{}"));
      front.send("{");
      front.send(notification("$/cancelRequest", "{\"id\":1}"));
      assertEquals("unreadable", front.take(compile));
      compile.channel().resynchronizationTakenDone();
      String hover = request("2", "textDocument/hover", "{}");
      front.send(hover);
      assertEquals(hover, front.take(compile));

      String list = request("3", "ae/tool/list", "");
      front.send(list);
      assertEquals(1, front.children.of(Launcher.Role.WORKER).size());
      var worker = front.worker();
      front.take(worker);
      assertEquals(list, front.take(worker));
    } finally {
      front.router.finish();
    }
  }

  @Test
  void anOverflowThatDisconnectsTheClientDoesNotStartAReplacement() throws Exception {
    var front = Front.initialized(BOUND);
    try {
      var compile = front.compile();
      stallClient(front);
      front.send(request("1", "textDocument/hover", "\"" + "x".repeat(BOUND) + "\""));

      assertEquals(new Router.End(1, Router.Drain.DROP), front.router.end().join());
      assertEquals(List.of(compile), front.children.of(Launcher.Role.COMPILE));
      assertTrue(compile.destroyed());
    } finally {
      front.router.finish();
    }
  }

  @Test
  void disconnectFromAWorkerStopStillWaitsForTheRetiredChild() throws Exception {
    var front = Front.initialized(BOUND);
    front.send(request("1", "ae/job/list", ""));
    var worker = front.worker();
    worker.delayExit();
    try {
      front.take(worker);
      front.take(worker);
      stallClient(front);
      var finished = front.router.end().thenCompose(_ -> front.router.finishAsync());
      front.send(request("2", "ae/job/list", "\"" + "x".repeat(BOUND) + "\""));

      assertTrue(worker.destroyed());
      assertEquals(new Router.End(1, Router.Drain.DROP), front.router.end().join());
      assertFalse(finished.isDone());
      worker.releaseExit();
      Front.within(finished::get);
      assertEquals(List.of(worker), front.children.of(Launcher.Role.WORKER));
    } finally {
      worker.releaseExit();
      front.router.finish();
    }
  }

  @Test
  void unexpectedStorageFailureSettlesTheSessionAndTheExitFence(@TempDir Path site)
      throws Exception {
    var fault = new IllegalStateException("storage implementation failed");
    try (var ledger = JobLedger.open(site)) {
      var front =
          Front.initialized(
              BOUND,
              ledger,
              (_, _) -> {
                throw fault;
              });
      try {
        front.send(request("1", "ae/job/start", "{}"));
        var worker = front.worker();
        front.take(worker);
        front.take(worker);
        worker.report(Controls.jobRegister(new JsonInteger(1), "a".repeat(64)));

        var ended =
            assertThrows(
                ExecutionException.class, () -> front.router.end().get(5, TimeUnit.SECONDS));
        assertSame(fault, assertInstanceOf(IOException.class, ended.getCause()).getCause());
        assertTrue(front.waiting().isEmpty());
      } finally {
        var failed = assertThrows(CompletionException.class, front.router::finish);
        assertSame(fault, failed.getCause());
      }
    }
  }

  private static void stallClient(Front front) throws Exception {
    front.reply(front.compile(), notification("ae/test", "\"" + "x".repeat(940) + "\""));
    front.await(1);
    front.router.writing(front.client.progress());
    front.fire(STALL);
    assertTrue(front.client.stalled());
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
}
