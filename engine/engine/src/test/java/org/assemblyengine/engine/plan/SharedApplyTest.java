package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.apply.SharedWriter;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.PhysicalReads;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.world.WorldSubmission;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Apply a published plan through the same gates as an ordinary server transaction.
class SharedApplyTest {
  @TempDir Path root;
  private OpenedWorld world;
  private Planner planner;
  private DigestPrefix snapshot;
  private DigestPrefix registry;
  private final List<ApplyOutcome.Sent> finished = new ArrayList<>();

  @BeforeEach
  void setup() throws IOException {
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    Files.createDirectory(root.resolve("amber"));
    Files.writeString(
        root.resolve("amber/assembly.ae"),
        """
        assembly amber { dimension = "minecraft:overworld"
          bounds = { min = [0,0,0] max = [15,15,15] } }
        """);
    Files.writeString(
        root.resolve("amber/design.ae"),
        """
        cells amber.a { box = { min = [1,1,1] max = [1,1,1] } block = "minecraft:stone" }
        """);
    world = OpenedWorld.readAssembly(root, "amber");
    planner =
        new Planner(
            world,
            Fingerprint.of(new byte[0]).text(),
            new ComponentRegistry.Session(),
            new SnapshotCache());
    var air =
        new Snapshot(
            world.dimension(),
            0,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(PlanData.air(0, 0, 16)));
    snapshot = store(StoredKind.SNAPSHOT, air.toBytes());
    registry = store(StoredKind.REGISTRY, PlanData.supported().toBytes());
    var share = new ProtectionShare("amber", world.dimension(), List.of());
    var initial = new ProtectionShares("hall", Map.of("amber", share));
    Files.write(root.resolve(ProtectionShareFile.PATH), ProtectionShareFile.write(initial));
    Files.write(
        root.resolve(".ae-world/protections.json"), ProtectionShareFile.serverBytes(initial));
  }

  private DigestPrefix store(StoredKind kind, byte[] bytes) throws IOException {
    var directory = Files.createDirectories(root.resolve(kind.directory(world)));
    var digest = StoreReader.digest(bytes);
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  private String publish() throws IOException {
    return planner.publishShared(snapshot, registry, FileDurability.SYSTEM);
  }

  private ApplyOutcome apply(String id, ApplyMode mode) throws IOException {
    return SharedWriter.apply(
        world,
        new DigestPrefix(id.substring(2, 10)),
        "servers.json",
        "target",
        mode,
        _ -> {},
        (_, sent) -> finished.add(sent));
  }

  private void server(ScriptedMod mod, boolean sandbox) throws IOException {
    Files.writeString(
        root.resolve("servers.json"),
        """
        {"target":{"port":%d,"key":"test","sandbox":%b,"sites":["%s"]}}
        """
            .formatted(mod.port(), sandbox, root));
    var info =
        new Info(
            "0.1.0",
            "1.20.1",
            10,
            List.of(new Info.Dimension(world.dimension(), -64, 384)),
            2,
            ScratchBox.Absent.NONE,
            new Info.Settings(3, "daily at 04:00", Map.of(), true, false, true),
            Info.PROTOCOL_WITHOUT_PREDICTED);
    mod.on("GET /v1/info", new Reply(200, new String(info.toBytes(), StandardCharsets.UTF_8)))
        .on(
            "GET /v1/registry",
            new Reply(200, new String(PlanData.supported().toBytes(), StandardCharsets.UTF_8)));
  }

  private static Reply done(String id) {
    var result =
        new TransactionState(
            id + ":" + ReceiptStore.idOf(1),
            new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED),
            1,
            1,
            new Progress.Done(3));
    return new Reply(202, new String(result.toBytes(), StandardCharsets.UTF_8));
  }

  @Test
  void rehearsesWithoutPublishingOrCreatingLocks() throws IOException {
    var id = publish();
    var snapshotLock = root.resolve(StoredKind.SNAPSHOT.directory(world)).resolve(".plan.lock");
    Files.delete(snapshotLock);
    try (var mod = new ScriptedMod()) {
      server(mod, true);
      assertEquals(new ApplyOutcome.Rehearsed(id, 1), apply(id, ApplyMode.DRY_RUN));
      assertEquals(
          List.of("GET /v1/info Bearer test", "GET /v1/registry Bearer test"), mod.requests());
      assertFalse(Files.exists(snapshotLock));
      assertFalse(Files.exists(root.resolve(new ReceiptStore(world).directory())));
      assertTrue(finished.isEmpty());
      var worldLock = root.resolve(IndexReader.directory(world)).resolve("lock");
      Files.delete(worldLock);
      assertThrows(EngineIoException.class, () -> apply(id, ApplyMode.DRY_RUN));
      assertFalse(Files.exists(worldLock));
    }
  }

  @Test
  void readsDistantHeadersOnlyAtDiscoveryAndLockedPreflight() throws IOException {
    Files.createDirectory(root.resolve("blue"));
    Files.writeString(
        root.resolve("blue/assembly.ae"),
        """
        assembly blue { dimension = "minecraft:overworld"
          bounds = { min = [256,0,0] max = [271,15,15] } }
        """);
    var id = publish();
    var reads = new ArrayList<String>();
    try (var mod = new ScriptedMod()) {
      server(mod, true);
      var result =
          PhysicalReads.observe(
              reads,
              () ->
                  WorldSubmission.discover(root.resolve("blue"))
                      .apply(
                          new DigestPrefix(id.substring(2)),
                          "servers.json",
                          "target",
                          ApplyMode.DRY_RUN,
                          _ -> {},
                          (_, _) -> {}));
      assertInstanceOf(ApplyOutcome.Rehearsed.class, result);
      assertEquals(2, reads.stream().filter("blue/assembly.ae"::equals).count(), reads::toString);
    }
  }

  @Test
  void refusesAReplacementPlanWithTheSamePrefixBeforeAnyServerRead() throws IOException {
    var id = publish();
    var prefix = new DigestPrefix(id.substring(2, 3));
    var expected = id.substring(0, 17) + (id.endsWith("0") ? "1" : "0");
    try (var mod = new ScriptedMod()) {
      server(mod, true);
      var result =
          SharedWriter.apply(
              world,
              new SharedWriter.Selection(prefix, Optional.of(expected)),
              "servers.json",
              "target",
              ApplyMode.APPLY,
              _ -> {},
              (_, _) -> {});
      assertInstanceOf(ApplyOutcome.Refused.class, result);
      assertTrue(mod.requests().isEmpty());
      assertFalse(Files.exists(root.resolve(new ReceiptStore(world).directory())));
    }
  }

  @Test
  void rejectsMissingCoverageBeforeAnyServerRead() throws IOException {
    var id = publish();
    Files.delete(root.resolve(PlanPaths.coverage(world, id)));
    try (var mod = new ScriptedMod()) {
      server(mod, true);
      for (var mode : ApplyMode.values()) {
        assertThrows(ClaimDesign.Refusal.class, () -> apply(id, mode));
      }
      assertTrue(mod.requests().isEmpty());
      assertFalse(Files.exists(root.resolve(new ReceiptStore(world).directory())));
    }
  }

  @Test
  void requiresLiveInspectionEvenForARehearsal() throws IOException {
    var id = publish();
    try (var mod = new ScriptedMod()) {
      server(mod, false);
      for (var mode : ApplyMode.values()) {
        var result = assertInstanceOf(ApplyOutcome.Refused.class, apply(id, mode));
        assertEquals(Cause.NO_RECORD, result.findings().getFirst().cause());
      }
      assertTrue(mod.requests().isEmpty());
    }
  }

  @Test
  void publishesAndCommitsTheCheckedWriteOnce() throws IOException {
    var id = publish();
    var receipt = ReceiptStore.idOf(1);
    var path = new ReceiptStore(world).directory() + "/" + receipt;
    try (var mod = new ScriptedMod()) {
      server(mod, true);
      mod.on("POST /v1/transactions", done(id));
      assertEquals(new ApplyOutcome.Applied(id, receipt, path, 1), apply(id, ApplyMode.APPLY));
      assertEquals(
          List.of(
              "GET /v1/info Bearer test",
              "GET /v1/registry Bearer test",
              "PUT /v1/protections Bearer test",
              "POST /v1/transactions Bearer test"),
          mod.requests());
      assertTrue(Files.isRegularFile(root.resolve(path).resolve("claims.json")));
      var manifest = root.resolve(IndexReader.directory(world)).resolve("manifest.json");
      assertTrue(Files.isRegularFile(manifest));
      assertThrows(ClaimDesign.Refusal.class, () -> apply(id, ApplyMode.APPLY));
      assertEquals(4, mod.requests().size());
    }
  }

  @Test
  void checksTheLiveAdoptionAndCommitsWithoutATransaction() throws IOException {
    Files.writeString(
        root.resolve("amber/design.ae"),
        """
        cells amber.a {
          box = { min = [1,1,1] max = [1,1,1] }
          block = "minecraft:stone"
          adopt = in_place
        }
        """);
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(PlanData.STONE), List.of(new SnapshotChunk.Run(0, 4096)));
    var stone =
        new Snapshot(world.dimension(), 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    snapshot = store(StoredKind.SNAPSHOT, stone.toBytes());
    var id = publish();
    var receipt = ReceiptStore.idOf(1);
    var path = new ReceiptStore(world).directory() + "/" + receipt;
    try (var mod = new ScriptedMod()) {
      server(mod, true);
      mod.on(
          "GET /v1/snapshot", new Reply(200, new String(stone.toBytes(), StandardCharsets.UTF_8)));
      assertEquals(new ApplyOutcome.Applied(id, receipt, path, 0), apply(id, ApplyMode.APPLY));
      assertTrue(mod.requests().stream().anyMatch(route -> route.startsWith("GET /v1/snapshot?")));
      assertTrue(mod.requests().stream().noneMatch(route -> route.startsWith("POST ")));
      assertTrue(Files.isRegularFile(root.resolve(path).resolve("claims.json")));
      assertFalse(Files.exists(root.resolve(path).resolve("request.json")));
    }
  }

  @Test
  void reportsACommittedStageUnderTheWorldLockBeforeStartingTheNext() throws IOException {
    Files.writeString(
        root.resolve("amber/top.ae"),
        """
        cells amber.b { box = { min = [1,2,1] max = [1,2,1] } block = "minecraft:grass" }
        """);
    var id = planner.publishShared(snapshot, registry, 1, FileDurability.SYSTEM);
    try (var mod = new ScriptedMod()) {
      server(mod, true);
      mod.on("POST /v1/transactions", done(id));
      assertThrows(
          IllegalStateException.class,
          () ->
              SharedWriter.apply(
                  world,
                  new DigestPrefix(id.substring(2)),
                  "servers.json",
                  "target",
                  ApplyMode.APPLY,
                  _ -> {},
                  (_, sent) -> {
                    assertThrows(EngineIoException.class, () -> IndexFiles.planningLock(world));
                    finished.add(sent);
                    throw new IllegalStateException("Stop after one stage.");
                  }));
      assertEquals(1, finished.size());
      assertEquals(0, finished.getFirst().stage());
      Planner.preflightShared(world, id, 1);
      assertEquals(1, mod.requests().stream().filter(route -> route.startsWith("POST ")).count());
    }
  }
}
