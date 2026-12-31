package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.build.fixtures.LspRuntimeProcess;
import org.assemblyengine.canonical.json.Fingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Exercises saved inputs through the packaged server without relying on a compile.
class ColumnProbeConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path PROBE_CASE = FIXTURES.resolve("serve/probe-columns");
  private static final String METHOD = "ae/scene/probeColumns";

  @TempDir Path site;

  @Test
  void answersSavedColumnProbesBeforeCompilation() throws Exception {
    installEvidence();
    var before = CaseFiles.read(site);
    var examples = CaseFiles.lines(PROBE_CASE.resolve("cases.jsonl"));
    assertTrue(!examples.isEmpty());

    try (var server =
        LspRuntimeProcess.serve(Path.of(System.getProperty("assembly.engineDir")), site)) {
      initialize(server);

      int id = 1;
      for (String line : examples) {
        var example = JSON.readTree(line);
        var request = (ObjectNode) example.get("request");
        var expected = envelope((ObjectNode) example.get("response"), id);
        assertEquals(expected, exchange(server, request, id++), request::toString);
      }

      var params = (ObjectNode) JSON.readTree(examples.getFirst()).path("request").path("params");
      verifyInclusiveLimits(server, params, id++);
      shutdown(server, verifyInvalidParams(server, params, id));
    }

    CaseFiles.assertSameFiles(before, CaseFiles.read(site));
  }

  @Test
  void anOutOfRangeFrameResynchronizesBuffersWithoutBlockingSavedProbes() throws Exception {
    installEvidence();
    var before = CaseFiles.read(site);
    var example = JSON.readTree(CaseFiles.lines(PROBE_CASE.resolve("cases.jsonl")).getFirst());

    try (var server =
        LspRuntimeProcess.serve(Path.of(System.getProperty("assembly.engineDir")), site)) {
      initialize(server);
      openUnsavedBuffer(server);
      server.sendAll(List.of(CaseFiles.text(PROBE_CASE.resolve("out-of-range-request.json"))));
      assertEquals(
          JSON.readTree(
              "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32700,\"message\":\"Parse error\"}}"),
          read(server));
      assertEquals(JSON.readTree("{\"jsonrpc\":\"2.0\",\"method\":\"ae/resync\"}"), read(server));

      // Confirm the open buffer still needs fresh text when the saved-input probe runs.
      var status = exchange(server, JSON.createObjectNode().put("method", "ae/status"), 1);
      assertEquals(-32801, status.path("error").path("code").asInt());
      assertEquals(
          envelope((ObjectNode) example.get("response"), 2),
          exchange(server, (ObjectNode) example.get("request"), 2));
      shutdown(server, 3);
    }

    CaseFiles.assertSameFiles(before, CaseFiles.read(site));
  }

  private void initialize(LspRuntimeProcess server) throws IOException, InterruptedException {
    var request = JSON.createObjectNode().put("method", "initialize");
    request
        .putObject("params")
        .put("rootUri", site.toUri().toASCIIString())
        .putObject("initializationOptions")
        .putObject("ae")
        .put("worldFormat", 2)
        .put("world", "hall")
        .put("assembly", "bay");
    assertTrue(exchange(server, request, 0).has("result"));
  }

  private void openUnsavedBuffer(LspRuntimeProcess server)
      throws IOException, InterruptedException {
    var uri = site.resolve("bay/assembly.ae").toUri().toString();
    var open = JSON.createObjectNode().put("jsonrpc", "2.0").put("method", "textDocument/didOpen");
    open.putObject("params")
        .putObject("textDocument")
        .put("uri", uri)
        .put("languageId", "ae")
        .put("version", 1)
        .put("text", "assembly bay {");
    server.sendAll(
        List.of("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\"}", JSON.writeValueAsString(open)));

    // The syntax finding confirms the overlay was accepted before we send the unreadable frame.
    JsonNode params;
    do {
      var notification = read(server);
      assertEquals("textDocument/publishDiagnostics", notification.path("method").asString());
      params = notification.path("params");
    } while (!params.has("version"));
    assertEquals(uri, params.path("uri").asString());
    assertEquals(1, params.path("version").asInt());
  }

  private static void shutdown(LspRuntimeProcess server, int id)
      throws IOException, InterruptedException {
    assertEquals(
        envelope(JSON.createObjectNode().putNull("result"), id),
        exchange(server, JSON.createObjectNode().put("method", "shutdown"), id));
    server.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
    server.requireExit(0);
  }

  private static void verifyInclusiveLimits(LspRuntimeProcess server, ObjectNode params, int id)
      throws IOException, InterruptedException {
    var boundary = params.deepCopy();
    var columns = boundary.putArray("columns");
    var blocks = boundary.putArray("blockIds");
    for (int i = 0; i < 16; i++) {
      columns.add(column(-496, 15));
      blocks.add("minecraft:stone");
    }
    var result = exchange(server, probe(boundary), id).get("result");
    assertEquals(16, result.path("columns").size());
    assertEquals(16, result.path("blocks").size());
    assertEquals("sturdy", result.path("columns").path(15).path("status").asString());
  }

  private static int verifyInvalidParams(LspRuntimeProcess server, ObjectNode params, int id)
      throws IOException, InterruptedException {
    // A malformed request must win over the stored-file finding for the absent digest.
    var absent = params.deepCopy().put("snapshot", "sha256:" + "0".repeat(64));
    var tooManyColumns = absent.deepCopy();
    var columns = tooManyColumns.putArray("columns");
    var tooManyBlocks = absent.deepCopy();
    var blocks = tooManyBlocks.putArray("blockIds");
    for (int i = 0; i < 17; i++) {
      columns.add(column(0, 0));
      blocks.add("minecraft:stone");
    }
    var noColumns = absent.deepCopy();
    noColumns.putArray("columns");
    var badBlock = absent.deepCopy();
    badBlock.putArray("blockIds").add("stone");
    var invalid =
        List.of(
            noColumns,
            tooManyColumns,
            tooManyBlocks,
            withColumn(absent, column(0, 512)),
            withColumn(absent, column(1, 0)),
            withColumn(absent, column(Long.MIN_VALUE, Long.MAX_VALUE)),
            withColumn(absent, column(Long.MAX_VALUE, Long.MIN_VALUE)),
            withColumn(absent, column(Long.MAX_VALUE - 512, Long.MAX_VALUE)),
            withColumn(absent, column(0, 0).put("height", 1)),
            params.deepCopy().put("snapshot", "sha256:be2a"),
            params.deepCopy().put("registry", params.path("registry").asString().substring(7)),
            badBlock);
    var error = JSON.createObjectNode().put("code", -32602).put("message", "Invalid params");
    for (ObjectNode value : invalid) {
      assertEquals(error, exchange(server, probe(value), id++).get("error"), value::toString);
    }
    return id;
  }

  private static ObjectNode column(long minY, long maxY) {
    return JSON.createObjectNode().put("x", 13).put("z", 13).put("minY", minY).put("maxY", maxY);
  }

  private static ObjectNode withColumn(ObjectNode params, ObjectNode column) {
    var request = params.deepCopy();
    request.putArray("columns").add(column);
    return request;
  }

  private static ObjectNode probe(ObjectNode params) {
    return JSON.createObjectNode().put("method", METHOD).set("params", params);
  }

  private static JsonNode exchange(LspRuntimeProcess server, ObjectNode request, int id)
      throws IOException, InterruptedException {
    server.sendAll(List.of(JSON.writeValueAsString(envelope(request, id))));
    return read(server);
  }

  private static JsonNode read(LspRuntimeProcess server) throws IOException, InterruptedException {
    return JSON.readTree(server.read().orElseThrow());
  }

  private static ObjectNode envelope(ObjectNode body, int id) {
    return body.put("jsonrpc", "2.0").put("id", id);
  }

  private void installEvidence() throws IOException {
    site = site.toRealPath();
    CaseFiles.world(site, "minecraft:overworld");
    var pool = FIXTURES.resolve("query/pool");
    CaseFiles.copy(pool.resolve("snapshots"), site.resolve(".ae-world/snapshots"));
    CaseFiles.copy(pool.resolve("manifests"), site.resolve(".ae-world/manifests"));
    copyStoredCase("snapshot-double-slab", "snapshots");
    copyStoredCase("registry-sturdy", "registry");
    copyStoredCase("registry-no-traits", "registry");
    for (String line : CaseFiles.lines(PROBE_CASE.resolve("snapshots.jsonl"))) {
      byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
      String name = Fingerprint.of(bytes).digits() + ".json";
      Files.write(site.resolve(".ae-world/snapshots").resolve(name), bytes);
    }
  }

  private void copyStoredCase(String name, String kind) throws IOException {
    Path relative = Path.of(".ae", kind);
    CaseFiles.copy(
        FIXTURES.resolve("snapshot-store").resolve(name).resolve(relative),
        site.resolve(".ae-world").resolve(kind));
  }
}
