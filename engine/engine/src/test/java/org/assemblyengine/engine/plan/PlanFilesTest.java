package org.assemblyengine.engine.plan;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.GRASS;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.grass;
import static org.assemblyengine.engine.plan.PlanData.lantern;
import static org.assemblyengine.engine.plan.PlanData.lever;
import static org.assemblyengine.engine.plan.PlanData.tallGrass;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins the files of a plan and its identity: which files there are, what each holds, how the cells
/// are split into chunk files, and how the manifest and the plan id are made from them. Expected
/// bytes are written out here, and fingerprints are taken of them. It covers the `rule_margin`
/// member too.
class PlanFilesTest {
  private static final String SNAPSHOT = fingerprint("snapshot");
  private static final String BUILD = fingerprint("build");
  private static final byte[] REGISTRY = "{\"registry\":1}".getBytes(StandardCharsets.UTF_8);
  private static final Content CHEST =
      new Content.WithPayload(
          "minecraft:chest", Map.of("facing", "north"), "CgAACQAFSXRlbXMAAAAAAAA=");

  private static final String STONE_JSON = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  private static final String DIRT_JSON = "{\"block\":\"minecraft:dirt\",\"properties\":{}}";
  private static final String AIR_JSON = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String CHEST_JSON =
      "{\"block\":\"minecraft:chest\",\"payload\":\"CgAACQAFSXRlbXMAAAAAAAA=\","
          + "\"properties\":{\"facing\":\"north\"}}";

  private static final String FLOOR_OWNER =
      "\"owner\":{\"element\":\"floor\",\"role\":\"core:base\"}";
  private static final String WALL_OWNER =
      "\"owner\":{\"element\":\"wall\",\"role\":\"core:base\"}";
  // A role no kernel element owns under, so that the manifest lists a role with other declarations
  // than `core:base`'s.
  private static final PlanCell.Role TRIM = new PlanCell.Role("test:trim", "edge", true);

  // In the order the planner gives: ascending y, then z, then x. The cells are in the chunks
  // [-1, 0], [1, -2], [0, 0] and [0, 0].
  private static final List<WriteCell> CELLS =
      List.of(
          write(new Position(-1, 0, 0), CHEST, STONE, "floor"),
          write(new Position(20, 1, -17), AIR, DIRT, "wall"),
          write(new Position(0, 1, 0), AIR, STONE, "floor"),
          new WriteCell(
              new Position(1, 1, 0),
              AIR,
              DIRT,
              Optional.of(new PlanCell.Owner("wall", TRIM)),
              List.of()));

  // The elements are out of name order, which the manifest does not keep.
  private static final Site SITE =
      new Site(
          "minecraft:overworld",
          PlanData.BOUNDS,
          List.of(
              element("wall", "minecraft:dirt", new Position(0, 9, 0), new Position(0, 9, 0)),
              element("floor", "minecraft:stone", new Position(0, 8, 0), new Position(0, 8, 0))),
          List.of(),
          List.of(),
          List.of(
              new Site.ModelFile("floor.ae", fingerprint("floor")),
              new Site.ModelFile("site.ae", fingerprint("site"))));

  private static String fingerprint(String text) {
    return Fingerprint.of(text.getBytes(StandardCharsets.UTF_8)).text();
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private static PlanFiles.Built build(
      Site site, String snapshot, String build, List<WriteCell> cells) {
    return of(site, snapshot, REGISTRY, withoutConflicts(cells, List.of(), List.of()), build);
  }

  // What the planner gives when no two elements conflict and no contributor wrote a report.
  private static CellPlanner.Planned withoutConflicts(
      List<WriteCell> cells, List<ConfirmCell> confirms, List<Finding> findings) {
    return new CellPlanner.Planned(
        cells, confirms, List.of(), findings, Collections.emptySortedMap(), List.of());
  }

  // A plan made without `--stage`, its units in the order the planner gives.
  private static PlanFiles.Built of(
      Site site, String snapshot, byte[] dump, CellPlanner.Planned planned, String build) {
    return files(
        new PlanFiles.Source(site, List.of(), snapshot, dump),
        planning(planned, Releases.NONE, OptionalInt.empty()),
        build);
  }

  // The bytes of the plan compiled from the source and planning, as publication produces them.
  private static PlanFiles.Built files(
      PlanFiles.Source source, PlanFiles.Planning planning, String build) {
    return CompiledPlan.of(source, planning, build).files();
  }

  // What planning gave for the planned cells, its units in the order the planner gives.
  private static PlanFiles.Planning planning(
      CellPlanner.Planned planned, Releases releases, OptionalInt ruleMargin) {
    return new PlanFiles.Planning(order(planned), Optional.empty(), planned, releases, ruleMargin);
  }

  private static PlanFiles.Planning stagedPlanning(
      CellPlanner.Planned planned, Staging staging, Releases releases, OptionalInt ruleMargin) {
    return new PlanFiles.Planning(
        order(planned), Optional.of(staging), planned, releases, ruleMargin);
  }

  // No test of plan serialization declares a falling family.
  private static List<List<WriteCell>> order(CellPlanner.Planned planned) {
    var capture = new WriteOrder.Capture(Long.MAX_VALUE, ignored -> Optional.of(WriteCell.AIR));
    var ordered =
        (WriteOrder.Result.Ordered)
            WriteOrder.of(planned.cells(), PlanData.supported(), Set.of(), capture);
    return ordered.units();
  }

  @Test
  void aStagedPlanHasItsStagesFileFingerprintedInsideThePlanId() {
    PlanFiles.Built unstaged = build(SITE, SNAPSHOT, BUILD, CELLS);
    var planned = withoutConflicts(CELLS, List.of(), List.of());
    var staging = new Staging(2, List.of(2, 2));

    PlanFiles.Built staged =
        files(
            new PlanFiles.Source(SITE, List.of(), SNAPSHOT, REGISTRY),
            stagedPlanning(planned, staging, Releases.NONE, OptionalInt.empty()),
            BUILD);

    // Stored uncompressed, as canonical JSON.
    String stages = "{\"max_cells\":2,\"stages\":[2,2]}";
    assertEquals(stages, new String(staged.files().get("stages.json"), StandardCharsets.UTF_8));
    assertEquals(null, unstaged.files().get("stages.json"));

    // `files` fingerprints it, so the plan id names it.
    assertTrue(
        manifest(staged).contains("\"stages.json\":\"" + fingerprint(stages) + "\""),
        manifest(staged));
    assertNotEquals(unstaged.planId(), staged.planId());
  }

  // The units of a plan of the cells, which are in the order the planner gives.
  private static String units(List<WriteCell> cells) throws IOException {
    return text(build(SITE, SNAPSHOT, BUILD, cells).files().get("order.json"));
  }

  @Test
  void aPlanHasTheManifestTheRegistryTheOrderAndOneFileForEachChunkWithACell() {
    PlanFiles.Built plan = build(SITE, SNAPSHOT, BUILD, CELLS);

    assertEquals(
        List.of(
            "manifest.json",
            "cells/c.-1.0.json",
            "cells/c.0.0.json",
            "cells/c.1.-2.json",
            "order.json",
            "registry.json"),
        plan.files().keySet().stream().toList());
  }

  @Test
  void theRegistryFileIsTheBytesOfTheStoredDumpAndEachOtherFileIsCanonicalJson()
      throws IOException {
    PlanFiles.Built plan = build(SITE, SNAPSHOT, BUILD, CELLS);

    assertArrayEquals(REGISTRY, plan.files().get("registry.json"));

    assertEquals(
        "[{\"at\":[-1,0,0],\"from\":"
            + CHEST_JSON
            + ",\"kind\":\"write\","
            + FLOOR_OWNER
            + ",\"to\":"
            + STONE_JSON
            + "}]",
        text(plan.files().get("cells/c.-1.0.json")));
    assertEquals(
        "[{\"at\":[20,1,-17],\"from\":"
            + AIR_JSON
            + ",\"kind\":\"write\","
            + WALL_OWNER
            + ",\"to\":"
            + DIRT_JSON
            + "}]",
        text(plan.files().get("cells/c.1.-2.json")));
  }

  @Test
  void aCellFileHoldsTheCellsOfItsChunkInTheOrderOfTheCellsEachWithItsOwner() throws IOException {
    PlanFiles.Built plan = build(SITE, SNAPSHOT, BUILD, CELLS);

    // The two cells of the chunk have different elements and roles.
    assertEquals(
        "[{\"at\":[0,1,0],\"from\":"
            + AIR_JSON
            + ",\"kind\":\"write\","
            + FLOOR_OWNER
            + ",\"to\":"
            + STONE_JSON
            + "},{\"at\":[1,1,0],\"from\":"
            + AIR_JSON
            + ",\"kind\":\"write\",\"owner\":{\"element\":\"wall\",\"role\":\"test:trim\"},\"to\":"
            + DIRT_JSON
            + "}]",
        text(plan.files().get("cells/c.0.0.json")));
  }

  @Test
  void aCellPlannedToAirIsAClearCellWithNoTo() throws IOException {
    // Air with no property is a clear cell, owned or not, and cave air, another
    // block, is a write cell. A clear cell is still a unit of the order.
    Content caveAir = new Content.Plain("minecraft:cave_air", Map.of());
    PlanFiles.Built plan =
        build(
            SITE,
            SNAPSHOT,
            BUILD,
            List.of(
                write(new Position(0, 1, 0), STONE, AIR, "floor"),
                new WriteCell(new Position(1, 1, 0), DIRT, AIR, Optional.empty(), List.of()),
                write(new Position(2, 1, 0), STONE, caveAir, "floor")));

    assertEquals(
        "[{\"at\":[0,1,0],\"from\":"
            + STONE_JSON
            + ",\"kind\":\"clear\","
            + FLOOR_OWNER
            + "},{\"at\":[1,1,0],\"from\":"
            + DIRT_JSON
            + ",\"kind\":\"clear\",\"owner\":null},{\"at\":[2,1,0],\"from\":"
            + STONE_JSON
            + ",\"kind\":\"write\","
            + FLOOR_OWNER
            + ",\"to\":{\"block\":\"minecraft:cave_air\",\"properties\":{}}}]",
        text(plan.files().get("cells/c.0.0.json")));

    assertEquals(
        "{\"units\":[[[0,1,0]],[[1,1,0]],[[2,1,0]]]}", text(plan.files().get("order.json")));
  }

  @Test
  void theOrderHasOneCellToAUnitInTheOrderOfTheCells() throws IOException {
    PlanFiles.Built plan = build(SITE, SNAPSHOT, BUILD, CELLS);

    assertEquals(
        "{\"units\":[[[-1,0,0]],[[20,1,-17]],[[0,1,0]],[[1,1,0]]]}",
        text(plan.files().get("order.json")));
  }

  @Test
  void aLeverOnAWallIsOrderedAfterTheWall() throws IOException {
    // The sandbox demo's lever and its wall: the lever comes first by z, and faces north, so it
    // hangs on the cell to its south.
    List<WriteCell> cells =
        List.of(
            write(new Position(5, -59, 7), AIR, lever("wall", "north"), "lever"),
            write(new Position(5, -59, 8), AIR, STONE, "wall"));

    assertEquals("{\"units\":[[[5,-59,8]],[[5,-59,7]]]}", units(cells));
  }

  @Test
  void aHangingLanternIsOrderedAfterTheBlockAboveIt() throws IOException {
    // The dirt is ready from the start and comes before the stone, and the lantern waits for the
    // stone above it.
    List<WriteCell> cells =
        List.of(
            write(new Position(0, 1, 0), AIR, lantern(true), "lantern"),
            write(new Position(1, 1, 0), AIR, DIRT, "dirt"),
            write(new Position(0, 2, 0), AIR, STONE, "stone"));

    assertEquals("{\"units\":[[[1,1,0]],[[0,2,0]],[[0,1,0]]]}", units(cells));
  }

  @Test
  void aSupportedCellComesRightAfterItsSupportWhenNothingBeforeItIsWaiting() throws IOException {
    // The lever waits for the stone at z 2, and then comes first of what is left by z.
    List<WriteCell> cells =
        List.of(
            write(new Position(0, 0, 1), AIR, lever("wall", "north"), "lever"),
            write(new Position(0, 0, 2), AIR, STONE, "stone"),
            write(new Position(0, 0, 3), AIR, DIRT, "dirt"));

    assertEquals("{\"units\":[[[0,0,2]],[[0,0,1]],[[0,0,3]]]}", units(cells));
  }

  @Test
  void aSupportOutsideThePlanLeavesTheBottomUpOrder() throws IOException {
    // A standing lantern on a cell the plan does not write, and a lever on the floor of a cell the
    // plan writes before it: neither has to wait.
    List<WriteCell> cells =
        List.of(
            write(new Position(3, 0, 0), AIR, lantern(false), "lantern"),
            write(new Position(0, 1, 0), AIR, STONE, "stone"),
            write(new Position(0, 2, 0), AIR, lever("floor", "east"), "lever"));

    assertEquals("{\"units\":[[[3,0,0]],[[0,1,0]],[[0,2,0]]]}", units(cells));
  }

  @Test
  void cellsThatHoldEachOtherUpKeepTheBottomUpOrderAndWhatHangsOnThemWaits() throws IOException {
    // The levers at z 1 and z 2 hang on each other, a cycle, so neither waits for the other. The
    // lever at z 0 hangs on the one at z 1 and comes right after it, though it is first by z.
    List<WriteCell> cells =
        List.of(
            write(new Position(0, 0, 0), AIR, lever("wall", "north"), "first"),
            write(new Position(1, 0, 0), AIR, STONE, "stone"),
            write(new Position(0, 0, 1), AIR, lever("wall", "north"), "second"),
            write(new Position(0, 0, 2), AIR, lever("wall", "south"), "third"));

    assertEquals("{\"units\":[[[1,0,0]],[[0,0,1]],[[0,0,0]],[[0,0,2]]]}", units(cells));
  }

  @Test
  void aRemovedCellComesBeforeTheCellItsFromStandsOn() throws IOException {
    // Short grass on a grass block that becomes stone: the grass goes first, though it is above.
    List<WriteCell> cells =
        List.of(
            write(new Position(0, 0, 0), GRASS, STONE, "ground"),
            write(new Position(0, 1, 0), grass(), AIR, "grass"));

    assertEquals("{\"units\":[[[0,1,0]],[[0,0,0]]]}", units(cells));
  }

  @Test
  void theHalvesOfABlockThatIsRemovedAreOneUnitFromTheBottomUp() throws IOException {
    // The lower half's `from` has its partner in the unit. The upper half stands only on the lower
    // half, its partner, so it has no support and the unit holds nothing back.
    List<WriteCell> cells =
        List.of(
            write(new Position(0, 1, 0), tallGrass("lower"), AIR, "lower"),
            write(new Position(0, 2, 0), tallGrass("upper"), AIR, "upper"));

    assertEquals("{\"units\":[[[0,1,0],[0,2,0]]]}", units(cells));
  }

  @Test
  void theHalvesOfABlockRemovedWithItsFloorComeBeforeTheFloor() throws IOException {
    // The lower half's `from` stands on the grass block, so the unit of the halves holds the grass
    // block's back and goes first, though the grass block is lower. The game then never removes
    // the lower half for want of its floor, which would drop its item.
    List<WriteCell> cells =
        List.of(
            write(new Position(0, 0, 0), GRASS, AIR, "floor"),
            write(new Position(0, 1, 0), tallGrass("lower"), AIR, "lower"),
            write(new Position(0, 2, 0), tallGrass("upper"), AIR, "upper"));

    assertEquals("{\"units\":[[[0,1,0],[0,2,0]],[[0,0,0]]]}", units(cells));
  }

  @Test
  void theHalvesOfABlockThatIsPlacedAreOneUnitFromTheTopDown() throws IOException {
    // The lower half's `from` is air, which has no partner.
    List<WriteCell> halves =
        List.of(
            write(new Position(0, 1, 0), AIR, tallGrass("lower"), "lower"),
            write(new Position(0, 2, 0), AIR, tallGrass("upper"), "upper"));
    // Two lower halves: the `to` of the one below has the one above as its partner, and the `to`
    // of that one names the cell above it, which is not in the plan.
    List<WriteCell> stacked =
        List.of(
            write(new Position(0, 1, 0), AIR, tallGrass("lower"), "below"),
            write(new Position(0, 2, 0), AIR, tallGrass("lower"), "above"));

    assertEquals("{\"units\":[[[0,2,0],[0,1,0]]]}", units(halves));
    assertEquals("{\"units\":[[[0,2,0],[0,1,0]]]}", units(stacked));
  }

  @Test
  void aCellRemovedFromAHalfComesBeforeTheWholeUnit() throws IOException {
    // A lever on the upper half of tall grass, at its north, all removed: the lever's unit comes
    // first though the unit of the halves has the lower cell.
    List<WriteCell> cells =
        List.of(
            write(new Position(0, 0, 0), tallGrass("lower"), AIR, "lower"),
            write(new Position(0, 1, -1), lever("wall", "north"), AIR, "lever"),
            write(new Position(0, 1, 0), tallGrass("upper"), AIR, "upper"));

    assertEquals("{\"units\":[[[0,1,-1]],[[0,0,0],[0,1,0]]]}", units(cells));
  }

  @Test
  void theManifestFingerprintsEveryFileButItself() throws IOException {
    PlanFiles.Built plan = build(SITE, SNAPSHOT, BUILD, CELLS);
    // The ordinary plan's ID at cdb14b70f binds every file fingerprint.
    assertEquals("p-e3ee35747b1cf485", plan.planId());

    var prints = new ArrayList<String>();
    for (String path :
        List.of("cells/c.-1.0.json", "cells/c.0.0.json", "cells/c.1.-2.json", "order.json")) {
      prints.add("\"" + path + "\":\"" + fingerprint(text(plan.files().get(path))) + "\"");
    }
    prints.add("\"registry.json\":\"" + fingerprint("{\"registry\":1}") + "\"");
    String files = "{" + String.join(",", prints) + "}";

    String model =
        fingerprint(
            "[[\"floor.ae\",\""
                + fingerprint("floor")
                + "\"],[\"site.ae\",\""
                + fingerprint("site")
                + "\"]]");

    // Every element by name in code point order, and each role an
    // owner names once, with its class and scoped flag.
    String elements = "\"elements\":[\"floor\",\"wall\"]";
    String roles =
        "\"roles\":{\"core:base\":{\"class\":\"body\",\"scoped\":false},"
            + "\"test:trim\":{\"class\":\"edge\",\"scoped\":true}}";

    String identity =
        "{\"blocking\":false,\"dimension\":\"minecraft:overworld\","
            + elements
            + ",\"files\":"
            + files
            + ",\"model\":\""
            + model
            + "\","
            + roles
            + "}";
    String planId = "p-" + fingerprint(identity).substring("sha256:".length(), 7 + 16);

    String manifest = new String(plan.files().get("manifest.json"), StandardCharsets.UTF_8);

    assertEquals(planId, plan.planId());
    assertEquals(
        "{\"blocking\":false,\"dimension\":\"minecraft:overworld\","
            + elements
            + ",\"files\":"
            + files
            + ",\"info\":{\"engine\":{\"build\":\""
            + BUILD
            + "\"},\"snapshot\":\""
            + SNAPSHOT
            + "\"},\"model\":\""
            + model
            + "\",\"plan_id\":\""
            + planId
            + "\","
            + roles
            + "}",
        manifest);
  }

  @Test
  void theFactsOfTheRunAreOutsideThePlanId() {
    PlanFiles.Built first = build(SITE, SNAPSHOT, BUILD, CELLS);
    PlanFiles.Built other = build(SITE, fingerprint("another"), fingerprint("other"), CELLS);

    assertEquals(first.planId(), other.planId());
    assertNotEquals(
        new String(first.files().get("manifest.json"), StandardCharsets.UTF_8),
        new String(other.files().get("manifest.json"), StandardCharsets.UTF_8));
  }

  @Test
  void whatThePlanSaysAndWhatItWasCompiledFromAreInsideThePlanId() {
    PlanFiles.Built first = build(SITE, SNAPSHOT, BUILD, CELLS);
    var otherModel =
        new Site(
            "minecraft:overworld",
            SITE.bounds(),
            List.of(),
            List.of(),
            List.of(),
            List.of(new Site.ModelFile("site.ae", fingerprint("site"))));
    var otherDimension =
        new Site(
            "minecraft:the_nether",
            SITE.bounds(),
            SITE.elements(),
            List.of(),
            SITE.protections(),
            SITE.files());
    var otherElements =
        new Site(
            "minecraft:overworld",
            SITE.bounds(),
            List.of(
                element("floor", "minecraft:stone", new Position(0, 8, 0), new Position(0, 8, 0))),
            List.of(),
            SITE.protections(),
            SITE.files());
    List<WriteCell> fewer = CELLS.subList(0, 3);
    var otherOwners = new ArrayList<>(CELLS);
    otherOwners.set(0, write(new Position(-1, 0, 0), CHEST, STONE, "wall"));

    assertNotEquals(first.planId(), build(otherModel, SNAPSHOT, BUILD, CELLS).planId());
    assertNotEquals(first.planId(), build(otherDimension, SNAPSHOT, BUILD, CELLS).planId());
    assertNotEquals(first.planId(), build(otherElements, SNAPSHOT, BUILD, CELLS).planId());
    assertNotEquals(first.planId(), build(SITE, SNAPSHOT, BUILD, fewer).planId());
    assertNotEquals(first.planId(), build(SITE, SNAPSHOT, BUILD, otherOwners).planId());
    assertNotEquals(
        first.planId(),
        of(
                SITE,
                SNAPSHOT,
                "{\"registry\":2}".getBytes(StandardCharsets.UTF_8),
                withoutConflicts(CELLS, List.of(), List.of()),
                BUILD)
            .planId());
  }

  @Test
  void aPlanWithAFindingBlocksAndTheBlockingIsInsideThePlanId() {
    var finding = new Finding.Named(Code.PLAN_CELLS, Cause.PROTECTED, Place.NONE, "floor");
    PlanFiles.Built clear = build(SITE, SNAPSHOT, BUILD, CELLS);

    PlanFiles.Built blocking =
        of(SITE, SNAPSHOT, REGISTRY, withoutConflicts(CELLS, List.of(), List.of(finding)), BUILD);

    // Everything else is the same, so the id differs only by what `blocking` says.
    assertEquals(
        manifest(clear).replace("\"blocking\":false", "\"blocking\":true"), manifest(blocking));
    assertNotEquals(clear.planId(), blocking.planId());
  }

  private static String manifest(PlanFiles.Built plan) {
    return new String(plan.files().get("manifest.json"), StandardCharsets.UTF_8)
        .replace(plan.planId(), "<id>");
  }

  @Test
  void theManifestHasARuleMarginExactlyWhenOneIsGivenAndItIsInsideThePlanId() {
    var planned = withoutConflicts(CELLS, List.of(), List.of());
    var source = new PlanFiles.Source(SITE, List.of(), SNAPSHOT, REGISTRY);
    PlanFiles.Built none =
        files(source, planning(planned, Releases.NONE, OptionalInt.empty()), BUILD);
    PlanFiles.Built one = files(source, planning(planned, Releases.NONE, OptionalInt.of(1)), BUILD);

    // The member is there only when a margin is, and the id names it.
    assertFalse(manifest(none).contains("rule_margin"));
    assertTrue(manifest(one).endsWith(",\"rule_margin\":1}"), manifest(one));
    assertNotEquals(none.planId(), one.planId());
  }

  @Test
  void floatingJsonHoldsTheFloatingComponentsAndOnlyThenIsThereOne() {
    var standing = withoutConflicts(CELLS, List.of(), List.of());
    var floating =
        new CellPlanner.Planned(
            CELLS,
            List.of(),
            List.of(),
            List.of(),
            Collections.emptySortedMap(),
            List.of(
                List.of(
                    new org.assemblyengine.extension.api.space.Position(-1, 0, 0),
                    new org.assemblyengine.extension.api.space.Position(0, 1, 0)),
                List.of(new org.assemblyengine.extension.api.space.Position(20, 1, -17))));
    var source = new PlanFiles.Source(SITE, List.of(), SNAPSHOT, REGISTRY);
    PlanFiles.Built none =
        files(source, planning(standing, Releases.NONE, OptionalInt.empty()), BUILD);
    PlanFiles.Built some =
        files(source, planning(floating, Releases.NONE, OptionalInt.empty()), BUILD);

    assertFalse(none.files().containsKey("floating.json"));
    assertEquals(
        "{\"components\":[[[-1,0,0],[0,1,0]],[[20,1,-17]]]}",
        text(some.files().get("floating.json")));
    assertTrue(manifest(some).contains("\"floating.json\":\"sha256:"), manifest(some));
    assertNotEquals(none.planId(), some.planId());
  }

  @Test
  void theManifestHasReleasesExactlyWhenThePlanReleasesAndTheIdNamesThem() {
    var planned = withoutConflicts(CELLS, List.of(), List.of());
    var source = new PlanFiles.Source(SITE, List.of(), SNAPSHOT, REGISTRY);
    var gateAndWall = List.of("gate", "wall");
    PlanFiles.Built none =
        files(source, planning(planned, Releases.NONE, OptionalInt.empty()), BUILD);
    PlanFiles.Built released =
        files(source, planning(planned, new Releases(gateAndWall, 7), OptionalInt.empty()), BUILD);
    PlanFiles.Built later =
        files(source, planning(planned, new Releases(gateAndWall, 8), OptionalInt.empty()), BUILD);

    // The members are there only when a name is, so a plan with none
    // keeps its id, and the id names both: the same names released through another
    // receipt are another plan.
    assertFalse(manifest(none).contains("releases"));
    assertFalse(manifest(none).contains("released_through"));
    assertTrue(manifest(released).contains("\"releases\":[\"gate\",\"wall\"]"), manifest(released));
    assertTrue(manifest(released).contains("\"released_through\":7"), manifest(released));
    assertNotEquals(none.planId(), released.planId());
    assertNotEquals(released.planId(), later.planId());
  }

  @Test
  void aConfirmCellIsInItsChunksFileInOrderWithTheWritesHasNoToAndNoUnit() throws IOException {
    // The confirm cell at y 0 comes before the write at y 1 in the chunk's file, though the planner
    // gives the two kinds in two lists.
    List<WriteCell> writes = List.of(write(new Position(0, 1, 0), AIR, STONE, "floor"));
    var footing =
        new ConfirmCell(
            new Position(1, 0, 0), STONE, new PlanCell.Owner("wall", PlanCell.Role.BASE));
    var lone = new ConfirmCell(new Position(20, 0, 0), DIRT, new PlanCell.Owner("wall", TRIM));

    PlanFiles.Built plan =
        of(
            SITE,
            SNAPSHOT,
            REGISTRY,
            withoutConflicts(writes, List.of(footing, lone), List.of()),
            BUILD);

    // A confirm cell's `from` and owner, and no `to`.
    assertEquals(
        "[{\"at\":[1,0,0],\"from\":"
            + STONE_JSON
            + ",\"kind\":\"confirm\","
            + WALL_OWNER
            + "},"
            + "{\"at\":[0,1,0],\"from\":"
            + AIR_JSON
            + ",\"kind\":\"write\","
            + FLOOR_OWNER
            + ",\"to\":"
            + STONE_JSON
            + "}]",
        text(plan.files().get("cells/c.0.0.json")));

    // A chunk with only a confirm cell has a cell file too.
    assertEquals(
        "[{\"at\":[20,0,0],\"from\":"
            + DIRT_JSON
            + ",\"kind\":\"confirm\",\"owner\":{\"element\":\"wall\",\"role\":\"test:trim\"}}]",
        text(plan.files().get("cells/c.1.0.json")));

    // No unit holds a confirm cell, and the role only a confirm cell's owner names
    // is listed.
    assertEquals("{\"units\":[[[0,1,0]]]}", text(plan.files().get("order.json")));
    assertTrue(
        manifest(plan).endsWith("\"test:trim\":{\"class\":\"edge\",\"scoped\":true}}}"),
        manifest(plan));
  }

  @Test
  void aConflictCellHasItsContendersAndNoUnitAndACoOwnedCellHasItsCoOwners() throws IOException {
    // The conflict at y 0 comes before the write at y 1 in the chunk's file, though the planner
    // gives the two kinds in two lists.
    var coOwned =
        new WriteCell(
            new Position(0, 1, 0),
            AIR,
            STONE,
            Optional.of(new PlanCell.Owner("wall", TRIM)),
            List.of("floor"));
    var conflict = new ConflictCell(new Position(1, 0, 0), List.of("floor", "wall"));

    PlanFiles.Built plan =
        of(
            SITE,
            SNAPSHOT,
            REGISTRY,
            new CellPlanner.Planned(
                List.of(coOwned),
                List.of(),
                List.of(conflict),
                List.of(),
                Collections.emptySortedMap(),
                List.of()),
            BUILD);

    // `co_owners` sorts before `from`, and a conflict cell has
    // `elements` and no `from`, `to` or `owner`.
    assertEquals(
        "[{\"at\":[1,0,0],\"elements\":[\"floor\",\"wall\"],\"kind\":\"conflict\"},"
            + "{\"at\":[0,1,0],\"co_owners\":[\"floor\"],\"from\":"
            + AIR_JSON
            + ",\"kind\":\"write\",\"owner\":{\"element\":\"wall\",\"role\":\"test:trim\"},\"to\":"
            + STONE_JSON
            + "}]",
        text(plan.files().get("cells/c.0.0.json")));

    // No unit holds a conflict cell, and a co-owner names no role, so only the owner's is listed.
    assertEquals("{\"units\":[[[0,1,0]]]}", text(plan.files().get("order.json")));
    assertTrue(
        manifest(plan).endsWith(",\"roles\":{\"test:trim\":{\"class\":\"edge\",\"scoped\":true}}}"),
        manifest(plan));
  }

  @Test
  void laterOwnersOverwriteTheDeclarationOfTheSameRole() {
    var first = new PlanCell.Role("test:trim", "body", false);
    var later = new PlanCell.Role("test:trim", "edge", true);
    var cells =
        List.of(
            new WriteCell(
                new Position(0, 0, 0),
                AIR,
                STONE,
                Optional.of(new PlanCell.Owner("floor", first)),
                List.of()),
            new WriteCell(
                new Position(1, 0, 0),
                AIR,
                STONE,
                Optional.of(new PlanCell.Owner("wall", later)),
                List.of()));

    String manifest = manifest(build(SITE, SNAPSHOT, BUILD, cells));

    assertTrue(
        manifest.endsWith(",\"roles\":{\"test:trim\":{\"class\":\"edge\",\"scoped\":true}}}"),
        manifest);
  }

  @Test
  void aPlanOfNoCellsHasNoCellFileAndAnEmptyOrder() throws IOException {
    // Compare each build against the empty plan recorded at cdb14b70f.
    String expected =
        """
        {"blocking":false,"dimension":"minecraft:overworld","elements":["floor","wall"],\
        "files":{"order.json":"sha256:4e4d3e3621e5f53c45f827e3b7c53929b87963fc2e4971ec0d6c219c9429cfaf",\
        "registry.json":"sha256:4536824e885037f03e4ed66ae2f79f0ae7712ea114127d9233bae31282d4dd0f"},\
        "info":{"engine":{"build":"sha256:44575cf5b28512d75644bf54a517dcef304ff809fd511747621b4d64f19aac66"},\
        "snapshot":"sha256:16a0eeb0791b6c92451fd284dd9f599e0a7dbe7f6ebea6e2d2d06c7f74aec112"},\
        "model":"sha256:ed0bbb9454be0034888488a136b19426292e15f29369b8557a0c7889ecf44497",\
        "plan_id":"p-e3f5037dcea44659","roles":{}}\
        """;
    for (var plan :
        List.of(build(SITE, SNAPSHOT, BUILD, List.of()), build(SITE, SNAPSHOT, BUILD, List.of()))) {
      assertEquals("p-e3f5037dcea44659", plan.planId());
      assertEquals(
          List.of("manifest.json", "order.json", "registry.json"),
          plan.files().keySet().stream().toList());
      assertArrayEquals(
          expected.getBytes(StandardCharsets.UTF_8), plan.files().get("manifest.json"));
      assertEquals("{\"units\":[]}", text(plan.files().get("order.json")));
      assertEquals("{\"registry\":1}", text(plan.files().get("registry.json")));
    }
  }

  @Test
  void aPlanOfNoCellsStillListsEveryElementAndNoRole() {
    // An element with no cell is listed, and no owner names a role.
    String manifest = manifest(build(SITE, SNAPSHOT, BUILD, List.of()));

    assertTrue(manifest.contains("\"elements\":[\"floor\",\"wall\"],"), manifest);
    assertTrue(manifest.endsWith(",\"roles\":{}}"), manifest);
  }

  @Test
  void anExtensionElementIsListedAndACellNoElementOwnsHasANullOwnerAndNoRole() throws IOException {
    var site =
        new Site(
            SITE.dimension(),
            SITE.bounds(),
            SITE.elements(),
            List.of(
                new Site.Extension(
                    "gate",
                    new Place.Position("site.ae", 3, 7),
                    "fixture.shapes",
                    "slab",
                    Map.of(),
                    Map.of())),
            SITE.protections(),
            SITE.files());
    List<WriteCell> writes =
        List.of(new WriteCell(new Position(0, 1, 0), STONE, AIR, Optional.empty(), List.of()));

    PlanFiles.Built plan = build(site, SNAPSHOT, BUILD, writes);

    // The extension element is listed by name with the
    // others, the cell's owner is null, and no role is listed since no owner names one. The cell
    // is planned to air, so it is a clear cell.
    assertEquals(
        "[{\"at\":[0,1,0],\"from\":" + STONE_JSON + ",\"kind\":\"clear\",\"owner\":null}]",
        text(plan.files().get("cells/c.0.0.json")));

    String manifest = manifest(plan);
    assertTrue(manifest.contains("\"elements\":[\"floor\",\"gate\",\"wall\"],"), manifest);
    assertTrue(manifest.endsWith(",\"roles\":{}}"), manifest);
  }
}
