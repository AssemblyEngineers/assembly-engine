package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Only a completed solve can offer a guarded edit or explain why it was refused.
class ServeJobSchemaTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String JOB = "a".repeat(64);

  @Test
  void onlyADoneJobHasAnEditOrARefusal() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var schema =
        ContractSchemas.load(repository, "serve-job.schema.json").loaded().orElseThrow().schema();

    assertTrue(
        schema.validate(result("done", "null", ",\"refused\":{\"reason\":\"syntax\"}")).isEmpty());
    assertTrue(schema.validate(result("stopped", "null", "")).isEmpty());
    assertFalse(
        schema
            .validate(result("stopped", "null", ",\"refused\":{\"reason\":\"syntax\"}"))
            .isEmpty());
    assertTrue(schema.validate(result("done", EDIT, "")).isEmpty());
    assertFalse(schema.validate(result("done", "null", "")).isEmpty());
    assertFalse(
        schema.validate(result("done", EDIT, ",\"refused\":{\"reason\":\"syntax\"}")).isEmpty());
    assertFalse(schema.validate(result("cancelled", EDIT, "")).isEmpty());
  }

  @Test
  void standaloneDoneRequiresExactlyOneOfferOrRefusal() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var schema =
        ContractSchemas.load(repository, "solve-events.schema.json")
            .loaded()
            .orElseThrow()
            .schema();
    for (String edit : new String[] {"null", EDIT}) {
      for (String reason : new String[] {"null", "\"syntax\""}) {
        var event = JSON.createObjectNode().put("event", "finished");
        event.set("result", result("done", edit, ",\"refused\":" + reason));
        org.junit.jupiter.api.Assertions.assertEquals(
            edit.equals("null") != reason.equals("null"), schema.validate(event).isEmpty());
      }
    }
  }

  private static final String EDIT =
      """
      {"documentChanges":[{
        "kind":"solvedFile",
        "oldUri":"file:///site/.ae/jobs/%1$s/solution",
        "newUri":"file:///site/data/solved/deck.route",
        "designUri":"file:///site/decks.ae",
        "version":null,
        "designFingerprint":"sha256:%2$s",
        "previousFingerprint":null,
        "solutionFingerprint":"sha256:%3$s"
      }]}
      """
          .formatted(JOB, "b".repeat(64), "c".repeat(64));

  private static JsonNode result(String outcome, String edit, String refused) {
    return JSON.readTree(
        "{\"job\":\""
            + JOB
            + "\",\"outcome\":\""
            + outcome
            + "\",\"files\":[],\"report\":{\"summary\":\"\",\"stops\":[]},\"edit\":"
            + edit
            + refused
            + "}");
  }
}
