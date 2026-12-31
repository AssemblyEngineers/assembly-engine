package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Solves a bridge over lamps that earlier applies built, through `ae solve` and its worker, then
/// builds, rolls back and solves again on the store those leave.
class SolverBuildersSolveConformanceTest {
  /// The lamps of the arch refer to the bridge, so they are solved after it. The post does not.
  private static final String ANSWERS =
      """
      0,64,0 arch true
      1,64,0 arch true
      5,64,0 post false
      """;

  @TempDir Path directory;

  @Test
  void aSolverIsToldWhichLampsTheDesignBuiltAndKeepsThatAnswerAcrossLaterPlans()
      throws IOException {
    var site = BuilderSite.installWorld(directory.resolve("site"));
    // The sign's ground lies under one of the arch's painted cells, so it co-owns that cell, and
    // deleting it carries the arch's share through a release.
    site.design(
        "paint arch { box = { min = [0, 64, 0] max = [1, 64, 0] } }",
        "ground sign { box = { min = [1, 64, 0] max = [1, 64, 0] } }",
        "lamps post { box = { min = [5, 64, 0] max = [5, 64, 0] } }");
    site.build(site.snapshot(List.of()));
    var lamps = new ArrayList<>(List.of(lamp(0, 0), lamp(1, 0), lamp(5, 0)));
    site.design(
        "paint arch { box = { min = [0, 64, 0] max = [1, 64, 0] } }",
        "lamps post { box = { min = [5, 64, 0] max = [5, 64, 0] } }");
    site.build(site.snapshot(lamps));

    // A player then places a block in a cell the deck wants.
    var world = new ArrayList<>(lamps);
    world.add(new BuilderSite.Placed(3, 64, 0, "minecraft:stone", Map.of()));
    design(site, "[5, 64, 0]", "after = bridge");
    String asked = site.snapshot(world);
    site.solve(asked);
    assertEquals(ANSWERS, site.answers());

    // The bridge's own rail is the only cell of this plan.
    assertEquals(List.of(), site.stale(asked));
    String own = site.build(asked);
    world.add(new BuilderSite.Placed(0, 64, 2, "minecraft:stone", Map.of()));
    assertEquals(
        List.of(), site.stale(site.snapshot(world)), "the design's own plan leaves it current");

    // Its rollback takes the rail away again.
    site.rollback("r-000000000003", own);
    world.removeLast();
    assertEquals(List.of(), site.stale(site.snapshot(world)), "and so does its rollback");
    site.build(site.snapshot(world));
    world.add(new BuilderSite.Placed(0, 64, 2, "minecraft:stone", Map.of()));

    // A later plan adds a lamp beside the deck and touches none of the asked cells.
    design(site, "[5, 64, 1]", "after = bridge");
    String later = site.snapshot(world);
    assertEquals(List.of(), site.stale(later));
    site.build(later);
    world.add(lamp(5, 1));
    String last = site.snapshot(world);
    assertEquals(List.of(), site.stale(last));
    site.solve(last);
    assertEquals(
        ANSWERS, site.answers(), "the unchanged lamps are still the ones their elements wrote");

    // Without the index nothing confirms the names the solve was told.
    Path index = site.root().resolve(".ae-world/ownership");
    Path aside = Files.createDirectory(directory.resolve("index"));
    // Planning always locks the world. Remove the records without replacing the lock.
    moveRecords(index, aside);
    assertTrue(site.plan(last).toString().contains("\"AE3005\""));
    moveRecords(aside, index);
    assertEquals(List.of(), site.stale(last));
    design(site, "[5, 64, 1]", "");
    assertEquals(
        List.of("bay.bridge"), site.stale(last), "the arch no longer refers to the bridge");
  }

  /// Move only the evidence files, keeping the world lock at its original inode.
  private static void moveRecords(Path from, Path to) throws IOException {
    try (var paths = Files.list(from)) {
      for (Path path : paths.filter(p -> !p.endsWith("lock")).toList()) {
        Files.move(path, to.resolve(path.getFileName()));
      }
    }
  }

  private static BuilderSite.Placed lamp(long x, long z) {
    return new BuilderSite.Placed(x, 64, z, "minecraft:oak_log", Map.of("axis", "y"));
  }

  private static void design(BuilderSite site, String postEnd, String reference)
      throws IOException {
    site.design(
        "paint arch { box = { min = [0, 64, 0] max = [1, 64, 0] } " + reference + " }",
        "lamps post { box = { min = [5, 64, 0] max = " + postEnd + " } }",
        "bridge bridge { box = { min = [0, 64, 0] max = [7, 64, 0] } }");
  }
}
