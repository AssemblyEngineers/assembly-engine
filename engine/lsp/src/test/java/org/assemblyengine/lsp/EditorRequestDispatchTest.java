package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that request validation and cancellation can reply before compilation starts.
class EditorRequestDispatchTest {
  @TempDir Path site;

  @Test
  void invalidParamsReplyWhileAValidRequestWaitsForInitialization() throws IOException {
    var input = new ByteArrayOutputStream();
    var client = new LspTransport(InputStream.nullInputStream(), input);
    var root = new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString())));
    client.write(request(1, "initialize", root));

    // Until the initialized notification arrives, a valid query waits for the first compile.
    var empty = new JsonObject(Map.of());
    client.write(request(2, "ae/workspace/settings", empty));
    var invalidMethods =
        List.of(
            "ae/status",
            "ae/elements",
            "ae/elementCells",
            "ae/workspace/members",
            "ae/workspace/settings",
            "ae/workspace/print",
            "textDocument/codeAction",
            "textDocument/references",
            "textDocument/formatting");
    int id = 3;
    for (String method : invalidMethods) {
      client.write(request(id++, method, JsonNull.NULL));
    }
    client.write(
        JsonRpc.notification("$/cancelRequest", new JsonObject(Map.of("id", new JsonInteger(2)))));
    client.write(request(id, "shutdown", empty));
    client.write(JsonRpc.notification("exit"));

    var output = new ByteArrayOutputStream();
    assertEquals(
        0, LspServer.run(new ByteArrayInputStream(input.toByteArray()), output, EditorInputs.NONE));
    var responses =
        new LspTransport(
            new ByteArrayInputStream(output.toByteArray()), OutputStream.nullOutputStream());
    assertEquals(
        JsonRpc.result(
            new JsonInteger(1),
            Initialize.result(
                SourcePositions.Encoding.UTF16, Initialize.RenamePreparation.UNSTATED)),
        read(responses));
    for (int invalidId = 3; invalidId < id; invalidId++) {
      assertEquals(
          JsonRpc.error(new JsonInteger(invalidId), -32602, "Invalid params"), read(responses));
    }
    assertEquals(JsonRpc.error(new JsonInteger(2), -32800, "Request cancelled"), read(responses));
    assertEquals(JsonRpc.result(new JsonInteger(id), JsonNull.NULL), read(responses));
    assertTrue(responses.read().isEmpty());
  }

  private static JsonValue read(LspTransport client) throws IOException {
    return assertInstanceOf(ReadResult.Accepted.class, client.read().orElseThrow().body()).value();
  }

  private static JsonObject request(int id, String method, JsonValue params) {
    return new JsonObject(
        Map.of(
            "jsonrpc", new JsonString("2.0"),
            "id", new JsonInteger(id),
            "method", new JsonString(method),
            "params", params));
  }
}
