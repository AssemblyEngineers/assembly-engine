package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.binding;
import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.plan.SolverInputSites.position;
import static org.assemblyengine.engine.plan.SolverInputSites.text;
import static org.assemblyengine.engine.plan.SolverInputSites.world;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Checks solved files against changes to captured inputs in each consumer.
class SolverInputsConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solver-inputs", "cases.jsonl");
  private static final Path BIOME_CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "solver-biome", "cases.jsonl");
  private static final Path WORLD_READS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "world-reads");
  private static final String COMPONENT = "fixture.areas";
  private static final String MEMBER = "solved";
  private static final String DATA = "data/solution.bin";
  private static final Place.Position AT = new Place.Position("design.ae", 1, 1);
  private static final EditorResult.SiteConstraints CONSTRAINTS =
      new EditorResult.SiteConstraints(
          new EditorResult.Box(-128, -128, -128, 128, 128, 128), Map.of());

  @TestFactory
  List<DynamicTest> checksEveryCapturedInputCase() throws IOException {
    return cases(CASES, SolverInputsConformanceTest::run);
  }

  @TestFactory
  List<DynamicTest> checksEveryCapturedBiomeCase() throws IOException {
    return cases(BIOME_CASES, SolverInputsConformanceTest::runBiomeCase);
  }

  @TestFactory
  List<DynamicTest> judgesEveryWorldReadCase() throws IOException {
    var tests = new ArrayList<DynamicTest>();
    for (String group : List.of("recorded", "replay", "invalid", "older")) {
      tests.addAll(
          cases(
              WORLD_READS.resolve(group).resolve("cases.jsonl"),
              row -> {
                if (row.containsKey("before")) runBiomeCase(row);
                else run(row);
              }));
    }
    return tests;
  }

  /// Enumerates the saved fixture cases without allowing an empty inventory.
  private static List<DynamicTest> cases(Path path, Consumer<Map<String, JsonValue>> runCase)
      throws IOException {
    var lines = Files.readAllLines(path, StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty());
    var tests = new ArrayList<DynamicTest>();
    for (String line : lines) {
      var fields = parse(line).members();
      tests.add(DynamicTest.dynamicTest(text(fields.get("id")), () -> runCase.accept(fields)));
    }
    return tests;
  }

  /// Compares the fixture envelope against both bindings through planner preflight.
  private static void run(Map<String, JsonValue> row) {
    String source = text(row.get("context"));
    byte[] envelope = SolvedData.write(source.getBytes(StandardCharsets.UTF_8), new byte[] {7});
    String status = text(row.get("status"));
    if (!row.containsKey("target")) {
      assertEquals("invalid", status);
      assertTrue(SolvedData.read(envelope).isEmpty());
      return;
    }

    String target = text(row.get("target"));
    String kind =
        array(row.getOrDefault("kinds", new JsonArray(List.of(new JsonString("cut"))))).stream()
            .map(SolverInputSites::text)
            .sorted()
            .findFirst()
            .orElseThrow();
    var context = parse(source).members();
    var corners = array(context.get("bounds"));
    String member = text(context.get("member"));
    var min = position(corners.getFirst());
    var max = position(corners.getLast());
    var bounds = new Box(min, max);
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(min.x(), min.y(), min.z(), max.x(), max.y(), max.z()), Map.of());

    var site = site(target, kind, member, bounds);
    var file = Map.of(DATA, envelope);
    var before = binding(row.get("elements"), target, kind, member, constraints);
    var after =
        binding(
            row.getOrDefault("afterElements", row.get("elements")),
            target,
            kind,
            member,
            constraints);
    var beforeWorld = world(row.get("cells"));
    var afterWorld = world(row.getOrDefault("afterCells", row.get("cells")));
    assertPreflight(
        site,
        file,
        before,
        beforeWorld,
        status.equals("invalid") ? SolveState.INVALID : SolveState.CURRENT);
    SolveState expected =
        switch (status) {
          case "fresh" -> SolveState.CURRENT;
          case "stale" -> SolveState.STALE;
          case "invalid" -> SolveState.INVALID;
          default -> throw new IllegalArgumentException("unexpected outcome: " + status);
        };
    assertPreflight(site, file, after, afterWorld, expected);
  }

  /// Replays the saved biome context through planning, using actual snapshot tiles.
  private static void runBiomeCase(Map<String, JsonValue> row) {
    String target = "current";
    String kind = "cut";
    var elements = row.getOrDefault("elements", new JsonArray(List.of()));
    var binding = binding(elements, target, kind, MEMBER, CONSTRAINTS);
    var bounds = new Box(new Position(-128, -128, -128), new Position(128, 128, 128));
    var site = site(target, kind, MEMBER, bounds);
    byte[] context = text(row.get("context")).getBytes(StandardCharsets.UTF_8);
    var file = Map.of(DATA, SolvedData.write(context, new byte[] {7}));

    String status = text(row.get("status"));
    if (status.equals("invalid")) {
      var after = row.getOrDefault("after", JsonNull.NULL);
      assertPreflight(site, file, binding, biomeWorld(after), SolveState.INVALID);
      return;
    }
    var before = row.get("before");
    var after = row.getOrDefault("after", before);
    assertPreflight(site, file, binding, biomeWorld(before), SolveState.CURRENT);
    assertPreflight(
        site,
        file,
        binding,
        biomeWorld(after),
        status.equals("stale") ? SolveState.STALE : SolveState.CURRENT);
  }

  /// Each consumer must give the same classification to the fixture's single present member.
  private static void assertPreflight(
      Site site,
      Map<String, byte[]> files,
      EditorResult.SolvedBinding binding,
      CapturedWorld world,
      SolveState expected) {
    var element = site.extensions().getFirst();
    String name = element.name();
    String member = element.members().keySet().iterator().next();
    Map<String, Cause> failures =
        switch (expected) {
          case INVALID -> Map.of(name, Cause.INVALID);
          case STALE -> Map.of(name, Cause.STALE);
          case CURRENT -> Map.of();
          case ABSENT -> throw new AssertionError("the fixture always names a solved file");
        };
    var planned = SolvedPreflight.forPlan(site, files, binding, world, null);
    var edited = SolvedPreflight.forEditor(site, files, binding, world, null);
    assertEquals(failures, planned.failures());
    assertEquals(failures, edited.failures());
    assertEquals(Map.of(name, Map.of(member, expected)), edited.facts());
    assertEquals(edited.facts(), SolvedPreflight.editorFacts(site, files, binding, world));
  }

  /// Builds the snapshot selected by a biome case, preserving any gaps between tiles.
  private static CapturedWorld biomeWorld(JsonValue value) {
    return BiomeFixtureTiles.selection(value)
        .map(CapturedPhysics::planningWorld)
        .orElseGet(CapturedPhysics::absentWorld);
  }

  @Test
  void expandedContextRejectsInvalidShapesBeforeStalenessComparison() {
    var binding = binding(new JsonArray(List.of()), "current", "cut", MEMBER, CONSTRAINTS);
    for (String malformed :
        List.of(
            "{\"protectionsForNewElement\":null}",
            "{\"protectionsForNewElement\":[[\"well\"]]}",
            "{\"protectionsForNewElement\":[[\"well\",[[1,0,0],[0,0,0]]]]}",
            "{\"protectionsForNewElement\":[[\"well\",[[0,0,0],[1,1,1]]],"
                + "[\"well\",[[1,1,1],[2,2,2]]]]}",
            "{\"protectionsForNewElement\":[[\"well\",[[0,0,0],[1,1,1]]],"
                + "[\"annex\",[[1,1,1],[2,2,2]]]]}",
            "{\"areas\":null,\"world\":[]}",
            "{\"areas\":null,\"world\":[[\"entity\",[2147483648,0,0],false]]}",
            "{\"areas\":null,\"world\":[[\"entity\",[0,0,0],false],[\"entity\",[0,0,0],false]]}",
            "{\"areas\":null,\"world\":[[\"state\",[0,0,0],null],[\"entity\",[0,0,0],null]]}",
            "{\"areas\":null,\"world\":[[\"entity\",[0,0,0],false],[\"state\",[0,0,0],null]]}",
            "{\"areas\":[[\"cut\"],[[\"other\",\"fill\",\"area\",[[0,0,0],[1,1,1]]]]],\"world\":[]}",
            "{\"areas\":[[\"fill\",\"cut\"],[]],\"world\":[]}")) {
      byte[] context =
          SolvedContext.of(
              binding, "current", MEMBER, parse(malformed), EditorResult.ProtectionsRead.ASKED);
      assertTrue(SolvedData.read(SolvedData.write(context, new byte[0])).isEmpty(), malformed);
    }
  }

  /// Supplies one solved member for the planner to validate.
  private static Site site(String target, String kind, String member, Box bounds) {
    var element =
        new Site.Extension(
            target,
            AT,
            COMPONENT,
            kind,
            Map.of(member, new Site.MemberValue.DataFileValue(DATA)),
            Map.of());
    return new Site(
        "minecraft:overworld", bounds, List.of(), List.of(element), List.of(), List.of());
  }
}
