package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.build.fixtures.FixtureWorld;
import org.assemblyengine.build.fixtures.LspRuntimeProcess;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.lsp.SourcePositions.Position;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Verifies that a horizontal edit round-trips through packaged serve as ordinary XYZ source.
final class PositionsFootprintReplay {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String DESIGN = "bay/terrain.ae";

  private PositionsFootprintReplay() {}

  static void verify(Path site, Path fixture) throws Exception {
    var expected = JSON.readTree(Files.readString(fixture));
    var engine = Path.of(System.getProperty("assembly.engineDir"));
    site = site.toRealPath();
    String world = FixtureWorld.stage(site);
    var path = site.resolve(DESIGN);
    var target = JSON.createObjectNode().put("path", DESIGN);
    target.putObject("start").put("line", 0).put("character", 0);

    try (var server = LspRuntimeProcess.serve(engine, site)) {
      var initialize = JSON.createObjectNode().put("rootUri", site.toUri().toString());
      initialize
          .putObject("initializationOptions")
          .putObject("ae")
          .put("worldFormat", 2)
          .put("world", world)
          .put("assembly", "bay");
      initialize
          .putObject("capabilities")
          .putObject("general")
          .putArray("positionEncodings")
          .add("utf-32");
      assertEquals(
          "utf-32",
          request(server, 1, "initialize", initialize)
              .at("/capabilities/positionEncoding")
              .asString());
      notify(server, "initialized", JSON.createObjectNode());

      var initial = request(server, 2, "ae/workspace/members", target);
      assertFalse(initial.required("stale").asBoolean());
      for (String name : List.of("points", "trail", "outline")) {
        assertEquals(expected.required(name), presentation(initial, name), name);
      }

      String source = Files.readString(path);
      var edit = expected.required("edit");
      String edited = print(server, target, edit, initial, source);
      assertEquals(source, Files.readString(path), "print must leave the source on disk");
      open(server, path, edited);

      var rebound = request(server, 5, "ae/workspace/members", target);
      assertFalse(rebound.required("stale").asBoolean());
      assertEquals(edit.required("value"), presentation(rebound, "points").required("value"));
      assertEquals(expected.required("trail"), presentation(rebound, "trail"));
      request(server, 6, "shutdown", JSON.createObjectNode());
      server.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      server.requireExit(0);
    }
  }

  private static String print(
      LspRuntimeProcess server, JsonNode target, JsonNode edit, JsonNode initial, String source)
      throws Exception {
    var params = JSON.createObjectNode().put("member", "points");
    params.set("target", target);
    params.set("snapshot", initial.required("snapshot"));
    params.set("value", edit.required("value"));
    var printed = request(server, 3, "ae/workspace/print", params);
    assertEquals(edit.required("text"), printed.required("text"));

    params.put("member", "trail");
    assertEquals(
        printed.required("text"),
        request(server, 4, "ae/workspace/print", params).required("text"));

    var replacement =
        printed
            .required("edit")
            .required("documentChanges")
            .required(0)
            .required("edits")
            .required(0);
    var range = replacement.required("range");
    var positions = new SourcePositions(source, Encoding.UTF32);
    int start = offset(positions, range.required("start"));
    int end = offset(positions, range.required("end"));
    return source.substring(0, start)
        + replacement.required("newText").asString()
        + source.substring(end);
  }

  private static int offset(SourcePositions positions, JsonNode point) {
    return positions
        .offsetAt(new Position(point.required("line").asInt(), point.required("character").asInt()))
        .orElseThrow();
  }

  private static JsonNode presentation(JsonNode reply, String name) {
    for (JsonNode member : reply.required("members")) {
      if (!name.equals(member.required("name").asString())) continue;
      var result = JSON.createObjectNode();
      for (String key : List.of("type", "value", "footprint", "closedWhen")) {
        if (member.has(key)) result.set(key, member.required(key));
      }
      return result;
    }
    throw new AssertionError("no descriptor for " + name);
  }

  private static void open(LspRuntimeProcess server, Path path, String text) throws Exception {
    var params = JSON.createObjectNode();
    params
        .putObject("textDocument")
        .put("uri", path.toUri().toString())
        .put("languageId", "ae")
        .put("version", 1)
        .put("text", text);
    notify(server, "textDocument/didOpen", params);
  }

  private static void notify(LspRuntimeProcess server, String method, JsonNode params)
      throws Exception {
    var message = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", method);
    message.set("params", params);
    server.sendAll(List.of(JSON.writeValueAsString(message)));
  }

  private static JsonNode request(LspRuntimeProcess server, int id, String method, JsonNode params)
      throws Exception {
    var message = JSON.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
    message.set("params", params);
    server.sendAll(List.of(JSON.writeValueAsString(message)));
    while (true) {
      var reply = JSON.readTree(server.read().orElseThrow());
      if (!reply.has("id")) continue;
      assertEquals(id, reply.required("id").asInt(), reply::toString);
      assertFalse(reply.has("error"), reply::toString);
      return reply.required("result");
    }
  }
}
