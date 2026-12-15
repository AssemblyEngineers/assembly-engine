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

/// Exercises the saved inputs through the packaged server before a compile can run.
class ColumnProbeConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String METHOD = "ae/scene/probeColumns";

  @TempDir Path site;

  @Test
  void answersSavedColumnProbesBeforeCompilation() throws Exception {
    installEvidence();
    var before = CaseFiles.read(site);
    var examples = CaseFiles.lines(FIXTURES.resolve("serve/probe-columns/cases.jsonl"));
    assertTrue(!examples.isEmpty());

    try (var server =
        LspRuntimeProcess.serve(Path.of(System.getProperty("assembly.engineDir")), site)) {
      var initialize = JSON.createObjectNode().put("method", "initialize");
      initialize.putObject("params").put("rootUri", site.toUri().toASCIIString());
      assertTrue(exchange(server, initialize, 0).has("result"));

      int id = 1;
      for (String line : examples) {
        var example = JSON.readTree(line);
        var request = (ObjectNode) example.get("request");
        var expected = envelope((ObjectNode) example.get("response"), id);
        assertEquals(expected, exchange(server, request, id++), request::toString);
      }

      var params = (ObjectNode) JSON.readTree(examples.getFirst()).path("request").path("params");
      verifyInclusiveLimits(server, params, id++);
      id = verifyInvalidParams(server, params, id);
      assertEquals(
          envelope(JSON.createObjectNode().putNull("result"), id),
          exchange(server, JSON.createObjectNode().put("method", "shutdown"), id));
      server.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      server.requireExit(0);
    }

    CaseFiles.assertSameFiles(before, CaseFiles.read(site));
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
    return JSON.readTree(server.read().orElseThrow());
  }

  private static ObjectNode envelope(ObjectNode body, int id) {
    return body.put("jsonrpc", "2.0").put("id", id);
  }

  private void installEvidence() throws IOException {
    Files.copy(FIXTURES.resolve("plan-directory/one-box/site.ae"), site.resolve("site.ae"));
    var pool = FIXTURES.resolve("query/pool");
    CaseFiles.copy(pool.resolve("snapshots"), site.resolve(".ae/snapshots"));
    CaseFiles.copy(pool.resolve("manifests"), site.resolve(".ae/manifests"));
    copyStoredCase("snapshot-double-slab", "snapshots");
    copyStoredCase("registry-sturdy", "registry");
    copyStoredCase("registry-no-traits", "registry");
    for (String line : CaseFiles.lines(FIXTURES.resolve("serve/probe-columns/snapshots.jsonl"))) {
      byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
      String name = Fingerprint.of(bytes).digits() + ".json";
      Files.write(site.resolve(".ae/snapshots").resolve(name), bytes);
    }
  }

  private void copyStoredCase(String name, String kind) throws IOException {
    Path relative = Path.of(".ae", kind);
    CaseFiles.copy(
        FIXTURES.resolve("snapshot-store").resolve(name).resolve(relative), site.resolve(relative));
  }
}
