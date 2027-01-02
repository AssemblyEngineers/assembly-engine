package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionState;

/// Prepare a real shared plan and its indexed apply without a running server.
public final class SharedRollbackFixture {
  private final OpenedWorld world;
  private final Planner planner;
  private final DigestPrefix registry;

  public SharedRollbackFixture(Path root) throws IOException {
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    for (var name : List.of("amber", "blue")) {
      Files.createDirectories(root.resolve(name));
      Files.writeString(
          root.resolve(name + "/assembly.ae"),
          "assembly "
              + name
              + " { dimension = \"minecraft:overworld\""
              + " bounds = { min = [0,0,0] max = [15,15,15] } }");
    }
    Files.writeString(
        root.resolve("amber/dabs.ae"),
        "cells amber.b { box = { min = [1,1,1] max = [1,1,1] } block = \"minecraft:stone\" }");
    world = OpenedWorld.readAssembly(root, "amber");
    planner =
        new Planner(
            world,
            Fingerprint.of(new byte[0]).text(),
            new ComponentRegistry.Session(),
            new SnapshotCache());
    registry = store(StoredKind.REGISTRY, PlanData.supported().toBytes());
    publishProtections(List.of());
  }

  public OpenedWorld world() {
    return world;
  }

  /// A sibling's protection survives the removal of its header.
  public void protect() throws IOException {
    var at = new Position(1, 1, 1);
    publishProtections(List.of(new ProtectionShare.Guard("guard", new Box(at, at), List.of())));
  }

  /// Remove the original assembly and confirm the published change from its sibling.
  public void dropOriginalShare() throws IOException {
    Files.delete(world.root().resolve("amber/dabs.ae"));
    Files.delete(world.root().resolve("amber/assembly.ae"));
    var sibling = OpenedWorld.readAssembly(world.root(), "blue");
    var preview = DropProtections.preview(sibling, "amber");
    DropProtections.confirm(sibling, "amber", Fingerprint.of(preview.data()));
  }

  private void publishProtections(List<ProtectionShare.Guard> guards) throws IOException {
    var shares =
        new ProtectionShares(
            world.world(),
            Map.of(
                "amber", new ProtectionShare("amber", world.dimension(), List.of()),
                "blue", new ProtectionShare("blue", world.dimension(), guards)));
    Files.write(world.root().resolve(ProtectionShareFile.PATH), ProtectionShareFile.write(shares));
    Files.write(
        world.root().resolve(".ae-world/protections.json"),
        ProtectionShareFile.serverBytes(shares));
  }

  private DigestPrefix store(StoredKind kind, byte[] bytes) throws IOException {
    var directory = Files.createDirectories(world.root().resolve(kind.directory(world)));
    var digest = StoreReader.digest(bytes);
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  private String plan(SnapshotChunk chunk) throws IOException {
    var snapshot =
        new Snapshot(world.dimension(), 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    return planner.publishShared(
        store(StoredKind.SNAPSHOT, snapshot.toBytes()), registry, FileDurability.SYSTEM);
  }

  public StoredReceipt offline() throws IOException {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(PlanData.STONE), List.of(new SnapshotChunk.Run(0, 4096)));
    return Planner.refreshShared(world, plan(chunk), "sandbox", FileDurability.SYSTEM)
        .orElseThrow();
  }

  /// Two independent cells let the live selection skip just the protected one.
  public StoredReceipt sentPair() throws IOException {
    Files.writeString(
        world.root().resolve("amber/dabs.ae"),
        "cells amber.b { box = { min = [1,1,1] max = [2,1,1] } block = \"minecraft:stone\" }");
    return sent();
  }

  public StoredReceipt sent() throws IOException {
    var id = plan(PlanData.air(0, 0, 16));
    var preparation =
        new ApplyPreparation(
            "sandbox",
            610,
            RequestMasks.Form.WITHOUT_PREDICTED,
            PlanData.supported(),
            List.of(),
            new ReceiptStore.Review(Optional.empty()));
    try (var lock = IndexFiles.sharedLock(world, FileDurability.SYSTEM)) {
      var prepared = Planner.prepareSharedWrite(lock, id, OptionalInt.empty(), preparation);
      var result =
          new TransactionState(
              prepared.sentRequest().key(),
              new TransactionState.Request.Recorded(prepared.requestFingerprint()),
              prepared.request().cellCount(),
              prepared.request().cellCount(),
              new Progress.Done(2));
      var done = new ReceiptStore(world).complete(prepared, new StoredReceipt.Status.Done(result));
      return Planner.publishSharedWrite(lock, done);
    }
  }
}
