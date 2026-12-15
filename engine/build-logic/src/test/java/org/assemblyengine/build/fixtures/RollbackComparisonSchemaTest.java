package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.Schema;
import com.networknt.schema.path.NodePath;
import com.networknt.schema.path.PathType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Validates the same public examples that the packaged conformance test replays.
class RollbackComparisonSchemaTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static Schema paramsSchema;
  private static Schema resultSchema;
  private static List<JsonNode> cases;

  @BeforeAll
  static void readContract() throws IOException {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var reading = ContractSchemas.load(repository, "serve-rollback-comparison.schema.json");
    assertEquals(List.of(), reading.findings());
    Schema schema = reading.loaded().orElseThrow().schema();
    var definitions = new NodePath(PathType.JSON_POINTER).append("$defs");
    paramsSchema = schema.getSubSchema(definitions.append("params"));
    resultSchema = schema.getSubSchema(definitions.append("result"));
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    cases =
        Files.readAllLines(fixtures.resolve("serve/compare-rollback/cases.jsonl")).stream()
            .map(JSON::readTree)
            .toList();
  }

  @Test
  void publicExamplesFollowTheApplicableSchemaAndEchoTheirIdentity() {
    for (JsonNode example : cases) {
      JsonNode params = example.path("request").path("params");
      JsonNode response = example.path("response");
      var violations = paramsSchema.validate(params);
      boolean valid = violations.isEmpty() && distinctReceiptIds(params.path("receipts"));
      if (response.has("error")) {
        assertEquals(-32602, response.path("error").path("code").asInt());
        assertFalse(valid, params::toString);
      } else {
        assertTrue(valid, () -> params + " " + violations);
        JsonNode result = response.path("result");
        assertValidity(resultSchema, result, true);
        assertTrue(consistentResultCounts(result), result::toString);
        params
            .properties()
            .forEach(member ->
                assertEquals(member.getValue(), result.path(member.getKey()), member.getKey()));
      }
    }
  }

  @Test
  void parameterAndResultObjectsRejectFieldsFromOtherShapes() {
    var arbitraryPath = (ObjectNode) cases.getFirst().path("request").path("params").deepCopy();
    assertValidity(paramsSchema, arbitraryPath.put("path", "request.json"), false);

    var compared = (ObjectNode) cases.getFirst().path("response").path("result").deepCopy();
    assertValidity(resultSchema, compared.put("reason", "snapshot"), false);

    var unavailable = (ObjectNode) cases.get(1).path("response").path("result").deepCopy();
    assertValidity(resultSchema, unavailable.put("compared", 0), false);
  }

  @Test
  void serverDimensionAndNumbersFollowEngineWireBounds() {
    var params = (ObjectNode) cases.getFirst().path("request").path("params").deepCopy();
    assertValidity(paramsSchema, params.put("server", "a" + "_".repeat(63)), true);
    assertValidity(paramsSchema, params.put("server", "a" + "_".repeat(64)), false);
    assertValidity(paramsSchema, params.put("server", "live\n"), false);

    var result = (ObjectNode) cases.getFirst().path("response").path("result").deepCopy();
    result.put("tick", Long.MAX_VALUE).put("dimension", "a:" + "b".repeat(254));
    assertValidity(resultSchema, result, true);
    assertValidity(resultSchema, result.deepCopy().put("dimension", "a:" + "b".repeat(255)), false);
    assertValidity(resultSchema, result.deepCopy().put("dimension", "overworld"), false);
    assertValidity(resultSchema, result.deepCopy().put("compared", 2147483648L), false);
    result.set("tick", JSON.readTree("9223372036854775808"));
    assertValidity(resultSchema, result, false);
  }

  @Test
  void receiptArrayStopsAt4096() {
    var params = (ObjectNode) cases.getFirst().path("request").path("params").deepCopy();
    var receipts = params.putArray("receipts");
    assertValidity(paramsSchema, params, false);
    for (int id = 1; id <= 4096; id++) {
      receipts
          .addObject()
          .put("receipt_id", String.format(Locale.ROOT, "r-%012d", 2 * id))
          .put("rolls_back", String.format(Locale.ROOT, "r-%012d", 2 * id - 1));
    }
    assertValidity(paramsSchema, params, true);
    receipts.addObject().put("receipt_id", "r-000000008194").put("rolls_back", "r-000000008193");
    assertValidity(paramsSchema, params, false);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "0 | [] | true",
        "0 | [[0,0,0]] | false",
        "1 | [] | false",
        "1 | [[0,0,0],[1,0,0]] | false",
        "2 | [[0,0,0],[0,0,0]] | false",
        "2 | [[-2147483648,0,2147483647],[1,0,0]] | true",
        "2 | [[0,0,2147483648],[1,0,0]] | false",
        "7 | [[0,0,0],[1,0,0],[2,0,0],[3,0,0],[4,0,0],[5,0,0],[6,0,0],[7,0,0]] | false",
        "8 | [[0,0,0],[1,0,0],[2,0,0],[3,0,0],[4,0,0],[5,0,0],[6,0,0],[7,0,0]] | true",
        "9 | [[0,0,0],[1,0,0],[2,0,0],[3,0,0],[4,0,0],[5,0,0],[6,0,0],[7,0,0],[8,0,0]] | false"
      })
  void sampleIsBoundedByTheNumberOfDifferences(int different, String examples, boolean valid) {
    var result = (ObjectNode) cases.getFirst().path("response").path("result").deepCopy();
    result.put("compared", 9).put("different", different).set("examples", JSON.readTree(examples));
    assertValidity(resultSchema, result, valid);
  }

  @Test
  void anAllLeftResultCanReportZeroComparedCells() {
    var result = (ObjectNode) cases.getFirst().path("response").path("result").deepCopy();
    ((ObjectNode) result.path("receipts").path(0)).remove("request");
    result.put("compared", 0).put("different", 0).putArray("examples");
    assertValidity(resultSchema, result, true);
    assertTrue(consistentResultCounts(result), result::toString);
  }

  @Test
  void differentCannotExceedCompared() {
    var result = (ObjectNode) cases.getFirst().path("response").path("result").deepCopy();
    result.put("compared", 0);
    assertValidity(resultSchema, result, true);
    assertFalse(consistentResultCounts(result), result::toString);
  }

  @Test
  void comparedAndLeftMustFitTogetherInASignedInt() {
    var result = (ObjectNode) cases.getFirst().path("response").path("result").deepCopy();
    result.put("compared", Integer.MAX_VALUE - 1);
    assertValidity(resultSchema, result, true);
    assertTrue(consistentResultCounts(result), result::toString);
    result.put("compared", Integer.MAX_VALUE);
    assertValidity(resultSchema, result, true);
    assertFalse(consistentResultCounts(result), result::toString);
  }

  private static boolean distinctReceiptIds(JsonNode receipts) {
    var ids = new HashSet<String>();
    for (JsonNode receipt : receipts) {
      if (!ids.add(receipt.path("receipt_id").asString())
          || !ids.add(receipt.path("rolls_back").asString())) {
        return false;
      }
    }
    return true;
  }

  /// After schema validation, check the relations between individually bounded counts.
  private static boolean consistentResultCounts(JsonNode result) {
    if (!"compared".equals(result.path("outcome").asString())) {
      return true;
    }
    long compared = result.path("compared").asLong();
    long different = result.path("different").asLong();
    long left = result.path("left").asLong();
    return different <= compared && compared + left <= Integer.MAX_VALUE;
  }

  private static void assertValidity(Schema schema, JsonNode value, boolean valid) {
    var violations = schema.validate(value);
    assertEquals(valid, violations.isEmpty(), violations::toString);
  }
}
