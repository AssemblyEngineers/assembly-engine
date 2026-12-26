package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.index.IndexSites;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the ownership index holds for the cells of an element once `ae` has applied its plans,
/// which is all that a question about the element's own blocks can rest on.
class PlanRecordsConformanceTest {
  private static final String ARCH = "lamps arch { box = { min = [0, 64, 0] max = [1, 64, 0] } }";
  private static final String POST = "lamps post { box = { min = [5, 64, 0] max = [5, 64, 0] } }";
  private static final String TUFT = "lamps tuft { box = { min = [3, 64, 0] max = [3, 64, 0] } }";
  private static final String ADOPTING =
      "cells arch { box = { min = [0, 64, 0] max = [1, 64, 0] }"
          + " block = \"minecraft:oak_log\" adopt = in_place }";

  @TempDir Path directory;

  @Test
  void aCellThatAlreadyHoldsTheBlockOfAnExtensionElementGetsNoRecord() throws IOException {
    var site = BuilderSite.install(directory.resolve("standing"));
    site.design(ARCH);
    site.build(site.snapshot(List.of(lamp(0))));

    assertEquals(List.of("1,64,0 arch written r-000000000001"), records(site));
  }

  @Test
  void aCellThatALaterPlanLeavesUnchangedKeepsItsRecord() throws IOException {
    var site = BuilderSite.install(directory.resolve("unchanged"));
    site.design(ARCH);
    site.build(site.snapshot(List.of()));
    site.design(ARCH, POST);
    site.build(site.snapshot(List.of(lamp(0), lamp(1))));

    assertEquals(
        List.of(
            "0,64,0 arch written r-000000000001",
            "1,64,0 arch written r-000000000001",
            "5,64,0 post written r-000000000002"),
        records(site));
  }

  /// Only a `cells` element adopts, so an extension element holds an adopted record only when it
  /// takes the name of one that did.
  @Test
  void anExtensionElementInheritsTheAdoptedRecordsOfACellsElementOfItsName() throws IOException {
    var site = BuilderSite.install(directory.resolve("renamed"));
    site.design(ADOPTING, POST);
    site.build(site.snapshot(List.of(lamp(0), lamp(1))));
    site.design(ARCH, POST, TUFT);
    site.build(site.snapshot(List.of(lamp(0), lamp(1), lamp(5))));

    assertEquals(
        List.of(
            "0,64,0 arch adopted r-000000000001",
            "1,64,0 arch adopted r-000000000001",
            "3,64,0 tuft written r-000000000002",
            "5,64,0 post written r-000000000001"),
        records(site));
  }

  @Test
  void aStagedApplyThatEndsEarlyRecordsTheStagesThatWereDone() throws IOException {
    var site = BuilderSite.install(directory.resolve("staged"));
    site.design(ARCH);
    site.buildUntilTheSecondStageFails(site.snapshot(List.of()), "[[1,64,0]]");

    assertEquals(List.of("0,64,0 arch written r-000000000001"), records(site));
  }

  /// Not even a cell that the server could not put back.
  @Test
  void aFailedTransactionThatIsSettledLaterRecordsNothing() throws IOException {
    var site = BuilderSite.install(directory.resolve("failed"));
    site.design(ARCH);
    String planId = site.buildAndLoseTheAnswer(site.snapshot(List.of()));
    site.settleAsFailed(planId, "[[1,64,0]]");

    assertEquals(List.of(), records(site));
  }

  private static BuilderSite.Placed lamp(long x) {
    return new BuilderSite.Placed(x, 64, 0, "minecraft:oak_log", Map.of("axis", "y"));
  }

  private static List<String> records(BuilderSite site) throws IOException {
    return IndexSites.records(site.root(), "minecraft:overworld");
  }
}
