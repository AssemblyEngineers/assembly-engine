package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Footprint facts are only available on the wire for the declared types and scopes.
class ServeMembersSchemaTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String EMPTY_REPLY =
      """
      {"compile":1,"snapshot":"%s","versions":{},"stale":false,
       "element":{"name":"hill","kind":"terrain","component":"fixture.terrain"},"members":[]}
      """
          .formatted("a".repeat(64));

  @ParameterizedTest
  @CsvSource({
    "BOX, true, true",
    "POSITIONS, true, true",
    "POSITIONS, false, false",
    "INTEGER, true, false",
    "CHOICE, true, false"
  })
  void memberFootprintsFollowTheDeclaredType(String type, boolean flag, boolean valid)
      throws Exception {
    assertValidity(member(type).put("footprint", flag), valid);
  }

  @ParameterizedTest
  @CsvSource({"BOX, true", "POSITIONS, false", "INTEGER, false"})
  void recordFieldFootprintsAreBoxes(String type, boolean valid) throws Exception {
    var rows = member("RECORDS");
    rows.putArray("fields")
        .addObject()
        .put("name", "area")
        .put("type", type)
        .putNull("words")
        .put("footprint", true);
    assertValidity(rows, valid);
  }

  private static ObjectNode member(String type) {
    return JSON.createObjectNode()
        .put("name", "area")
        .put("type", type)
        .put("presence", "optional")
        .putNull("words")
        .putNull("fields")
        .putNull("value")
        .putNull("range");
  }

  private static void assertValidity(JsonNode member, boolean valid) throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var reading = ContractSchemas.load(repository, "serve-members.schema.json");
    assertEquals(List.of(), reading.findings());
    var reply = (ObjectNode) JSON.readTree(EMPTY_REPLY);
    reply.putArray("members").add(member);
    var problems = reading.loaded().orElseThrow().schema().validate(reply);
    assertEquals(valid, problems.isEmpty(), problems::toString);
  }
}
