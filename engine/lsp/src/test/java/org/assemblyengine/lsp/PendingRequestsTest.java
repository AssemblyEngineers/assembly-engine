package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.junit.jupiter.api.Test;

/// Tests exactly one response when completion and request cancellation race.
class PendingRequestsTest {
  @Test
  void cancellationWinsBeforeCompletionWithoutCancellingAnotherRequest() {
    var requests = new PendingRequests();
    var first = new JsonInteger(1);
    var second = new JsonInteger(2);
    var cancelled = requests.register(first).orElseThrow().response();
    var other = requests.register(second).orElseThrow().response();

    requests.cancel(first);
    requests.complete(first, JsonNull.NULL);
    requests.complete(second, JsonNull.NULL);

    assertEquals(JsonRpc.error(first, -32800, "Request cancelled"), cancelled.join());
    assertEquals(JsonRpc.result(second, JsonNull.NULL), other.join());
  }

  @Test
  void cancellationAfterCompletionOrForUnknownIdHasNoEffect() {
    var requests = new PendingRequests();
    var id = new JsonInteger(1);
    var response = requests.register(id).orElseThrow().response();

    assertTrue(requests.register(id).isEmpty());
    requests.complete(id, JsonNull.NULL);
    requests.cancel(id);
    requests.cancel(new JsonInteger(9));

    assertEquals(JsonRpc.result(id, JsonNull.NULL), response.join());
  }
}
