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
    var engine = new Engine(site.root());
    var digest = new DigestPrefix(snapshot);
    Verification check = engine.check(FIRST, digest);
    assertEquals(
        row[3].equals("landed")
            ? new Verification.Landed(plan, List.of())
            : new Verification.Differs(plan, 1),
        check);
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
    CaseFiles.delete(work.resolve(".ae/plans"));
    rollback(site, plan, FIRST, value);
    JsonNode cell =
        json(work.resolve("receipts/" + SECOND + "/request.json")).path("units").get(0).get(0);
    assertEquals(expectedBlock, cell.path("expect").path("block").asString());
    if (value.equals("11")) {
      assertEquals(value, cell.path("expect").path("properties").path("level").asString());
    }
    assertEquals("minecraft:stone", cell.path("write").path("block").asString());
    assertFalse(receipt(SECOND).has("running_water"));
    assertTrue(new Engine(work).verifyIndex() instanceof Outcome.Done<?>);
    if (value.equals("11")) {
      Path original = work.resolve("receipts/" + FIRST + "/receipt.json");
      String bytes = Files.readString(original);
      Files.writeString(original, bytes.replace("\"running_water\":[0],", ""));
      assertTrue(new Engine(work).verifyIndex() instanceof Outcome.Refused<?>);
    }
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
    Files.move(work.resolve(".ae/plans").resolve(earlier), work.resolve("archived-plan"));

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
            RestorationComparison.Compared.class, new Engine(work).compareRollback(query))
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
                  work.resolve(".ae/snapshots/" + site.laterSnapshot(block(value)) + ".json"))));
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
    var cell =
        json(work.resolve("receipts/r-000000000004/request.json")).path("units").get(0).get(0);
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
    assertEquals(new DiffOutcome.Agrees(2), new Engine(work).diffIndex(new DigestPrefix(water)));
    assertFalse(receipt(FIRST).has("running_water"));
    install(work, "$Legacy");
    site.design(channel("flow", "bed", 2));
    site.build(site.laterSnapshot(List.of(stone(2))));
    assertEquals("{\"class\":\"body\",\"id\":1,\"scoped\":false}", role());
  }

  private String role() throws IOException {
    return json(work.resolve("index/manifest.json")).path("roles").path("channel:flow").toString();
  }

  @Test
  void manifestsRecordOnlyTheOptedInRole() throws IOException {
    BuilderSite site = site(work);
    site.design(channel("dry", "tunnel", 1), channel("flow", "bed", 0));
    String plan = site.build(site.snapshot(List.of(stone(0), stone(1))));
    assertRoles("roles.json", ".ae/plans/" + plan + "/manifest.json");
    assertRoles("index-roles.json", "index/manifest.json");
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
    var cells = json(work.resolve("receipts/" + SECOND + "/request.json")).path("units");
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
        "{\"block\":\"minecraft:stone\",\"properties\":{}}",
        restored.path("write").toString());
  }

  private void assertRoles(String expected, String manifest) throws IOException {
    assertEquals(
        Files.readString(CASES.resolve(expected)).strip(),
        json(work.resolve(manifest)).path("roles").toString());
  }

  private JsonNode receipt(String id) throws IOException {
    return json(work.resolve("receipts/" + id + "/receipt.json"));
  }

  private static JsonNode json(Path path) throws IOException {
    return JSON.readTree(Files.readString(path));
  }

  private static BuilderSite site(Path root) throws IOException {
    BuilderSite.install(root);
    Path registry = Path.of(".ae/registry", REGISTRY + ".json");
    Files.copy(
        PendingSolveSite.FIXTURES.resolve("plan/sand-over-water/site").resolve(registry),
        root.resolve(registry));
    install(root, "");
    Files.writeString(
        root.resolve("site.ae"),
        Files.readString(root.resolve("site.ae")).replace("fixture.builders", "fixture.channel"));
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
    Files.write(root.resolve(".ae/components/" + hash.digits() + ".jar"), jar);
    Files.writeString(
        root.resolve("ae.lock"),
        "{\"components\":{\"fixture.channel\":\"" + hash.text() + "\"},\"libraries\":{}}");
  }

  private static String channel(String kind, String name, int x) {
    return "%s %s { box = { min = [%d, 64, 0] max = [%d, 64, 0] } }".formatted(kind, name, x, x);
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
