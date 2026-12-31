package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Check foreign design evidence with real world headers and stored planning inputs.
class ClaimCoverageTest {
  private static final Position P = new Position(1, 1, 1);
  private static final Position Q = new Position(2, 1, 1);
  private static final Position R = new Position(1, 2, 1);
  @TempDir Path root;
  private DigestPrefix snapshot;
  private DigestPrefix registry;

  /// A single captured chunk covers both nearby assemblies.
  @BeforeEach
  void setup() throws IOException {
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    header("amber", 0, 0);
    var air =
        new Snapshot(
            "minecraft:overworld",
            0,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));
    snapshot = store(StoredKind.SNAPSHOT, air.toBytes());
    registry = store(StoredKind.REGISTRY, PlanData.supported().toBytes());
  }

  /// Use the same content-addressed selectors as the planner.
  private DigestPrefix store(StoredKind kind, byte[] bytes) throws IOException {
    var directory =
        Files.createDirectories(
            root.resolve(kind.directory(OpenedWorld.readAssembly(root, "amber"))));
    var digest = StoreReader.digest(bytes);
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  /// Bounds enclose a single chunk, with a configurable lower edge.
  private void header(String name, int x, int y) throws IOException {
    var directory = Files.createDirectories(root.resolve(name));
    Files.writeString(
        directory.resolve("assembly.ae"),
        "assembly "
            + name
            + " { dimension = \"minecraft:overworld\" bounds = { min = ["
            + x
            + ","
            + y
            + ",0] max = ["
            + (x + 15)
            + ",15,15] } }");
  }

  /// Place one cell in the named assembly.
  private void dab(String name, int x, int y, String block) throws IOException {
    String at = "[" + x + "," + y + ",1]";
    Files.writeString(
        root.resolve(name).resolve("dabs.ae"),
        "cells "
            + name
            + ".b { box = { min = "
            + at
            + " max = "
            + at
            + " } block = \"minecraft:"
            + block
            + "\" }");
  }

  /// The reader must reject a cached absence after the header moves.
  @Test
  void distantAssembliesNeedOnlyHeadersAndMovingOneInChangesAnEmptyProjection() throws IOException {
    var empty = ClaimCoverage.read(root, "amber", Set.of(P, Q), snapshot, registry);
    assertTrue(empty.isEmpty());
    for (int i = 0; i < 24; i++) {
      int x = 256 + 16 * i;
      header("far_" + i, x, 0);
      dab("far_" + i, x, 1, "stone");
    }
    var views = OpenedWorld.readAll(root);
    assertEquals(24, views.size() - 1);
    assertEquals(
        empty,
        ClaimCoverage.read(
            views,
            "amber",
            Set.of(P, Q),
            view -> fail("Unexpected design read for " + view.assembly())));
    dab("far_0", 256, 1, "grass");
    assertEquals(empty, ClaimCoverage.read(root, "amber", Set.of(Q, P), snapshot, registry));
    header("far_0", 0, 0);
    dab("far_0", 2, 1, "stone");
    var rows = ClaimCoverage.read(root, "amber", Set.of(Q, P), snapshot, registry);
    assertEquals(Set.of(Q), rows.keySet());
    var claim = rows.get(Q).getFirst();
    assertEquals("far_0.b", claim.setter().name());
    assertEquals(PlanData.STONE, claim.setter().content());
    assertEquals(List.of(Q), claim.unit());
    assertEquals(new Place.Position("far_0/dabs.ae", 1, 7), claim.place().orElseThrow());
  }

  /// A support can cross the lower edge even when the dependent is wholly inside.
  @Test
  void checksActualSupportsOutsideBoundsAndRechecksSameSizeEdits() throws IOException {
    header("blue", 0, 2);
    dab("blue", 1, 2, "grass");
    var before = ClaimCoverage.read(root, "amber", Set.of(P), snapshot, registry);
    assertEquals(Set.of(R), before.keySet());
    assertEquals(List.of(P), before.get(R).getFirst().supports());
    var file = root.resolve("blue/dabs.ae");
    var time = Files.getLastModifiedTime(file);
    var size = Files.size(file);
    dab("blue", 1, 2, "stone");
    Files.setLastModifiedTime(file, time);
    assertEquals(size, Files.size(file));
    assertTrue(ClaimCoverage.read(root, "amber", Set.of(P), snapshot, registry).isEmpty());
    dab("blue", 1, 2, "grass");
    assertEquals(before, ClaimCoverage.read(root, "amber", Set.of(P), snapshot, registry));
  }

  /// A local conflict cannot remove a contender from the foreign design evidence.
  @Test
  void hiddenSettersAndBothHalvesSurviveLocalComposition() throws IOException {
    header("blue", 0, 2);
    dab("blue", 1, 2, "stone");
    Files.writeString(
        root.resolve("blue/pair.ae"),
        "cells blue.a { box = { min = [1,2,1] max = [1,3,1] } block = \"minecraft:tall_grass\" }");
    var rows = ClaimCoverage.read(root, "amber", Set.of(R), snapshot, registry);
    var upper = new Position(1, 3, 1);
    assertEquals(Set.of(R, upper), rows.keySet());
    assertEquals(
        List.of("blue.a", "blue.b"),
        rows.get(R).stream().map(claim -> claim.setter().name()).toList());
    assertEquals(List.of(R, upper), rows.get(upper).getFirst().unit());
    assertEquals(List.of(P), rows.get(R).getFirst().supports());
  }

  /// A unit cannot extend outside its assembly even when the claim itself lies inside.
  @Test
  void refusesUnitsThatLeaveTheBounds() throws IOException {
    header("blue", 0, 2);
    dab("blue", 1, 15, "tall_grass");
    var refused =
        assertThrows(
            ClaimDesign.Refusal.class,
            () -> ClaimCoverage.read(root, "amber", Set.of(R), snapshot, registry));
    assertTrue(refused.getMessage().contains("AE4407"));
    assertTrue(refused.getMessage().contains("blue/dabs.ae"));
  }
}
