package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.build.fixtures.LspRuntimeProcess;
import org.assemblyengine.engine.WorldLayout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Compares the packaged server's framed replies with the public wire examples.
class RollbackComparisonConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  @TempDir Path site;

  @Test
  void savedEvidenceIsComparedBeforeCompilation() throws Exception {
    var cases = CaseFiles.lines(FIXTURES.resolve("serve/compare-rollback/cases.jsonl"));
    var compared = JSON.readTree(cases.getFirst()).path("response").path("result");
    installEvidence(compared.path("snapshot").asString());
    var before = CaseFiles.read(site);
    Path engine = Path.of(System.getProperty("assembly.engineDir"));

    try (var server = LspRuntimeProcess.serve(engine, site)) {
      var initialize = JSON.createObjectNode().put("method", "initialize");
      var layout = WorldLayout.open(site);
      initialize
          .putObject("params")
          .put("rootUri", layout.root().toRealPath().toUri().toASCIIString())
          .putObject("initializationOptions")
          .putObject("ae")
          .put("worldFormat", 2)
          .put("world", layout.world())
          .put("assembly", layout.assembly());
      server.sendAll(List.of(JSON.writeValueAsString(envelope(initialize, 0))));
      var reply = JSON.readTree(server.read().orElseThrow());
      assertTrue(reply.has("result"), reply::toString);

      // Withhold initialized so this request must work without any retained compile or publication.
      int id = 1;
      for (String line : cases) {
        var example = JSON.readTree(line);
        var request = envelope((ObjectNode) example.get("request"), id);
        var expected = envelope((ObjectNode) example.get("response"), id);
        server.sendAll(List.of(JSON.writeValueAsString(request)));
        assertEquals(expected, JSON.readTree(server.read().orElseThrow()));
        id++;
      }

      var shutdown = envelope(JSON.createObjectNode().put("method", "shutdown"), id);
      server.sendAll(List.of(JSON.writeValueAsString(shutdown)));
      assertEquals(
          envelope(JSON.createObjectNode().putNull("result"), id),
          JSON.readTree(server.read().orElseThrow()));
      server.sendAll(List.of("{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"));
      server.requireExit(0);
    }
    CaseFiles.assertSameFiles(before, CaseFiles.read(site));
  }

  private void installEvidence(String snapshot) throws IOException {
    Files.copy(FIXTURES.resolve("plan-directory/one-box/site.ae"), site.resolve("site.ae"));
    Path stored = Files.createDirectories(site.resolve(".ae/snapshots"));
    String name = snapshot + ".json";
    Files.copy(FIXTURES.resolve("index/snapshots").resolve(name), stored.resolve(name));
    CaseFiles.copy(
        FIXTURES.resolve("receipt/live-rolled-back-left/receipts"), site.resolve("receipts"));
    WorldPlanCases.convert(site);
  }

  private static ObjectNode envelope(ObjectNode body, int id) {
    return body.put("jsonrpc", "2.0").put("id", id);
  }
}
