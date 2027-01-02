package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.RestorationComparison;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercises the same composed cell through planning, editor checkpoints, checking and drift.
class RunningWaterConformanceTest {
  private static final Path CASES = PendingSolveSite.FIXTURES.resolve("running-water");
  private static final String REGISTRY =
      "4b6986edf43bf3221d506b5a9abc559af86c3d09aa2cdef96d272d7098e69bb4";
  private static final String SOIL_REGISTRY =
      "b59c3b7be2f24316be340e89ef6f5e4c479a6e0aeeb67ec238dfac7e7a977e56";
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String THIRD = "r-000000000003";
  private static final ObjectMapper JSON = new ObjectMapper();

  @TempDir Path work;

  @TestFactory
  Stream<DynamicTest> finishedCells() throws IOException {
    var cases = CaseFiles.lines(CASES.resolve("cases.txt"));
    assertFalse(cases.isEmpty());
    return cases.stream().map(line -> dynamicTest(line, () -> judge(line.split(" "))));
  }

  private void judge(String[] row) throws IOException {
    BuilderSite site = site(Files.createTempDirectory(work, "channel"));
    site.design(channel(row[0], "bed", 0));
    String plan = site.build(site.snapshot(block("stone")));
    String snapshot = site.laterSnapshot(block(row[1]));
    long writes = Long.parseLong(row[2]);
    long planned = site.writes(snapshot);
    var engine = engine(site.root());
    var digest = new DigestPrefix(snapshot);
    Verification check = engine.check(FIRST, digest);
    if (row[3].equals("landed")) {
      assertEquals(new Verification.Landed(plan, List.of()), check);
    } else {
      var differs = assertInstanceOf(Verification.Differs.class, check);
      assertEquals(plan, differs.planId());
      assertEquals(1, differs.cellsDiffering());
    }
    long drift = Long.parseLong(row[4]);
    assertEquals(
        drift == 0
            ? new DiffOutcome.Agrees(1)
            : new DiffOutcome.Drifted(drift, 1, List.of(FIRST), 0),
        engine.diffIndex(digest));
    var inputs = new EditorInputs(Optional.of(digest), Optional.of(new DigestPrefix(REGISTRY)));
    var recipe =
        engine.compileForEditor(inputs, Map.of()).bound().orElseThrow().recipe().orElseThrow();
    var design = recipe.get();
    var run = assertInstanceOf(DesignCells.Owned.class, design.runs().getFirst());
    assertEquals(writes, planned);
    assertEquals(writes == 0, run.inPlace());
    byte[] bytes = Engine.encodeDesignRecipe(recipe);
    assertEquals(design, Engine.decodeDesignRecipe(bytes).get());
    assertEquals(
        row[0].equals("flow"),
        new String(bytes, StandardCharsets.UTF_8).contains("\"running_water\":true"));
  }

  @Test
  void rollbackExpectsTheFreshLevel() throws IOException {
    rollbackOver("11", "minecraft:water");
  }

  @Test
  void rollbackExpectsAirAfterDrainage() throws IOException {
    rollbackOver("air", "minecraft:air");
  }

  private void rollbackOver(String value, String expectedBlock) throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0));
    String plan = site.build(site.snapshot(block("stone")));
    CaseFiles.delete(work.resolve(".ae-world/plans"));
    rollback(site, plan, FIRST, value);
    JsonNode cell = requestUnits(SECOND).get(0).get(0);
    assertEquals(expectedBlock, cell.path("expect").path("block").asString());
    if (value.equals("11")) {
      assertEquals(value, cell.path("expect").path("properties").path("level").asString());
    }
    assertEquals("minecraft:stone", cell.path("write").path("block").asString());
    assertFalse(receipt(SECOND).has("running_water"));
    assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
    if (value.equals("11")) {
      Path original = work.resolve(".ae-world/history/entries/" + FIRST + "/receipt.json");
      String bytes = Files.readString(original);
      Files.writeString(original, bytes.replace("\"running_water\":[0],", ""));
      assertTrue(engine(work).verifyIndex() instanceof Outcome.Refused<?>);
    }
  }

  @Test
  void sandboxSendsBothUnitsWhenTheMarkedCellHoldsASource() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0), channel("dry", "cap", 1));
    String plan = site.build(site.snapshot(List.of(stone(0), stone(1))));
    failedThenRetried(site, plan, "0", "11", 2);
  }

  @Test
  void sandboxSendsTheOnlyUnitWhenTheMarkedCellHoldsStone() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0));
    String plan = site.build(site.snapshot(block("stone")));
    failedThenRetried(site, plan, "stone", "air", 1);
  }

  /// A failed expectation leaves the apply and its index available for another rollback.
  private void failedThenRetried(
      BuilderSite site, String plan, String changed, String recovered, int count)
      throws IOException {
    var failed = BuilderSite.failed(plan, 2, ScriptedMod.LAST_POSTED, count, "[]");
    var first = sandbox(site, block(changed), failed);
    assertTrue(first.printed().contains("expectation_failed"), first::printed);
    assertWaterFinding(first, 0);
    assertEquals("failed", receipt(SECOND).path("state").asString());
    assertFalse(receipt(SECOND).has("left"));
    assertEquals("done", receipt(FIRST).path("state").asString());
    assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
    JsonNode units = requestUnits(SECOND);
    assertEquals(count, units.size());
    for (int x = 0; x < count; x++) {
      JsonNode unit = units.get(count - 1 - x);
      assertEquals(1, unit.size());
      JsonNode cell = unit.get(0);
      assertEquals("[" + x + ",64,0]", cell.path("at").toString());
      assertEquals("minecraft:air", cell.path("expect").path("block").asString());
      assertEquals("minecraft:stone", cell.path("write").path("block").asString());
    }

    var done = BuilderSite.done(plan, 3, ScriptedMod.LAST_POSTED, count);
    var retry = sandbox(site, block(recovered), done);
    assertEquals(0, retry.status(), retry::printed);
    assertEquals("rolled_back", receipt(FIRST).path("state").asString());
    assertEquals("done", receipt(THIRD).path("state").asString());
    JsonNode retried = requestUnits(THIRD);
    assertEquals(count, retried.size());
    JsonNode expect = retried.get(count - 1).get(0).path("expect");
    if (recovered.equals("air")) {
      assertEquals("minecraft:air", expect.path("block").asString());
    } else {
      assertEquals("minecraft:water", expect.path("block").asString());
      assertEquals(recovered, expect.path("properties").path("level").asString());
    }
    assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
  }

  /// A fallback is selected before posting, and a failed submission is never retried.
  @Test
  void aMissingApplyUsesTheOriginalExpectationAndExplainsTheFailure() throws IOException {
    failWithWater("11", 1);
  }

  @Test
  void refusesAnUnsupportedOrMalformedProtocolBeforePreparingARollback() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("dry", "bed", 0));
    site.build(site.snapshot(block("stone")));
    try (var mod = site.mod()) {
      Path versions = PendingSolveSite.FIXTURES.resolve("streamed-fetch");
      for (String name : List.of("version-older", "version-ten", "version-not-a-version")) {
        Path fixture = versions.resolve(name);
        String info = Files.readString(fixture.resolve("response.json"));
        mod.on("GET /v1/info", new ScriptedMod.Reply(200, info));
        var result = site.against("rollback", FIRST);
        var findings = JSON.readTree(result.out().lines().toList().getLast()).path("findings");
        assertEquals(1, findings.size(), result::printed);
        String expected = Files.readString(fixture.resolve("findings.txt")).strip();
        var finding = findings.get(0);
        assertEquals(
            expected,
            finding.path("code").asString() + " " + finding.path("cause").asString() + " - -");
        assertEquals(1, site.receipts());
        assertEquals("done", receipt(FIRST).path("state").asString());
      }
      assertTrue(mod.requests().stream().allMatch(request -> request.startsWith("GET /v1/info")));
    }
  }

  @Test
  void anOlderServerIgnoresThePreferenceAndGetsAnExactTransaction() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("dry", "bed", 0));
    String plan = site.build(site.snapshot(block("stone")));
    try (var mod = site.mod()) {
      String info =
          Files.readString(PendingSolveSite.FIXTURES.resolve("sync-protocol/info/response.json"));
      mod.on("GET /v1/info", new ScriptedMod.Reply(200, info.replace("0.4.0", "0.3.0")));
      mod.on(
          "POST /v1/transactions",
          new ScriptedMod.Reply(202, BuilderSite.done(plan, 2, ScriptedMod.LAST_POSTED, 1)));
      var result = site.against("rollback", FIRST);
      assertEquals(0, result.status(), result::printed);
      assertEquals(List.of(List.of("0.4.0"), List.of()), mod.protocols());
      assertFalse(requestUnits(SECOND).get(0).get(0).has("running_water_of"));
    }
  }

  @Test
  void aReplacementModRefusingTheLookupStopsBeforePreparation() throws IOException {
    replacement(false);
  }

  @Test
  void aReplacementModRefusingTheCellMemberEndsTheReceiptWithoutRetry() throws IOException {
    replacement(true);
  }

  /// The refusals are the 0.3.0 mod's wire answers, with the single cell's pointer.
  private void replacement(boolean afterLookup) throws IOException {
    BuilderSite site = site(work);
    site.design(channel("dry", "bed", 0));
    site.build(site.snapshot(block("stone")));
    var done = receipt(FIRST).path("result");
    try (var mod = site.mod()) {
      String info =
          Files.readString(PendingSolveSite.FIXTURES.resolve("sync-protocol/info/response.json"));
      mod.on("GET /v1/info", new ScriptedMod.Reply(200, info));
      String lookup = "GET /v1/transactions/" + done.path("id").asString();
      if (afterLookup) {
        mod.on(lookup, new ScriptedMod.Reply(200, done.toString()));
        mod.on(
            "POST /v1/transactions",
            new ScriptedMod.Reply(
                400,
                """
                {"code":"invalid_members","message":"A member does not match the schema: it is not a member the schema has.","places":[{"member":"/units/0/0/running_water_of"}],"unlisted":0}\
                """));
      } else {
        mod.on(
            lookup,
            new ScriptedMod.Reply(
                400,
                """
                {"code":"invalid_members","message":"The operation takes no such parameter.","places":[{"parameter":"inverse"}],"unlisted":0}\
                """));
      }
      var result = site.against("rollback", FIRST);
      assertTrue(result.printed().contains("invalid_members"), result::printed);
      assertEquals("done", receipt(FIRST).path("state").asString());
      assertTrue(mod.requests().get(1).contains("?inverse=true"));
      assertEquals(afterLookup ? 3 : 2, mod.requests().size());
      for (var protocols : mod.protocols()) {
        assertEquals(List.of("0.4.0"), protocols);
      }
      if (afterLookup) {
        assertTrue(requestUnits(SECOND).get(0).get(0).has("running_water_of"));
        assertEquals("failed", receipt(SECOND).path("state").asString());
      } else {
        assertEquals(1, site.receipts());
      }
      assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
    }
  }

  @Test
  void anUnavailableJournalWarnsEvenWhenTheExactRollbackSucceeds() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("dry", "bed", 0));
    String plan = site.build(site.snapshot(block("stone")));
    var done = receipt(FIRST).path("result");
    try (var mod = site.mod()) {
      String info =
          Files.readString(PendingSolveSite.FIXTURES.resolve("sync-protocol/info/response.json"));
      mod.on("GET /v1/info", new ScriptedMod.Reply(200, info));
      String refusal =
          Files.readString(
              PendingSolveSite.FIXTURES.resolve(
                  "sync-protocol/state-inverse-unavailable/response.json"));
      String lookup = "GET /v1/transactions/" + done.path("id").asString();
      mod.on(lookup, new ScriptedMod.Reply(409, refusal));
      mod.on(
          "POST /v1/transactions",
          new ScriptedMod.Reply(202, BuilderSite.done(plan, 2, ScriptedMod.LAST_POSTED, 1)));
      var result = site.against("rollback", FIRST);
      assertEquals(0, result.status(), result::printed);
      assertFallbackWarning(result);
      assertEquals(3, mod.requests().size());
      assertEquals(List.of(List.of("0.4.0"), List.of("0.4.0"), List.of()), mod.protocols());
      assertTrue(mod.requests().get(1).contains("?inverse=true"));
      assertFalse(requestUnits(SECOND).get(0).get(0).has("running_water_of"));
      assertEquals("rolled_back", receipt(FIRST).path("state").asString());
      assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
    }
  }

  @Test
  void aSourceStillFailsOnTheNewMod() throws IOException {
    failWithWater("0", 2);
  }

  @Test
  void aPlacedBlockStillFailsOnTheNewMod() throws IOException {
    failWithWater("stone", 2);
  }

  /// The same reply can name either a transaction the server knows or one it has lost.
  private void failWithWater(String block, int finding) throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0));
    String plan = site.build(site.snapshot(block("stone")));
    String snapshot = site.laterSnapshot(block(block));
    var done = receipt(FIRST).path("result");
    try (var mod = site.mod()) {
      String info =
          Files.readString(PendingSolveSite.FIXTURES.resolve("sync-protocol/info/response.json"));
      mod.on("GET /v1/info", new ScriptedMod.Reply(200, info));
      mod.on(
          "GET /v1/snapshot",
          new ScriptedMod.Reply(
              200, Files.readString(work.resolve(".ae-world/snapshots/" + snapshot + ".json"))));
      String lookup = "GET /v1/transactions/" + done.path("id").asString();
      mod.on(
          lookup,
          finding == 1
              ? new ScriptedMod.Reply(
                  404,
                  "{\"code\":\"transaction_unknown\",\"message\":\"No such transaction.\",\"places\":[],\"unlisted\":0}")
              : new ScriptedMod.Reply(200, done.toString()));
      mod.on(
          "POST /v1/transactions",
          new ScriptedMod.Reply(
              202, BuilderSite.failed(plan, 2, ScriptedMod.LAST_POSTED, 1, "[]")));
      var result = site.against("rollback", FIRST);
      assertWaterFinding(result, finding);
      if (finding == 1) assertFallbackWarning(result);
      assertEquals(
          1, mod.requests().stream().filter(r -> r.startsWith("POST /v1/transactions")).count());
      var inverse = requestUnits(SECOND).get(0).get(0);
      assertEquals(finding != 1, inverse.has("running_water_of"));
      assertEquals(
          finding == 1 ? "minecraft:water" : "minecraft:air",
          inverse.path("expect").path("block").asString());
      assertEquals("done", receipt(FIRST).path("state").asString());
      assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
    }
  }

  private static void assertFallbackWarning(CaseFiles.Run result) throws IOException {
    var event = JSON.readTree(result.out().lines().toList().get(1));
    assertEquals("warned", event.path("event").asString());
    var warning = event.path("findings").get(0);
    assertEquals(
        finding(3),
        warning.path("code").asString()
            + " "
            + warning.path("cause").asString()
            + " "
            + warning.path("path").asString()
            + " -");
  }

  @Test
  void aFailedWaterCellBesideTurnedSoilSaysThatSoilHadTurned() throws IOException {
    site(work);
    // The registry dump of the other water cases has no soils.
    Path registry = Path.of(".ae/registry", SOIL_REGISTRY + ".json");
    Files.copy(
        PendingSolveSite.FIXTURES.resolve("renders/inputs/biomes").resolve(registry),
        work.resolve(".ae-world/registry").resolve(registry.getFileName()));
    var site = new BuilderSite(work, SOIL_REGISTRY);
    site.design(
        channel("flow", "bed", 0),
        channel("dry", "cover", 1).replace("box =", "fill = grass_block box ="));
    String plan = site.build(site.snapshot(List.of(stone(0), stone(1))));
    var dirt = new BuilderSite.Placed(1, 64, 0, "minecraft:dirt", Map.of());
    String snapshot = site.laterSnapshot(List.of(dirt));
    try (var mod = site.mod()) {
      String info =
          Files.readString(PendingSolveSite.FIXTURES.resolve("sync-protocol/info/response.json"));
      mod.on("GET /v1/info", new ScriptedMod.Reply(200, info));
      mod.on(
          "GET /v1/snapshot",
          new ScriptedMod.Reply(
              200, Files.readString(work.resolve(".ae-world/snapshots/" + snapshot + ".json"))));
      mod.on(
          "POST /v1/transactions",
          new ScriptedMod.Reply(
              202, BuilderSite.failed(plan, 2, ScriptedMod.LAST_POSTED, 2, "[]")));
      var result = site.against("rollback", FIRST);
      assertFinding(
          result,
          CaseFiles.lines(PendingSolveSite.FIXTURES.resolve("turned-soil/findings.txt"))
              .getFirst());
    }
    assertFalse(requestUnits(SECOND).toString().contains("running_water_of"));
    assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
  }

  private static void assertWaterFinding(CaseFiles.Run result, int index) throws IOException {
    assertFinding(result, CaseFiles.lines(CASES.resolve("findings.txt")).get(index));
  }

  private static void assertFinding(CaseFiles.Run result, String expected) throws IOException {
    var findings = JSON.readTree(result.out().lines().toList().getLast()).path("findings");
    assertEquals(2, findings.size(), result::printed);
    assertEquals("AE6007", findings.get(0).path("code").asString());
    assertEquals(".ae-world/history/entries/" + SECOND, findings.get(0).path("path").asString());
    var water = findings.get(1);
    String observed =
        water.path("code").asString()
            + " "
            + water.path("cause").asString()
            + " "
            + water.path("path").asString()
            + " -";
    assertEquals(expected.replace("receipts/", ".ae-world/history/entries/"), observed);
  }

  private static String finding(int index) throws IOException {
    return CaseFiles.lines(CASES.resolve("findings.txt"))
        .get(index)
        .replace("receipts/", ".ae-world/history/entries/");
  }

  @Test
  void sandboxSendsBothHalvesOfOneUnitWithOnlyOneMarkedCell() throws IOException {
    // The two halves of the original tall grass join the clears into a single unit.
    String registry = "f72c60b95293c7c0705cbe2d9f1736ea09d4cfe7ee43a266e03c3eed5e3b37aa";
    Path dump = Path.of("registry", registry + ".json");
    site(work);
    Files.copy(
        PendingSolveSite.FIXTURES.resolve("plan-directory/door-removed/.ae").resolve(dump),
        work.resolve(".ae-world").resolve(dump));
    var site = new BuilderSite(work, registry);
    site.design(channel("flow", "bed", 0, 65), channel("dry", "cap", 0, 66));
    var lower = new BuilderSite.Placed(0, 65, 0, "minecraft:tall_grass", Map.of("half", "lower"));
    var upper = new BuilderSite.Placed(0, 66, 0, "minecraft:tall_grass", Map.of("half", "upper"));
    String plan = site.build(site.snapshot(List.of(stone(0), lower, upper)));
    assertEquals("[0]", receipt(FIRST).path("running_water").toString());
    var water = new BuilderSite.Placed(0, 65, 0, "minecraft:water", Map.of("level", "12"));
    var rolled =
        sandbox(
            site, List.of(stone(0), water), BuilderSite.done(plan, 2, ScriptedMod.LAST_POSTED, 2));
    assertEquals(0, rolled.status(), rolled::printed);
    var units = requestUnits(SECOND);
    assertEquals(1, units.size());
    var unit = units.get(0);
    assertEquals(2, unit.size());
    assertEquals("[0,66,0]", unit.get(0).path("at").toString());
    assertEquals("minecraft:air", unit.get(0).path("expect").path("block").asString());
    assertEquals("[0,65,0]", unit.get(1).path("at").toString());
    assertEquals("12", unit.get(1).path("expect").path("properties").path("level").asString());
    assertTrue(engine(work).verifyIndex() instanceof Outcome.Done<?>);
  }

  /// Answers a fresh read and the inverse transaction for the first apply.
  private CaseFiles.Run sandbox(BuilderSite site, List<BuilderSite.Placed> blocks, String reply)
      throws IOException {
    String snapshot = site.laterSnapshot(blocks);
    try (var mod = site.mod()) {
      mod.on(
          "GET /v1/snapshot",
          new ScriptedMod.Reply(
              200, Files.readString(work.resolve(".ae-world/snapshots/" + snapshot + ".json"))));
      mod.on("POST /v1/transactions", new ScriptedMod.Reply(202, reply));
      var result = site.against("rollback", FIRST);
      assertEquals(
          1, mod.requests().stream().filter(r -> r.startsWith("GET /v1/snapshot")).count());
      assertEquals(
          1, mod.requests().stream().filter(r -> r.startsWith("POST /v1/transactions")).count());
      return result;
    }
  }

  private JsonNode requestUnits(String id) throws IOException {
    return json(work.resolve(".ae-world/history/entries/" + id + "/request.json")).path("units");
  }

  @Test
  void restoredAirIsComparedUnderTheRevivedOwner() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0));
    site.build(site.snapshot(block("stone")));
    site.design(channel("dry", "cover", 0).replace("box =", "fill = stone box ="));
    String plan = site.build(site.laterSnapshot(block("air")));
    rollback(site, plan, SECOND, "stone");
    assertEquals("[0]", receipt(THIRD).path("running_water").toString());
    assertEquals(0, compare(site, plan, SECOND, THIRD, "5"));
    assertEquals(1, compare(site, plan, SECOND, THIRD, "0"));
  }

  @Test
  void missingEarlierPlanLeavesRestoredAirExact() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0));
    String earlier = site.build(site.snapshot(block("stone")));
    site.design(channel("dry", "cover", 0).replace("box =", "fill = stone box ="));
    String plan = site.build(site.laterSnapshot(block("air")));
    Files.move(work.resolve(".ae-world/plans").resolve(earlier), work.resolve("archived-plan"));

    rollback(site, plan, SECOND, "stone");
    assertFalse(receipt(THIRD).has("running_water"));
    assertEquals(1, compare(site, plan, SECOND, THIRD, "5"));
    assertEquals(0, compare(site, plan, SECOND, THIRD, "air"));
  }

  @Test
  void unownedAirIsComparedExactlyAfterUndo() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0).replace("box =", "fill = stone box ="));
    String plan = site.build(site.snapshot(block("air")));
    rollback(site, plan, FIRST, "stone");
    assertFalse(receipt(SECOND).has("running_water"));
    assertEquals(1, compare(site, plan, FIRST, SECOND, "5"));
    assertEquals(0, compare(site, plan, FIRST, SECOND, "air"));
  }

  private long compare(BuilderSite site, String plan, String applied, String rollback, String value)
      throws IOException {
    var claim =
        new RestorationComparison.Receipt(
            rollback, applied, Optional.of(receipt(rollback).path("request").asString()));
    var query =
        new RestorationComparison.Query(
            plan, "sandbox", site.laterSnapshot(block(value)), List.of(claim));
    return assertInstanceOf(
            RestorationComparison.Compared.class, engine(work).compareRollback(query))
        .different();
  }

  private void rollback(BuilderSite site, String plan, String applied, String value)
      throws IOException {
    try (var mod = site.mod()) {
      mod.on(
          "GET /v1/snapshot",
          new ScriptedMod.Reply(
              200,
              Files.readString(
                  work.resolve(
                      ".ae-world/snapshots/" + site.laterSnapshot(block(value)) + ".json"))));
      mod.on(
          "POST /v1/transactions",
          new ScriptedMod.Reply(
              202, BuilderSite.done(plan, site.receipts() + 1, ScriptedMod.LAST_POSTED, 1)));
      var result = site.against("rollback", applied);
      assertEquals(0, result.status(), result::printed);
      long reads =
          mod.requests().stream().filter(request -> request.startsWith("GET /v1/snapshot")).count();
      assertEquals(receipt(applied).has("running_water") ? 1 : 0, reads);
    }
  }

  @Test
  void upgradingTheRoleDoesNotAuthorizeAnOlderRollback() throws IOException {
    BuilderSite site = site(work);
    install(work, "$Legacy");
    site.design(channel("flow", "bed", 0));
    String original = site.build(site.snapshot(block("stone")));
    install(work, "");
    site.design(channel("flow", "bed", 1));
    String later = site.build(site.laterSnapshot(List.of(block("3").getFirst(), stone(1))));
    rollback(site, later, SECOND, "air");
    assertTrue(role().contains("\"running_water\":true"));
    try (var mod = site.mod()) {
      mod.on(
          "POST /v1/transactions",
          new ScriptedMod.Reply(
              202, BuilderSite.failed(original, 4, ScriptedMod.LAST_POSTED, 1, "[]")));
      var result = site.against("rollback", FIRST);
      assertTrue(result.printed().contains("expectation_failed"), result::printed);
      assertFalse(
          mod.requests().stream().anyMatch(request -> request.startsWith("GET /v1/snapshot")));
    }
    var cell = requestUnits("r-000000000004").get(0).get(0);
    assertEquals("minecraft:air", cell.path("expect").path("block").asString());
  }

  @Test
  void changingTheFlagKeepsTheIdAndOnlyChangesTheNewDeclaration() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0));
    install(work, "$Legacy");
    site.build(site.snapshot(block("stone")));
    assertFalse(receipt(FIRST).has("running_water"));
    String water = site.laterSnapshot(block("3"));
    assertEquals(1, site.writes(water));
    install(work, "");
    assertEquals(0, site.writes(water));
    site.design(channel("flow", "bed", 1));
    site.build(site.laterSnapshot(List.of(block("3").getFirst(), stone(1))));
    assertEquals("{\"class\":\"body\",\"id\":1,\"running_water\":true,\"scoped\":false}", role());
    assertEquals(new DiffOutcome.Agrees(2), engine(work).diffIndex(new DigestPrefix(water)));
    assertFalse(receipt(FIRST).has("running_water"));
    install(work, "$Legacy");
    site.design(channel("flow", "bed", 2));
    site.build(site.laterSnapshot(List.of(stone(2))));
    assertEquals("{\"class\":\"body\",\"id\":1,\"scoped\":false}", role());
  }

  private String role() throws IOException {
    return json(work.resolve(".ae-world/ownership/manifest.json"))
        .path("roles")
        .path("channel:flow")
        .toString();
  }

  @Test
  void manifestsRecordOnlyTheOptedInRole() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("dry", "cap", 1), channel("flow", "bed", 0));
    String plan = site.build(site.snapshot(List.of(stone(0), stone(1))));
    assertRoles("roles.json", ".ae-world/plans/" + plan + "/manifest.json");
    assertRoles("index-roles.json", ".ae-world/ownership/manifest.json");
    assertEquals("[0]", receipt(FIRST).path("running_water").toString());
  }

  @Test
  void aTakenCellUsesTheWinnersRole() throws IOException {
    BuilderSite site = site(work);
    String snapshot = site.snapshot(block("4"));
    site.design(channel("dry", "first", 0), channel("flow", "last", 0));
    assertEquals(0, site.writes(snapshot));
    site.design(channel("flow", "first", 0), channel("dry", "last", 0));
    assertEquals(1, site.writes(snapshot));
  }

  @Test
  void movingTheChannelRestoresStoneOverRunningWater() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("flow", "bed", 0));
    site.build(site.snapshot(block("stone")));
    site.design(
        channel("flow", "bed", 1),
        channel("flow", "ground", 0).replace("box =", "fill = stone box ="));
    String plan = site.build(site.laterSnapshot(List.of(block("2").getFirst(), stone(1))));
    var cells = requestUnits(SECOND);
    var writes = new ArrayList<JsonNode>();
    for (JsonNode unit : cells) {
      unit.forEach(writes::add);
    }
    assertEquals(2, writes.size(), plan);
    var restored =
        writes.stream()
            .filter(cell -> cell.path("at").toString().equals("[0,64,0]"))
            .findFirst()
            .orElseThrow();
    assertEquals("2", restored.path("expect").path("properties").path("level").asString());
    assertEquals(
        "{\"block\":\"minecraft:stone\",\"properties\":{}}", restored.path("write").toString());
  }

  private void assertRoles(String expected, String manifest) throws IOException {
    assertEquals(
        Files.readString(CASES.resolve(expected)).strip(),
        json(work.resolve(manifest)).path("roles").toString());
  }

  private JsonNode receipt(String id) throws IOException {
    return json(work.resolve(".ae-world/history/entries/" + id + "/receipt.json"));
  }

  private static JsonNode json(Path path) throws IOException {
    return JSON.readTree(Files.readString(path));
  }

  private static Engine engine(Path root) throws IOException {
    return new Engine(WorldLayout.open(root));
  }

  private static BuilderSite site(Path root) throws IOException {
    Path store = PendingSolveSite.installWorld(root, "\"fixture.channel\"");
    Files.createDirectories(store.resolve("components"));
    Path registry = Path.of("registry", REGISTRY + ".json");
    Files.copy(
        PendingSolveSite.FIXTURES.resolve("plan/sand-over-water/site/.ae").resolve(registry),
        store.resolve(registry));
    install(root, "");
    return new BuilderSite(root, REGISTRY);
  }

  private static void install(Path root, String suffix) throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    for (String name : List.of("Entry", "Entry$Channel", "Entry$Legacy")) {
      String path = "fixture/channel/engine/" + name + ".class";
      try (var input =
          Objects.requireNonNull(
              RunningWaterConformanceTest.class.getResourceAsStream("/" + path))) {
        entries.add(new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes())));
      }
    }
    String descriptor =
        "{\"id\":\"fixture.channel\",\"api\":\"0.5.27\",\"requires\":[],\"exports\":[],\"entry\":\"fixture.channel.engine.Entry"
            + suffix
            + "\"}";
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    Fingerprint hash = Fingerprint.of(jar);
    Files.write(root.resolve(".ae-world/components/" + hash.digits() + ".jar"), jar);
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{\"fixture.channel\":\"" + hash.text() + "\"},\"libraries\":{}}");
  }

  private static String channel(String kind, String name, int x) {
    return channel(kind, name, x, 64);
  }

  private static String channel(String kind, String name, int x, int y) {
    return "%s %s { box = { min = [%d, %d, 0] max = [%d, %d, 0] } }"
        .formatted(kind, name, x, y, x, y);
  }

  private static BuilderSite.Placed stone(int x) {
    return new BuilderSite.Placed(x, 64, 0, "minecraft:stone", Map.of());
  }

  private static List<BuilderSite.Placed> block(String value) {
    return switch (value) {
      case "air" -> List.of();
      case "stone" -> List.of(stone(0));
      default ->
          List.of(new BuilderSite.Placed(0, 64, 0, "minecraft:water", Map.of("level", value)));
    };
  }
}
