package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Checks public examples against the schema independently of the server.
class ColumnProbeSchemaTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  @Test
  void wireExamplesAndConditionalFieldsFollowTheSchema() throws IOException {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var reading = ContractSchemas.load(repository, "serve-column-probe.schema.json");
    assertEquals(List.of(), reading.findings());
    var schema = reading.loaded().orElseThrow().schema();
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    var examples = Files.readAllLines(fixtures.resolve("serve/probe-columns/cases.jsonl"));
    assertFalse(examples.isEmpty());
    for (String line : examples) {
      var example = JSON.readTree(line);
      var params = example.path("request").path("params");
      assertEquals(List.of(), List.copyOf(schema.validate(params)), params::toString);
      var result = example.path("response").get("result");
      if (result != null) {
        assertEquals(List.of(), List.copyOf(schema.validate(result)), result::toString);
        assertEquals(params.path("snapshot"), result.path("snapshot"));
        assertEquals(params.path("registry"), result.path("registry"));
      }
    }

    var example = JSON.readTree(examples.getFirst());
    var params = (ObjectNode) example.path("request").path("params");
    params.put("snapshot", params.path("snapshot").asString() + "\n");
    assertFalse(schema.validate(params).isEmpty());

    var result = (ObjectNode) example.path("response").path("result");
    var first = (ObjectNode) result.path("columns").path(0);
    first.put("status", "unknown");
    assertFalse(schema.validate(result).isEmpty());
    first.remove("y");
    assertFalse(schema.validate(result).isEmpty());
    first.remove("block");
    assertTrue(schema.validate(result).isEmpty());
    first.put("status", "sturdy");
    assertFalse(schema.validate(result).isEmpty());
    first.put("y", 0);
    assertFalse(schema.validate(result).isEmpty());
    first.put("block", "minecraft:stone");
    assertTrue(schema.validate(result).isEmpty());
    first.put("extra", true);
    assertFalse(schema.validate(result).isEmpty());
  }

  @Test
  void coordinatesAndObservedHeightHaveSignedLongBounds() throws IOException {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var schema =
        ContractSchemas.load(repository, "serve-column-probe.schema.json")
            .loaded()
            .orElseThrow()
            .schema();
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    var examples = Files.readAllLines(fixtures.resolve("serve/probe-columns/cases.jsonl"));
    var example = JSON.readTree(examples.getLast());

    var params = example.path("request").path("params");
    var column = (ObjectNode) params.path("columns").path(0);
    column.set("x", JSON.readTree("-9223372036854775809"));
    assertFalse(schema.validate(params).isEmpty());

    var result = example.path("response").path("result");
    var observed = (ObjectNode) result.path("columns").path(0);
    observed.set("y", JSON.readTree("9223372036854775808"));
    assertFalse(schema.validate(result).isEmpty());
  }
}
