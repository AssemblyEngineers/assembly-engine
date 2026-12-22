package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Schema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Geometry keeps its written XYZ shape even when the declaration offers footprint editing.
class ServeMembersSchemaTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final String WRITTEN_RANGE =
      """
      {"start":{"line":1,"character":7},"end":{"line":1,"character":30}}
      """;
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
      throws IOException {
    assertValidity(member(type).put("footprint", flag), valid);
  }

  @ParameterizedTest
  @CsvSource({"BOX, true", "POSITIONS, false", "INTEGER, false"})
  void recordFieldFootprintsAreBoxes(String type, boolean valid) throws IOException {
    var rows = member("RECORDS");
    rows.putArray("fields")
        .addObject()
        .put("name", "area")
        .put("type", type)
        .putNull("words")
        .put("footprint", true);
    assertValidity(rows, valid);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          POSITIONS | true  | "trail" | false
          POSITIONS | true  | [[0,9223372036854775808,0]] | false
          POSITIONS | false | [[-9223372036854775809,0,0]] | false
          POSITIONS | true  | [[0,0,9223372036854775808]] | false
          POSITIONS | true  | [[0,1]] | false
          POSITIONS | false | {"min":[0,0,0],"max":[1,1,1]} | false
          BOX       | true  | [[0,0,0],[1,1,1]] | false
          BOX       | false | "area" | false
          BOX       | true  | {"min":[0,0,0]} | false
          BOX       | false | {"min":[0,-9223372036854775809,0],"max":[1,1,1]} | false
          POSITIONS | true  | [[-9223372036854775808,9223372036854775807,0],[0,-2,1]] | true
          POSITIONS | false | [[0,2,0],[1,6,0]] | true
          BOX       | true  | {"min":[0,-2,0],"max":[1,6,1]} | true
          BOX       | false | {"min":[0,0,0],"max":[1,9223372036854775807,1]} | true
          POSITIONS | true  | [] | true
          POSITIONS | false | null | true
          BOX       | true  | null | true
          """)
  void geometryValuesFollowTheDeclaredType(
      String type, boolean footprint, String value, boolean valid) throws IOException {
    ObjectNode member = member(type);
    if (footprint) {
      member.put("footprint", true);
    }
    JsonNode written = JSON.readTree(value);
    member.set("value", written);
    if (!written.isNull()) {
      member.set("range", JSON.readTree(WRITTEN_RANGE));
    }
    assertValidity(member, valid);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          ELEMENT   | optional | "plain_stone" | true
          ELEMENT   | optional | "fixture.looks:kits/plain.aekit" | false
          ELEMENT   | optional | 4 | false
          ELEMENT   | required | "plain_stone" | false
          ELEMENTS  | optional | "plain_stone" | false
          DATA_FILE | optional | "fixture.looks:kits/plain.aekit" | true
          DATA_FILE | optional | "kits/plain.aekit" | false
          DATA_FILE | optional | "plain_stone" | false
          DATA_FILE | required | "fixture.looks:kits/plain.aekit" | false
          BOX       | optional | "plain_stone" | false
          """)
  void anElementOrFileDefaultIsOfAnOptionalMemberOfItsType(
      String type, String presence, String named, boolean valid) throws IOException {
    ObjectNode member = member(type).put("presence", presence);
    member.set("default", JSON.readTree(named));
    assertValidity(member, valid);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          INTEGER   | 3 | true
          ELEMENT   | "plain_stone" | false
          DATA_FILE | "fixture.looks:kits/plain.aekit" | false
          """)
  void recordFieldsHaveNoElementOrFileDefault(String type, String named, boolean valid)
      throws IOException {
    var rows = member("RECORDS");
    ObjectNode field =
        rows.putArray("fields")
            .addObject()
            .put("name", "look")
            .put("type", type)
            .put("presence", "optional")
            .putNull("words");
    field.set("default", JSON.readTree(named));
    assertValidity(rows, valid);
  }

  @Test
  void mixedMemberRepliesKeepWrittenValuesAndDefaults() throws IOException {
    Path fixture =
        FixtureRoots.resolve(
            REPOSITORY, "engine/conformance/fixtures/member-presentation/wire/expected.json");
    JsonNode replies = JSON.readTree(Files.readString(fixture));
    assertTrue(replies.isArray() && !replies.isEmpty(), "expected member replies");
    Schema schema = membersSchema();
    for (JsonNode reply : replies) {
      var problems = schema.validate(reply);
      assertTrue(problems.isEmpty(), () -> reply.required("element") + ": " + problems);
    }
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

  private static void assertValidity(JsonNode member, boolean valid) throws IOException {
    var reply = (ObjectNode) JSON.readTree(EMPTY_REPLY);
    reply.putArray("members").add(member);
    var problems = membersSchema().validate(reply);
    assertEquals(valid, problems.isEmpty(), problems::toString);
  }

  private static Schema membersSchema() throws IOException {
    var reading = ContractSchemas.load(REPOSITORY, "serve-members.schema.json");
    assertEquals(List.of(), reading.findings());
    return reading.loaded().orElseThrow().schema();
  }
}
