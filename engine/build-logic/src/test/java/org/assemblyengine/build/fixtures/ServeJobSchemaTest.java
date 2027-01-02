package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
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

  @Test
  void bothTransportsRequireOneRecognizedGuardWhenOneIsPresent() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var schemas = new OfferSchemas(repository);
    for (boolean standalone : new boolean[] {false, true}) {
      String refused = standalone ? ",\"refused\":null" : "";
      assertTrue(schemas.accepts(result("done", guarded(GUARD), refused), standalone));
      for (String invalid :
          new String[] {
            GUARD + "," + GUARD,
            GUARD.replace("version\":1", "version\":2"),
            GUARD.replace(JOB, "wrong"),
            GUARD.replace("sha256:", ""),
            GUARD.replace("solveGuard", "unknown"),
            GUARD.replace("version", "extra")
          }) {
        assertFalse(schemas.accepts(result("done", guarded(invalid), refused), standalone));
      }
    }
  }

  @Test
  void worldSurveysRequireTheirOwnGuard() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var serve =
        ContractSchemas.load(repository, "serve-job.schema.json").loaded().orElseThrow().schema();
    var check =
        ContractSchemas.load(repository, "check-solve.schema.json").loaded().orElseThrow().schema();
    String data =
        """
        {"kind":"dataFile","oldUri":"file:///site/.ae-world/jobs/%s/0-data",
         "newUri":"file:///site/bay/data/data","fingerprint":"sha256:%s"}
        """
            .formatted(JOB, "c".repeat(64));
    String guard = GUARD.replace("solveGuard", "surveyGuard");
    var request = JSON.createObjectNode();
    request.putObject("open");
    for (String changes :
        new String[] {
          data,
          data + "," + guard,
          data + "," + GUARD,
          data + "," + guard + "," + guard,
          data + "," + guard.replace("surveyGuard", "unknown")
        }) {
      var offer = result("done", "{\"documentChanges\":[" + changes + "]}", "");
      request.putArray("offers").add(offer);
      boolean valid = changes.equals(data + "," + guard);
      org.junit.jupiter.api.Assertions.assertEquals(valid, serve.validate(offer).isEmpty());
      org.junit.jupiter.api.Assertions.assertEquals(valid, check.validate(request).isEmpty());
    }
    var site =
        result("done", "{\"documentChanges\":[" + data.replace(".ae-world", ".ae") + "]}", "");
    assertTrue(serve.validate(site).isEmpty());
    var design =
        """
        {"kind":"designFile","uri":"file:///site/bay/design.ae","version":null,
         "fingerprint":null,"edits":[{"range":{"start":{"line":0,"character":0},
         "end":{"line":0,"character":0}},"newText":"text"}]}
        """;
    var world =
        (tools.jackson.databind.node.ObjectNode)
            result("done", "{\"documentChanges\":[" + design + "]}", "");
    world.putArray("files").add(".ae-world/jobs/" + JOB + "/survey.json");
    assertFalse(serve.validate(world).isEmpty());
    world.set("edit", JSON.readTree("{\"documentChanges\":[" + design + "," + guard + "]}"));
    assertTrue(serve.validate(world).isEmpty());
    request.putArray("offers").add(world);
    assertTrue(check.validate(request).isEmpty());
  }

  @Test
  void worldOffersRequireOneTableAndOneGuardInEveryTransport() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var schemas = new OfferSchemas(repository);
    var check =
        ContractSchemas.load(repository, "check-solve.schema.json").loaded().orElseThrow().schema();
    var request = JSON.createObjectNode();
    request.putObject("open");
    var offers = request.putArray("offers");
    String table =
        """
        {"kind":"solutionBindings","oldUri":"file:///site/.ae-world/jobs/%s/bindings.json",
         "newUri":"file:///site/.ae-world/bindings/bay.json","previousFingerprint":null,
         "fingerprint":"sha256:%s"}
        """
            .formatted(JOB, "e".repeat(64));
    String world =
        EDIT.replace(".ae/jobs/", ".ae-world/jobs/").replace("/site/data/", "/site/bay/data/");
    for (String tail :
        List.of(table + "," + GUARD, GUARD, table + "," + table + "," + GUARD, table)) {
      String edit = world.replace("]}", "," + tail + "]}");
      boolean valid = tail.equals(table + "," + GUARD);
      var standalone = result("done", edit, ",\"refused\":null");
      assertEquals(valid, schemas.accepts(standalone, true), tail);
      var live = result("done", edit, "");
      assertEquals(valid, schemas.accepts(live, false), tail);
      offers.removeAll().add(live);
      assertEquals(valid, check.validate(request).isEmpty(), tail);
    }
  }

  @Test
  void aWorldDirectoryInTheParentPathDoesNotChangeADirectWorkerOffer() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var schemas = new OfferSchemas(repository);
    String edit = EDIT.replace("/site/", "/.ae-world/jobs/" + JOB + "/site/");
    assertTrue(schemas.accepts(result("done", edit, ""), false));
    assertTrue(schemas.accepts(result("done", edit, ",\"refused\":null"), true));
  }

  @Test
  void aWorldCanFailToOpenBeforeTheFirstEvent() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var failed =
        JSON.readTree(
            """
            {"event":"failed","fault":{"kind":"io","path":"world.ae","message":"Missing world header."}}
            """);
    for (String name : List.of("query-events", "solve-events", "check-solve", "guide-events")) {
      var schema =
          ContractSchemas.load(repository, name + ".schema.json").loaded().orElseThrow().schema();
      assertTrue(schema.validate(failed).isEmpty(), name);
    }
  }

  @Test
  void sharedOfferDefinitionsMatchTheServedJob() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var served =
        ContractSchemas.load(repository, "serve-job.schema.json")
            .loaded()
            .orElseThrow()
            .document()
            .path("$defs");
    var check =
        ContractSchemas.load(repository, "check-solve.schema.json")
            .loaded()
            .orElseThrow()
            .document()
            .path("$defs");
    for (var name :
        List.of(
            "job",
            "point",
            "stopSubject",
            "designName",
            "solvedFile",
            "solverStore",
            "solutionBindings",
            "worldChanges",
            "solveGuard",
            "designFile",
            "textEdit",
            "textPosition",
            "localFileUri",
            "storeFingerprint")) {
      assertEquals(served.path(name), check.path(name), name);
    }
  }

  @Test
  void theCheckRequiresAnOrderedReviewAndAnExplicitBufferMap() throws Exception {
    Path repository = Path.of(System.getProperty("assembly.engineDir")).getParent();
    var loaded = ContractSchemas.load(repository, "check-solve.schema.json");
    assertTrue(loaded.findings().isEmpty(), loaded.findings().toString());
    var schema = loaded.loaded().orElseThrow().schema();
    var request = JSON.createObjectNode();
    request.putObject("open").putObject("site.ae").put("version", 7).put("text", "open");
    var offers = request.putArray("offers");
    assertFalse(schema.validate(request).isEmpty());
    offers.add(result("done", EDIT, ""));
    assertFalse(schema.validate(request).isEmpty());
    offers.removeAll();
    offers.add(result("done", guarded(GUARD), ""));
    assertTrue(schema.validate(request).isEmpty());
    offers.removeAll();
    offers.add(result("done", guarded(GUARD).replace("file:///site/", "file:///a@site/"), ""));
    assertTrue(schema.validate(request).isEmpty());
    for (String invalid :
        List.of("null", "{}", "{\"kind\":\"solvedFile\"}", "{\"kind\":\"unknown\"}")) {
      offers.removeAll();
      offers.add(result("done", "{\"documentChanges\":[" + invalid + "," + GUARD + "]}", ""));
      assertFalse(schema.validate(request).isEmpty(), invalid);
    }
    offers.removeAll();
    offers.add(result("done", guarded(GUARD), ""));
    request.remove("open");
    assertFalse(schema.validate(request).isEmpty());
    var approved = JSON.createObjectNode().put("event", "approved");
    assertFalse(schema.validate(approved).isEmpty());
    approved.put("fingerprint", "sha256:" + JOB);
    assertTrue(schema.validate(approved).isEmpty());
    var refused = JSON.createObjectNode().put("event", "refused").put("reason", "");
    assertFalse(schema.validate(refused).isEmpty());
    refused.put("reason", "a changed");
    assertTrue(schema.validate(refused).isEmpty());
  }

  private static String guarded(String guard) {
    return EDIT.replace("]}", "," + guard + "]}");
  }

  private static final String GUARD =
      """
      {"kind":"solveGuard","version":1,"job":"%s","fingerprint":"sha256:%s"}
      """
          .formatted(JOB, "d".repeat(64));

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
