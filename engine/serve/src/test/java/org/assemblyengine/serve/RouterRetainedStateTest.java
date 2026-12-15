package org.assemblyengine.serve;

import static org.assemblyengine.serve.Front.request;
import static org.assemblyengine.serve.RouterRestartTest.checkpoint;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.Test;

/// Reports through the child pipes must leave a usable checkpoint for the next compiler.
class RouterRetainedStateTest {
  private static final int QUEUE_BYTES = 8_192;

  @Test
  void aRegressingCompileReportCannotLowerTheReservedNumber() throws Exception {
    var front = Front.initialized(QUEUE_BYTES);
    try {
      var compiler = front.compile();
      var fields = new LinkedHashMap<>(checkpoint("bound").members());
      fields.put("compile", new JsonInteger(2));
      var bound = new JsonObject(fields);
      compiler.channel().prepareBound(2, "bound", bound);
      compiler.channel().compiled(2);
      compiler.channel().compiled(1);
      compiler.awaitOutputHandled();
      assertTrue(compiler.destroyed());
      assertTrue(front.read().contains("\"reason\":\"exited\""));

      var seed = restart(front);
      assertEquals(new JsonInteger(2), seed.members().get("compile"));
      assertEquals(bound, seed.members().get("retained"));
    } finally {
      front.router.finish();
    }
  }

  @Test
  void aLegacyBoundReportReservesItsNumberEvenWithoutTheCompiledReport() throws Exception {
    var front = Front.initialized(QUEUE_BYTES);
    try {
      var compiler = front.compile();
      var bound = checkpoint("legacy");
      compiler.channel().bound(2, "legacy", bound);
      compiler.exit();
      assertTrue(front.read().contains("\"reason\":\"exited\""));

      var seed = restart(front);
      assertEquals(new JsonInteger(2), seed.members().get("compile"));
      assertEquals(bound, seed.members().get("retained"));
    } finally {
      front.router.finish();
    }
  }

  @Test
  void aDuplicateResynchronizationAcknowledgmentCannotClearTheSeedOrConsumeTheNextInput()
      throws Exception {
    var front = Front.initialized(QUEUE_BYTES);
    try {
      var compiler = front.compile();
      compiler
          .channel()
          .accepted(
              new JsonObject(
                  Map.of(
                      "path", new JsonString("a.ae"),
                      "version", new JsonInteger(1),
                      "text", new JsonString(""))));
      front.send("first malformed body");
      assertEquals("unreadable", front.take(compiler));
      compiler.channel().resynchronizationTakenWaiting();
      front.send("second malformed body");
      compiler.channel().resynchronizationTakenDone();
      compiler.awaitOutputHandled();
      assertTrue(compiler.destroyed());

      assertEquals(
          new JsonArray(List.of(new JsonString("a.ae"))), restart(front).members().get("awaiting"));
      var replacement = front.compile();
      assertEquals("unreadable", front.take(replacement));
      replacement.channel().resynchronizationTakenWaiting();
      assertEquals("activate", front.take(replacement));
    } finally {
      front.router.finish();
    }
  }

  private static JsonObject restart(Front front) throws Exception {
    front.send(request("1", "textDocument/hover", "{}"));
    var begin = assertInstanceOf(Delivery.Begin.class, front.delivery(front.compile()));
    return assertInstanceOf(JsonObject.class, begin.seed());
  }
}
