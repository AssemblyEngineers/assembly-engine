package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.ownership.OwnershipHistory;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Ends the ownership of standing blocks through `ae`, or leaves it unjudgeable, and asks what a
/// plan then says of a solve that was saved before.
class SolverBuildersLifecycleConformanceTest {
  private static final String ARCH = "lamps arch { box = { min = [0, 64, 0] max = [1, 64, 0] } }";
  private static final String POST = "lamps post { box = { min = [5, 64, 0] max = [5, 64, 0] } }";
  private static final String TUFT = "lamps tuft { box = { min = [3, 64, 0] max = [3, 64, 0] } }";
  private static final String BRIDGE =
      "bridge bridge { box = { min = [0, 64, 0] max = [7, 64, 0] } }";

  private static final String ALL =
      """
      0,64,0 arch false
      1,64,0 arch false
      5,64,0 post false
      """;

  @TempDir Path directory;

  @Test
  void originalProposalRequiresTheExactHistoryAtAcceptance() throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("review"));
    site.design(ARCH, POST);
    site.build(site.snapshot(List.of()));
    site.design(ARCH, POST, BRIDGE);
    var snapshot = site.laterSnapshot(lamps());
    var run =
        CaseFiles.run(
            site.stored(
                snapshot,
                "--json",
                "solve",
                "bridge",
                "--component",
                BuilderSite.COMPONENT,
                "--solver",
                "original"),
            site.root());
    assertEquals(0, run.status(), run::printed);
    var json = new ObjectMapper();
    var result = json.readTree(run.out().lines().toList().getLast()).path("result");
    SolveGuardConformanceTest.guard(result);
    var selectors = site.stored(snapshot);
    var open = json.createObjectNode();
    SolveGuardConformanceTest.check(site.root(), List.of(result), open, true, selectors);
    var receipt = site.receipt(1);
    Files.writeString(receipt, Files.readString(receipt).replace("\"sandbox\"", "\"other\""));
    var refusal =
        SolveGuardConformanceTest.check(site.root(), List.of(result), open, false, selectors);
    assertTrue(refusal.path("reason").asString().contains("original-block"), refusal::toString);
  }

  @Test
  void originalSurvivesTheBuildButAnIndependentReadGoesStale() throws IOException {
    for (String solver : List.of("original", "standing")) {
      var site = BuilderSite.installWorld(directory.resolve(solver));
      site.design(ARCH, POST, BRIDGE);
      var before = site.snapshot(List.of());
      site.solve("bridge", solver, before);
      var saved = Files.readAllBytes(site.root().resolve("bay/data/solved/bridge.answer"));
      var envelope = org.assemblyengine.engine.plan.element.SolvedData.read(saved).orElseThrow();
      assertEquals(9, envelope.originalBlocks().orElseThrow().rows().size());
      assertTrue(envelope.firstBlocks().isEmpty());
      site.build(before);
      var blocks = lamps();
      blocks.add(rail());
      var after = site.laterSnapshot(blocks);
      assertEquals(
          solver.equals("standing") ? List.of("bay.bridge") : List.of(), site.stale(after));
      assertEquals(solver.equals("standing") ? "STALE" : "CURRENT", editorState(site, after));
      site.solve("bridge", "original", after);
      assertTrue(site.answers().contains("0,64,0 minecraft:air\n"));
      assertEquals(List.of(), site.stale(after));
      assertEquals(List.of("bay.bridge"), site.stale(site.snapshot(blocks)));
    }
  }

  @Test
  void aBlockPutBackAfterAcceptedDriftIsNoLongerTheElements() throws IOException {
    var site = solved();
    String standing = site.snapshot(lamps());
    var broken = lamps();
    broken.removeFirst();
    var accepted =
        CaseFiles.run(
            List.of("index", "accept-drift", "--snapshot", site.laterSnapshot(broken)),
            site.root());
    assertEquals(0, accepted.status(), accepted::printed);

    assertEquals(List.of("bay.bridge"), site.stale(standing));
    assertEquals("STALE", editorState(site, standing), "an editor compile has the index too");
    site.solve(standing);
    assertEquals("1,64,0 arch false\n5,64,0 post false\n", site.answers());
    assertEquals(List.of(), site.stale(standing));
    assertEquals("CURRENT", editorState(site, standing));
  }

  @Test
  void aRevertedReleaseDoesNotBringTheNamesBack() throws IOException {
    var site = solved();
    Path design = site.root().resolve("bay/design.ae");
    Path saved = site.root().resolve("bay/data/solved/bridge.answer");
    byte[] committedDesign = Files.readAllBytes(design);
    byte[] committedSolve = Files.readAllBytes(saved);
    String standing = site.snapshot(lamps());

    site.design(POST, BRIDGE);
    site.solve(standing);
    site.build(standing);
    Files.write(design, committedDesign);
    Files.write(saved, committedSolve);
    WorldSolverFixture.bind(site.root(), "bridge", "answer");

    var after = lamps();
    after.add(rail());
    String world = site.snapshot(after);
    assertEquals(ALL, site.answers());
    assertEquals(List.of("bay.bridge"), site.stale(world));
    site.solve(world);
    assertEquals("5,64,0 post false\n", site.answers());
  }

  @Test
  void blocksThatACellsBlockAdoptedAreNoLongerTheElements() throws IOException {
    var site = solved();
    site.design(
        "lamps arch { box = { min = [9, 64, 9] max = [9, 64, 9] } }",
        POST,
        "cells footing { box = { min = [0, 64, 0] max = [1, 64, 0] }"
            + " block = \"minecraft:oak_log\" adopt = in_place }",
        BRIDGE);
    site.build(site.snapshot(lamps()));

    var after = lamps();
    after.add(lamp(9, 9));
    after.add(rail());
    String world = site.snapshot(after);
    assertEquals(List.of("bay.bridge"), site.stale(world));
    site.solve(world);
    assertEquals("5,64,0 post false\n", site.answers());
  }

  /// The block is as the element wrote it, so only the payload tells that somebody else set it.
  @Test
  void aChangedPayloadEndsTheAnswer() throws IOException {
    // Two compounds that differ in the one string they hold.
    String theirs = "CgAACAAEVGV4dAABYQA=";
    String other = "CgAACAAEVGV4dAABYgA=";
    var site = BuilderSite.install(directory.resolve("payload"));
    IndexSites.applied(
        site.root(),
        "p-0000000000000001",
        "minecraft:overworld",
        Map.of(),
        List.of(
            new IndexSites.Share(
                "arch",
                Optional.empty(),
                List.of(
                    new IndexSites.Block(
                        0, 64, 0, "minecraft:oak_log", Map.of("axis", "y"), Optional.of(theirs))))),
        IndexSites.Merge.MERGED);
    WorldPlanCases.convert(site.root());
    site.design(ARCH, BRIDGE);
    String written = site.snapshot(List.of(sign(theirs)));
    site.solve(written);
    assertEquals("0,64,0 arch false\n", site.answers());
    assertEquals(List.of(), site.stale(written));

    assertEquals(List.of("bay.bridge"), site.stale(site.snapshot(List.of(sign(other)))));
  }

  @Test
  void anApplyThatDidNotEndIsSettledByApplyWhateverTheSolvesSay() throws IOException {
    var site = solved();
    site.design(ARCH, POST, TUFT, BRIDGE);
    String planId = site.buildAndLoseTheAnswer(site.snapshot(lamps()));
    assertEquals(
        List.of("bay.bridge"), site.stale(site.snapshot(lamps())), "nothing confirms the names");

    var after = lamps();
    after.add(lamp(3, 0));
    after.add(rail());
    String world = site.snapshot(after);
    site.solve(world);
    assertEquals("", site.answers());
    assertEquals(List.of(), site.stale(world), "a new solve would be told no more");

    var settled = site.settle("apply", planId, planId);
    assertTrue(receipt(site, "r-000000000002").contains("\"index\""), settled::printed);
    assertEquals(List.of("bay.bridge"), site.stale(world), "now it can be told more");
    site.solve(world);
    assertEquals(
        "0,64,0 arch false\n1,64,0 arch false\n3,64,0 tuft false\n5,64,0 post false\n",
        site.answers());
    assertEquals(List.of(), site.stale(world));
  }

  @Test
  void anApplyThatDidNotEndIsSettledByRollbackWhateverTheSolvesSay() throws IOException {
    var site = solved();
    site.design(ARCH, POST, TUFT, BRIDGE);
    String planId = site.buildAndLoseTheAnswer(site.snapshot(lamps()));
    String restored = site.snapshot(lamps());
    site.solve(restored);
    assertEquals("", site.answers());

    var settled = site.settle("rollback", "r-000000000002", planId);
    assertEquals(0, settled.status(), settled::printed);
    assertEquals(List.of("bay.bridge"), site.stale(restored));
    site.solve(restored);
    assertEquals(ALL, site.answers());
    assertEquals(List.of(), site.stale(restored));
  }

  @Test
  void eachSolvedElementIsAskedAboutItsOwnCells() throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("two"));
    site.design(ARCH, POST);
    site.build(site.snapshot(List.of()));
    site.design(
        ARCH,
        POST,
        "bridge bridge { box = { min = [0, 64, 0] max = [1, 64, 0] } }",
        "bridge span { box = { min = [5, 64, 0] max = [6, 64, 0] } }");
    String standing = site.snapshot(lamps());
    site.solve("bridge", standing);
    site.solve("span", standing);

    assertEquals(List.of(), site.stale(standing));
  }

  @Test
  void aSiteInTheNetherIsAskedAboutItsOwnRecords() throws IOException {
    var site = BuilderSite.install(directory.resolve("nether"));
    Path file = site.root().resolve("site.ae");
    Files.writeString(
        file, Files.readString(file).replace("minecraft:overworld", "minecraft:the_nether"));
    IndexSites.applied(
        site.root(),
        "p-0000000000000001",
        "minecraft:the_nether",
        Map.of(),
        List.of(
            new IndexSites.Share(
                "arch",
                Optional.empty(),
                List.of(
                    new IndexSites.Block(
                        0, 64, 0, "minecraft:oak_log", Map.of("axis", "y"), Optional.empty())))),
        IndexSites.Merge.MERGED);
    WorldPlanCases.convert(site.root());
    site.design(ARCH, BRIDGE);
    String standing = site.netherSnapshot(List.of(lamp(0, 0)));
    site.solve(standing);

    assertEquals("0,64,0 arch false\n", site.answers());
    assertEquals(List.of(), site.stale(standing));
  }

  /// The plan of another dimension's snapshot is blocked for that, and reads no index.
  @Test
  void aSnapshotOfAnotherDimensionAsksTheIndexNothing() throws IOException {
    var site = solved();

    assertEquals(List.of(), site.stale(site.netherSnapshot(lamps())));
  }

  /// A design that the source checks refuse is judged without the index, by the recorded reads and
  /// the design.
  @Test
  void anEditorCompileOfARefusedDesignStillSeesThatANamedElementIsGone() throws IOException {
    var site = solved();
    String standing = site.snapshot(lamps());

    // A cell outside the site's bounds is refused by the form check, which leaves the design bound.
    String outside =
        "cells outside { box = { min = [20, 64, 0] max = [20, 64, 0] }"
            + " block = \"minecraft:stone\" }";
    site.design(ARCH, POST, BRIDGE, outside);
    assertEquals("CURRENT", editorState(site, standing));

    site.design(ARCH, BRIDGE, outside);
    assertEquals("STALE", editorState(site, standing));
  }

  /// The plan writes a cell that the solve asked about while it was air, so one more solve takes
  /// the written block in, and a further one says the same.
  @Test
  void aSolveThatAsksForItsOwnBlocksSettlesAfterOneMoreSolve() throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("own"));
    site.design(BRIDGE);
    String air = site.snapshot(List.of());
    site.solveForOwnBlocks(air);
    assertEquals("", site.answers());
    assertEquals(List.of(), site.stale(air));
    site.build(air);

    String built = site.snapshot(List.of(rail()));
    assertEquals(List.of("bay.bridge"), site.stale(built), "a cell that the solve read changed");
    site.solveForOwnBlocks(built);
    assertEquals("0,64,2\n", site.answers());
    assertEquals(List.of(), site.stale(built));
    assertEquals("CURRENT", editorState(site, built));

    Path saved = site.root().resolve("bay/data/solved/bridge.answer");
    byte[] settled = Files.readAllBytes(saved);
    site.solveForOwnBlocks(built);
    assertArrayEquals(settled, Files.readAllBytes(saved));
    assertEquals(List.of(), site.stale(built));
  }

  @Test
  void aRollbackUnderAnAdoptedBlockOfTheSameStateEndsTheOwnBlock() throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("own"));
    site.design(BRIDGE);
    String planId = site.build(solvedForOwnBlocks(site, List.of()));
    String built = solvedForOwnBlocks(site, List.of(rail()));
    assertEquals("0,64,2\n", site.answers());
    assertEquals(List.of(), site.stale(built));

    site.rollback("r-000000000001", planId);
    assertEquals(List.of("bay.bridge"), site.stale(built), "the block is no longer the bridge's");
    assertEquals("STALE", editorState(site, built), "an editor compile has the index too");

    // Somebody places the same block, and another element of the design takes it in as it stands,
    // in a plan that also writes a cell beside it.
    String footing =
        "cells footing { box = { min = [0, 64, 2] max = [1, 64, 2] }"
            + " block = \"minecraft:stone\" adopt = in_place }";
    Path saved = site.root().resolve("bay/data/solved/bridge.answer");
    byte[] counted = Files.readAllBytes(saved);
    Files.delete(saved);
    site.design(footing);
    site.build(built);
    assertAdopted(site);
    Files.write(saved, counted);
    site.design(BRIDGE, footing);
    assertEquals(List.of("bay.bridge"), site.stale(built));
    site.solveForOwnBlocks(built);
    assertEquals("", site.answers());
    assertEquals(List.of(), site.stale(built));
  }

  @Test
  void anAcceptedSolveThatWasNeverAppliedOwnsNoBlock() throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("own"));
    site.design(BRIDGE);
    solvedForOwnBlocks(site, List.of());

    String placed = solvedForOwnBlocks(site, List.of(rail()));
    assertEquals("", site.answers());
    assertEquals(List.of(), site.stale(placed));
  }

  /// One element builds over stone, moves away while another takes its place in one plan, and then
  /// both leave. The bridge asks after each plan what the cells held before the design built there.
  @Test
  void theFirstBlockOutlastsATakeOverAndEndsWithTheOwnership() throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("first"));
    site.design("lamps arch { box = { min = [0, 64, 0] max = [0, 64, 0] } }");
    site.build(site.snapshot(List.of(block(0, 0, "minecraft:stone"))));

    site.design("lamps arch { box = { min = [0, 64, 0] max = [0, 64, 0] } }", BRIDGE);
    String standing = site.snapshot(List.of(lamp(0, 0)));
    site.solveForFirstBlocks("bridge", standing);
    assertEquals("0,64,0 minecraft:stone\n", site.answers());
    assertEquals(List.of(), site.stale(standing));
    site.build(standing);

    site.design(
        "lamps arch { box = { min = [3, 64, 0] max = [3, 64, 0] } }",
        "cells slab { box = { min = [0, 64, 0] max = [0, 64, 0] }"
            + " block = \"minecraft:bedrock\" }",
        BRIDGE);
    String railed = site.snapshot(List.of(lamp(0, 0), rail()));
    site.solveForFirstBlocks("bridge", railed);
    assertEquals("0,64,0 minecraft:stone\n0,64,2 minecraft:air\n", site.answers());
    site.build(railed);

    var taken = List.of(block(0, 0, "minecraft:bedrock"), lamp(3, 0), rail());
    String moved = site.snapshot(taken);
    assertEquals(List.of("bay.bridge"), site.stale(moved), "cells that the solve read changed");
    site.solveForFirstBlocks("bridge", moved);
    assertEquals(
        "0,64,0 minecraft:stone\n3,64,0 minecraft:air\n0,64,2 minecraft:air\n", site.answers());
    assertEquals(List.of(), site.stale(moved));
    assertEquals("CURRENT", editorState(site, moved));
    assertEquals(0, site.writes(moved));

    site.design(BRIDGE);
    Path saved = site.root().resolve("bay/data/solved/bridge.answer");
    byte[] current = Files.readAllBytes(saved);
    site.build(moved);
    assertArrayEquals(current, Files.readAllBytes(saved));
    assertEquals(List.of("bay.bridge"), site.stale(moved), "no element owns the cells any more");
    assertEquals("STALE", editorState(site, moved), "an editor compile has the index too");
    site.solveForFirstBlocks("bridge", moved);
    assertEquals("0,64,2 minecraft:air\n", site.answers());
    assertEquals(List.of(), site.stale(moved));
    assertEquals(0, site.writes(moved));
  }

  private static BuilderSite.Placed block(long x, long z, String block) {
    return new BuilderSite.Placed(x, 64, z, block, Map.of());
  }

  /// Solves the bridge for its own blocks on a snapshot of the blocks, and returns the snapshot.
  private static String solvedForOwnBlocks(BuilderSite site, List<BuilderSite.Placed> blocks)
      throws IOException {
    String snapshot = site.snapshot(blocks);
    site.solveForOwnBlocks(snapshot);
    return snapshot;
  }

  /// The arch and the post built, and the bridge solved over their lamps.
  private BuilderSite solved() throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("site"));
    site.design(ARCH, POST);
    site.build(site.snapshot(List.of()));
    site.design(ARCH, POST, BRIDGE);
    String standing = site.snapshot(lamps());
    site.solve(standing);
    assertEquals(ALL, site.answers());
    assertEquals(List.of(), site.stale(standing));
    return site;
  }

  private static List<BuilderSite.Placed> lamps() {
    return new ArrayList<>(List.of(lamp(0, 0), lamp(1, 0), lamp(5, 0)));
  }

  private static BuilderSite.Placed lamp(long x, long z) {
    return new BuilderSite.Placed(x, 64, z, "minecraft:oak_log", Map.of("axis", "y"));
  }

  private static BuilderSite.Placed sign(String payload) {
    return new BuilderSite.Placed(
        0, 64, 0, "minecraft:oak_log", Map.of("axis", "y"), Optional.of(payload));
  }

  /// What the bridge's own plan writes.
  private static BuilderSite.Placed rail() {
    return new BuilderSite.Placed(0, 64, 2, "minecraft:stone", Map.of());
  }

  private static String receipt(BuilderSite site, String id) throws IOException {
    return Files.readString(
        site.root().resolve(".ae-world/history/entries/" + id + "/receipt.json"));
  }

  /// Inspect the adopted share through the world index and its establishing receipt.
  private static void assertAdopted(BuilderSite site) throws IOException {
    var layout = WorldLayout.open(site.root());
    var store = new ReceiptStore(layout);
    var receipts = ((Outcome.Done<List<StoredReceipt>>) store.checked()).value();
    var view = ((Reading.Accepted<IndexView>) IndexReader.whole(layout, receipts)).value();
    var owner = view.manifest().elements().get("bay.footing");
    var live =
        view.chunks().values().stream()
            .flatMap(List::stream)
            .filter(record -> record.isLive() && owner.equals(record.element()))
            .filter(record -> record.x() == 0 && record.y() == 64 && record.z() == 2)
            .toList();
    assertEquals(1, live.size());
    var byNumber = new java.util.TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var history = new OwnershipHistory(store, view, byNumber, "minecraft:overworld");
    assertTrue(
        history.established(live).get(live.getFirst()) instanceof OwnershipHistory.Confirmed);
  }

  /// The state of the bridge's saved answer as an editor compile gives it.
  private static String editorState(BuilderSite site, String snapshot) throws IOException {
    var inputs =
        new EditorInputs(
            DigestPrefix.parse(snapshot), DigestPrefix.parse(PendingSolveSite.REGISTRY));
    var compiled = WorldSolverFixture.jobs(site.root()).engine().compileForEditor(inputs, Map.of());
    var bridge =
        compiled.bound().orElseThrow().elements().stream()
            .filter(element -> element.name().equals("bay.bridge"))
            .findFirst()
            .orElseThrow();
    return bridge.solved().get("answer").name();
  }
}
