package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.CheckBuild;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.BuildCheck;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Read a real indexed apply from another assembly's directory, without a server.
class SharedBuildCheckTest {
  @TempDir Path root;
  private SharedRollbackFixture fixture;

  @BeforeEach
  void setup() throws IOException {
    fixture = new SharedRollbackFixture(root);
  }

  private DigestPrefix stone(long tick) throws IOException {
    var world = fixture.world();
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(PlanData.STONE), List.of(new SnapshotChunk.Run(0, 4096)));
    var bytes =
        new Snapshot(world.dimension(), tick, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk))
            .toBytes();
    var digest = StoreReader.digest(bytes);
    var directory = Files.createDirectories(root.resolve(StoredKind.SNAPSHOT.directory(world)));
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  private BuildCheck check(String receipt, DigestPrefix snapshot) throws IOException {
    return CheckBuild.run(
        WorldLayout.discoverForSettlement(root.resolve("blue")), receipt, snapshot);
  }

  @Test
  void usesTheReceiptAssemblyAndTheSnapshotTick() throws IOException {
    var applied = fixture.sent();
    var result = check(applied.id(), stone(2));
    assertEquals(new Verification.Landed(applied.planId(), List.of()), result.verdict());
    assertEquals("amber", result.shared().orElseThrow().assembly());
    var early =
        assertInstanceOf(Verification.NotChecked.class, check(applied.id(), stone(1)).verdict());
    assertEquals(Cause.EARLY_SNAPSHOT, early.findings().getFirst().cause());
    Files.delete(root.resolve("amber/dabs.ae"));
    var edited =
        assertInstanceOf(Verification.NotChecked.class, check(applied.id(), stone(2)).verdict());
    assertEquals(Cause.DESIGNS_CHANGED, edited.findings().getFirst().cause());
  }

  @Test
  void namesTheLaterOwnerEvenWhenTheBlockStillMatches() throws IOException {
    var applied = fixture.sent();
    var snapshot = stone(3);
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1 } yields amber { to = [blue] }");
    Files.writeString(
        root.resolve("blue/dabs.ae"),
        "cells blue.b { box = { min = [1,1,1] max = [1,1,1] } block = \"minecraft:stone\" }");
    refreshBlue(snapshot);
    var result = check(applied.id(), snapshot);
    assertEquals(
        List.of(new BuildCheck.ForeignCell(new Position(1, 1, 1), List.of("blue"))),
        result.shared().orElseThrow().foreignCells());
  }

  /// The losing claim changes only the index, so the visible stone needs no confirmation.
  @Test
  void namesTheVisibleOwnerOfAnIndexOnlyLosingContribution() throws IOException {
    fixture.sent();
    var snapshot = stone(3);
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { format = 2 language = 1 } yields blue { to = [amber] }");
    Files.writeString(
        root.resolve("blue/dabs.ae"),
        "cells blue.b { box = { min = [1,1,1] max = [1,1,1] } block = \"minecraft:dirt\" }");
    var hidden = refreshBlue(snapshot);
    assertTrue(hidden.indexOnly());
    var apply = assertInstanceOf(StoredReceipt.Kind.Apply.class, hidden.kind());
    assertTrue(apply.confirmChunks().isEmpty());
    var result = check(hidden.id(), snapshot);
    assertEquals(new Verification.Landed(hidden.planId(), List.of()), result.verdict());
    assertEquals(
        List.of(new BuildCheck.ForeignCell(new Position(1, 1, 1), List.of("amber"))),
        result.shared().orElseThrow().foreignCells());
  }

  private StoredReceipt refreshBlue(DigestPrefix snapshot) throws IOException {
    var blue = OpenedWorld.readAssembly(root, "blue");
    var planner =
        new Planner(
            blue, EngineBuild.current(), new ComponentRegistry.Session(), new SnapshotCache());
    var registry = new DigestPrefix(StoreReader.digest(PlanData.supported().toBytes()));
    var plan = planner.publishShared(snapshot, registry, FileDurability.SYSTEM);
    return Planner.refreshShared(blue, plan, "sandbox", FileDurability.SYSTEM).orElseThrow();
  }

  @ParameterizedTest
  @ValueSource(strings = {"head", "claims", "plan", "lock"})
  void refusesMissingEvidenceWithoutRecreatingIt(String target) throws IOException {
    var applied = fixture.sent();
    var world = fixture.world();
    var index = root.resolve(IndexReader.directory(world));
    var missing =
        switch (target) {
          case "head" -> index.resolve("heads/" + applied.id() + ".json");
          case "claims" ->
              root.resolve(new ReceiptStore(world).directory())
                  .resolve(applied.id())
                  .resolve("claims.json");
          case "plan" ->
              root.resolve(PlanPaths.directory(world, applied.planId())).resolve("claims.json");
          case "lock" -> index.resolve("lock");
          default -> throw new IllegalArgumentException(target);
        };
    Files.delete(missing);
    assertInstanceOf(Verification.NotChecked.class, check(applied.id(), stone(3)).verdict());
    assertTrue(Files.notExists(missing));
  }
}
