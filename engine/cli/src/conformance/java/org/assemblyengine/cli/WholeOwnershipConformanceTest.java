package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Exercise the real solver, acceptance, plan, apply and rollback paths.
class WholeOwnershipConformanceTest {
  private static final String TARGET = "bay.subject";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String UNRELATED =
      "lamps other { box = { min = [9, 64, 0] max = [9, 64, 0] } }";
  @TempDir Path root;

  private static String element(int x) {
    return "stamp subject { box = { min = [" + x + ", 64, 0] max = [7, 64, 0] } }";
  }

  private static BuilderSite.Placed stone(int x) {
    return new BuilderSite.Placed(x, 64, 2, "minecraft:stone", Map.of());
  }

  private BuilderSite site() throws IOException {
    var site = BuilderSite.installWorld(root);
    site.design(element(0));
    return site;
  }

  private Path saved() {
    return root.resolve("bay/data/solved/subject.answer");
  }

  private String payload() throws IOException {
    var bytes = SolvedData.read(Files.readAllBytes(saved())).orElseThrow().payload();
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private static WholeOwnership.Saved observation(Path file) throws IOException {
    return SolvedData.read(Files.readAllBytes(file)).orElseThrow().wholeOwnership().orElseThrow();
  }

  private static void solve(BuilderSite site, String snapshot) throws IOException {
    site.solve("subject", "whole", snapshot);
  }

  @Test
  void aGuardedProposalRequiresTheExactReceiptBoundary() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    site.solve("subject", "points", air);
    var run =
        CaseFiles.run(
            site.stored(
                air,
                "--json",
                "solve",
                "subject",
                "--component",
                BuilderSite.COMPONENT,
                "--solver",
                "whole"),
            root);
    assertEquals(0, run.status(), run::printed);
    var json = new ObjectMapper();
    var result = json.readTree(run.out().lines().toList().getLast()).path("result");
    SolveGuardConformanceTest.guard(result);
    var open = json.createObjectNode();
    var selectors = site.stored(air);
    SolveGuardConformanceTest.check(root, List.of(result), open, true, selectors);
    site.build(air);
    var answer = cells(air).whole("subject");
    assertEquals(List.of(), answer.positions());
    assertEquals(1, assertInstanceOf(WholeOwnership.Complete.class, answer.saved()).through());
    var refusal = SolveGuardConformanceTest.check(root, List.of(result), open, false, selectors);
    assertTrue(refusal.path("reason").asString().contains("whole-ownership"), refusal::toString);
  }

  @Test
  void editorReplaysSnapshotSelectionWithoutARegistry() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    var selected = new EditorInputs(DigestPrefix.parse(air), Optional.empty());
    solve(site, air);
    assertEquals("CURRENT", editorState(selected));
    assertEquals("STALE", editorState(EditorInputs.NONE));

    var run =
        CaseFiles.run(
            List.of(
                "--json",
                "solve",
                "subject",
                "--assembly",
                "bay",
                "--component",
                BuilderSite.COMPONENT,
                "--solver",
                "whole"),
            root);
    assertEquals(0, run.status(), run::printed);
    var offer = new ObjectMapper().readTree(run.out().lines().toList().getLast()).path("result");
    StaleAcceptance.WorldReview.read(root, List.of(WorldSolverFixture.offer(offer)))
        .commit(List.of());
    assertEquals(
        WholeOwnership.Reason.NO_SNAPSHOT,
        assertInstanceOf(WholeOwnership.Unavailable.class, observation(saved())).reason());
    assertEquals("CURRENT", editorState(EditorInputs.NONE));
    assertEquals("STALE", editorState(selected));
  }

  private String editorState(EditorInputs inputs) throws IOException {
    var compiled = WorldSolverFixture.jobs(root).engine().compileForEditor(inputs, Map.of());
    return compiled.bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals(TARGET))
        .findFirst()
        .orElseThrow()
        .solved()
        .get("answer")
        .name();
  }

  @Test
  void aProvedGainCannotExcuseAnUnrelatedWrite() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    solve(site, air);
    var initial = Files.readAllBytes(saved());
    site.build(air);
    String standing = site.snapshot(List.of(stone(0)));
    assertEquals(List.of(), site.stale(standing));
    site.design(element(4));
    site.solve("subject", "points", standing);
    site.build(standing);
    site.design(element(0));
    Files.write(saved(), initial);
    WorldSolverFixture.bind(root, "subject", "answer");
    String both = site.snapshot(List.of(stone(0), stone(4)));
    assertEquals(List.of(TARGET), site.stale(both));
  }

  @Test
  void aSolverThatNeverAsksKeepsItsExactBytes() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    site.solve("subject", "points", air);
    byte[] expected = Files.readAllBytes(saved());
    solve(site, air);
    site.solve("subject", "points", air);
    assertArrayEquals(expected, Files.readAllBytes(saved()));
  }

  @Test
  void onlyTheExactSolutionsLaterWriteIsExcused() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    solve(site, air);
    assertEquals("", payload());
    var empty = assertInstanceOf(WholeOwnership.Complete.class, observation(saved()));
    assertEquals(0, empty.count());
    assertEquals(TARGET, empty.target());
    assertEquals(DIMENSION, empty.dimension());
    assertEquals(0, empty.through());
    site.build(air);
    String standing = site.snapshot(List.of(stone(0)));
    assertEquals(List.of(), site.stale(standing));
    site.design(element(0), UNRELATED);
    assertEquals(List.of(TARGET), site.stale(standing));
    site.design(element(0));
    assertEquals(List.of(), site.stale(standing));
    solve(site, standing);
    assertEquals("0,64,2\n", payload());
    assertEquals(1, assertInstanceOf(WholeOwnership.Complete.class, observation(saved())).count());
    assertEquals(List.of(), site.stale(standing));
    site.solve("subject", "points", standing);
    assertTrue(
        SolvedData.read(Files.readAllBytes(saved())).orElseThrow().wholeOwnership().isEmpty());
  }

  @Test
  void aDifferentSolutionOfTheSameTargetCannotExcuseAGain() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    solve(site, air);
    var first = Files.readAllBytes(saved());
    site.solve("subject", "points", air);
    site.build(air);
    Files.write(saved(), first);
    WorldSolverFixture.bind(root, "subject", "answer");
    assertEquals(List.of(TARGET), site.stale(site.snapshot(List.of(stone(0)))));
  }

  @Test
  void twoRollbacksRestoreTheOldPlaceAndThenAProvedEmptyAnswer() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    solve(site, air);
    String first = site.build(air);
    String old = site.snapshot(List.of(stone(0)));
    solve(site, old);
    Path earlier = Files.copy(saved(), root.resolve("bay/data/earlier.answer"));
    site.design(
        element(4),
        "cells clear { box = { min = [0, 64, 2] max = [0, 64, 2] } block = \"minecraft:air\" }");
    String moved = site.build(old);
    String next = site.snapshot(List.of(stone(4)));
    solve(site, next);
    Path later = Files.copy(saved(), root.resolve("bay/data/later.answer"));
    assertEquals("4,64,2\n", payload());
    assertEquals(List.of(), site.stale(next));
    site.rollback(SECOND, moved);
    assertEquals(List.of(TARGET), site.stale(old));
    assertTrue(matches(earlier, old));
    assertFalse(matches(later, old));
    solve(site, old);
    assertEquals("0,64,2\n", payload());
    site.rollback(FIRST, first);
    assertEquals(List.of(TARGET), site.stale(air));
    assertFalse(matches(earlier, air));
    assertFalse(matches(later, air));
    solve(site, air);
    assertEquals("", payload());
    var empty = observation(saved());
    assertTrue(matches(saved(), air));
    var receipt = site.receipt(1);
    var bytes = Files.readAllBytes(receipt);
    Files.writeString(receipt, "broken");
    assertFalse(matches(saved(), air));
    var unavailable = cells(air).whole("subject").saved();
    assertEquals(
        WholeOwnership.Reason.STORE,
        assertInstanceOf(WholeOwnership.Unavailable.class, unavailable).reason());
    assertFalse(empty.equals(unavailable));
    Files.write(receipt, bytes);
    assertFalse(cells(air).matchesWhole("subject", unavailable));
    assertTrue(matches(saved(), air));
  }

  @Test
  void anUncapturedCellIsDistinctFromAnEmptySetAndARename() throws IOException {
    var site = site();
    String air = site.snapshot(List.of());
    solve(site, air);
    site.build(air);
    String standing = site.snapshot(List.of(stone(0)));
    solve(site, standing);
    var complete = observation(saved());
    var missing = BuilderSite.SnapshotBytes.of(DIMENSION, 80, 16, List.of());
    var cells = cells(missing);
    assertFalse(cells.matchesWhole("subject", complete));
    var unavailable =
        assertInstanceOf(WholeOwnership.Unavailable.class, cells.whole("subject").saved());
    assertEquals(WholeOwnership.Reason.OUTSIDE_CAPTURE, unavailable.reason());
    assertEquals(new Position(0, 64, 2), unavailable.cell().orElseThrow());
    assertFalse(cells(standing).matchesWhole("subject", unavailable));
    assertEquals(
        0,
        assertInstanceOf(WholeOwnership.Complete.class, cells(standing).whole("renamed").saved())
            .count());
  }

  private boolean matches(Path file, String snapshot) throws IOException {
    return cells(snapshot).matchesWhole("subject", observation(file));
  }

  private CapturedWorld.BuiltCells cells(String snapshot) throws IOException {
    return cells(Files.readAllBytes(root.resolve(".ae-world/snapshots/" + snapshot + ".json")));
  }

  /// Replay each archived answer against the same selected capture and store.
  private CapturedWorld.BuiltCells cells(byte[] bytes) throws IOException {
    var path = ".ae-world/snapshots/" + Fingerprint.of(bytes).digits() + ".json";
    var world =
        Engine.capturedWorld(
                new EditorResult.WorldSelection.Selected(
                    path, Map.of(path, new EditorResult.Source(bytes))))
            .orElseThrow();
    return world.builtCells(WorldLayout.open(root), Set.of("subject", "renamed")).orElseThrow();
  }
}
