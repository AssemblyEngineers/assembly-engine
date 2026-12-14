package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.Test;

/// Tests JSON-RPC request envelopes and response shapes.
class JsonRpcTest {
  @Test
  void distinguishesRequestsFromNotificationsAndIgnoresExtraMembers() {
    var request =
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "method",
                new JsonString("x"),
                "id",
                new JsonInteger(4),
                "extra",
                JsonBoolean.TRUE));
    var notification =
        new JsonObject(Map.of("jsonrpc", new JsonString("2.0"), "method", new JsonString("x")));

    assertEquals(
        new JsonRpc.Request(new JsonInteger(4), "x", Optional.empty()), JsonRpc.read(request));
    assertEquals(new JsonRpc.Notification("x", Optional.empty()), JsonRpc.read(notification));
  }

  @Test
  void rejectsMalformedEnvelopesAndRetainsNullRequestIds() {
    var badId =
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "method",
                new JsonString("x"),
                "id",
                JsonBoolean.TRUE));
    var nullId =
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "method",
                new JsonString("x"),
                "id",
                JsonNull.NULL));

    assertInstanceOf(JsonRpc.Invalid.class, JsonRpc.read(badId));
    assertInstanceOf(JsonRpc.Invalid.class, JsonRpc.read(JsonNull.NULL));
    assertEquals(new JsonRpc.Request(JsonNull.NULL, "x", Optional.empty()), JsonRpc.read(nullId));
    assertEquals(
        new JsonObject(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                JsonNull.NULL,
                "error",
                new JsonObject(
                    Map.of(
                        "code",
                        new JsonInteger(-32700),
                        "message",
                        new JsonString("Parse error"))))),
        JsonRpc.error(JsonNull.NULL, -32700, "Parse error"));
  }
}
