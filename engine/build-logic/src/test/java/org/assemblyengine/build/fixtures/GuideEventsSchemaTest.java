package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Holds the events that the fixtures of `ae guide` and `ae validate` state to their schema, so
/// that a program can rely on the schema alone.
class GuideEventsSchemaTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));

  @Test
  void everyFixtureEventMatchesTheSchema() throws Exception {
    var schema =
        ContractSchemas.load(ENGINE.getParent(), "guide-events.schema.json")
            .loaded()
            .orElseThrow()
            .schema();
    List<Path> cases;
    try (var entries = Files.list(ENGINE.resolve("conformance/fixtures/guide/cases"))) {
      cases = entries.filter(GuideEventsSchemaTest::printsEvents).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "no guide fixture prints events");
    for (Path directory : cases) {
      for (String line : Files.readAllLines(directory.resolve("stdout.txt"))) {
        var event = (ObjectNode) JSON.readTree(line);
        assertEquals(List.of(), schema.validate(event), directory.getFileName() + ": " + line);

        event.put("unexpected", true);
        assertFalse(schema.validate(event).isEmpty(), "an unknown field passes: " + line);
      }
    }
  }

  @Test
  void anExplainedFindingHasTheShapeThatSolveGivesIt() throws IOException {
    var guide = definitions("guide-events");
    var solve = definitions("solve-events");

    for (String name :
        List.of("explanation", "finding", "point", "sourcePlace", "sourcePosition", "steps")) {
      assertEquals(solve.path(name), guide.path(name), name);
    }
  }

  private static JsonNode definitions(String schema) throws IOException {
    return ContractSchemas.load(ENGINE.getParent(), schema + ".schema.json")
        .loaded()
        .orElseThrow()
        .document()
        .path("$defs");
  }

  private static boolean printsEvents(Path directory) {
    try {
      return Files.readAllLines(directory.resolve("command.txt")).getFirst().equals("--json");
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}
