package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Solves a bridge over lamps that earlier applies built, through `ae solve` and its worker, then
/// builds and solves again on the store those applies leave.
class SolverBuildersSolveConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();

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
    var site = BuilderSite.install(directory.resolve("site"));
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
    solve(site, asked);
    assertEquals(ANSWERS, answers(site));

    // The bridge's own rail is the only cell of this plan.
    assertEquals(List.of(), stale(site, asked));
    site.build(asked);
    world.add(new BuilderSite.Placed(0, 64, 2, "minecraft:stone", Map.of()));

    // A later plan adds a lamp beside the deck and touches none of the asked cells.
    design(site, "[5, 64, 1]", "after = bridge");
    String later = site.snapshot(world);
    assertEquals(List.of(), stale(site, later));
    site.build(later);
    world.add(lamp(5, 1));
    String last = site.snapshot(world);
    assertEquals(List.of(), stale(site, last));
    solve(site, last);
    assertEquals(
        ANSWERS, answers(site), "the unchanged lamps are still the ones their elements wrote");

    // Replaying the saved solve reads no index, so losing it leaves the solve current.
    Path index = site.root().resolve("index");
    Path aside = directory.resolve("index");
    Files.move(index, aside);
    assertFalse(stale(site, last).contains("bridge"));
    Files.move(aside, index);
    design(site, "[5, 64, 1]", "");
    assertEquals(List.of("bridge"), stale(site, last), "the arch no longer refers to the bridge");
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

  /// Solves the bridge and puts the solved file in the design, as a review does.
  private static void solve(BuilderSite site, String snapshot) throws IOException {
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
                "bridge"),
            site.root());
    assertEquals(0, run.status(), run::printed);
    JsonNode result = JSON.readTree(run.out().lines().toList().getLast()).path("result");
    assertEquals("done", result.path("outcome").asString(), run::printed);
    JsonNode file = result.path("edit").path("documentChanges").get(0);
    Path source = Path.of(URI.create(file.path("oldUri").asString()));
    Path destination = Path.of(URI.create(file.path("newUri").asString()));
    Files.createDirectories(Objects.requireNonNull(destination.getParent()));
    Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
  }

  private static String answers(BuilderSite site) throws IOException {
    byte[] file = Files.readAllBytes(site.root().resolve("data/solved/bridge.answer"));
    return new String(SolvedData.read(file).orElseThrow().payload(), StandardCharsets.UTF_8);
  }

  /// The elements whose solved files a plan on the snapshot finds stale.
  private static List<String> stale(BuilderSite site, String snapshot) throws IOException {
    var found = new ArrayList<String>();
    for (JsonNode finding : site.plan(snapshot).path("findings")) {
      if (finding.path("code").asString().equals("AE5007")) continue;
      found.add(finding.path("name").asString());
    }
    return found;
  }
}
