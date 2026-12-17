package org.assemblyengine.engine.index;

import static org.assemblyengine.engine.index.IndexSites.base;
import static org.assemblyengine.engine.index.IndexSites.owner;
import static org.assemblyengine.engine.index.IndexSites.planOf;
import static org.assemblyengine.engine.index.IndexSites.scoped;
import static org.assemblyengine.engine.index.IndexSites.withScoped;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins ownership history across partial changes and at the manifest counter limit.
class IndexMergeBoundaryTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String DIMENSION = "minecraft:overworld";
  private static final Position CLAIMED = new Position(0, 0, 0);
  private static final Position NEIGHBOR = new Position(1, 0, 0);
  private static final Position RELEASE_ONLY = new Position(-1, 0, 0);
  private static final Position UNTOUCHED = new Position(32, 0, 0);
  private static final String GLAZE = "shapes:glaze";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content DIRT = new Content.Plain("minecraft:dirt", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content TERRACOTTA = new Content.Plain("minecraft:terracotta", Map.of());

  @TempDir Path site;

  @Test
  void undoingAClaimAndPartialReleasePreservesLaterOwnershipAtItsNeighbor() throws IOException {
    IndexView before = sharedOwnership();
    var releaseChunks =
        List.of(new StoredReceipt.ConfirmChunk(-1, 0), new StoredReceipt.ConfirmChunk(0, 0));
    StoredReceipt applying = done(releaseChunks, CLAIMED);
    var claim = new PlanCell.Owner("paint", scoped(GLAZE));
    var plan =
        IndexSites.releasing(
            planOf(
                PLAN,
                writes(CLAIMED),
                List.of(),
                Set.of("paint"),
                withScoped(GLAZE),
                Map.of(CLAIMED, claim)),
            List.of("path"),
            1);
    StoredReceipt applied = IndexSites.merge(site, applying, plan);
    IndexView merged = IndexSites.view(site);

    Chunk near = Chunk.of(DIMENSION, CLAIMED);
    Chunk far = Chunk.of(DIMENSION, RELEASE_ONLY);
    String untouched = Chunk.of(DIMENSION, UNTOUCHED).path();
    var floor = IndexRecord.live(CLAIMED, 1, 1, 1, List.of(2));
    var farFloor = IndexRecord.live(RELEASE_ONLY, 1, 1, 1, List.of(2));
    assertEquals(
        List.of(
            floor.withUntil(2),
            IndexRecord.live(CLAIMED, 1, 1, 2),
            IndexRecord.live(CLAIMED, 2, 3, 2)),
        merged.records(near));
    assertEquals(
        List.of(farFloor.withUntil(2), IndexRecord.live(RELEASE_ONLY, 1, 1, 2)),
        merged.records(far));
    assertEquals(
        before.manifest().files().get(untouched), merged.manifest().files().get(untouched));
    assertEquals(List.of(far, near), IndexChange.chunks(IndexSites.unstaged(plan), applied));

    var store = new ReceiptStore(site);
    StoredReceipt later = done(List.of(), NEIGHBOR);
    IndexSites.merge(site, later, IndexSites.plan(PLAN, store.request(later), "floor"));
    IndexView beforeRollback = IndexSites.view(site);
    StoredReceipt rollback = doneRollback(store, applied);
    IndexChange undone = IndexChange.unmerge(beforeRollback, applied, rollback, List.of(near, far));

    assertEquals(
        List.of(floor, IndexRecord.live(NEIGHBOR, 1, 1, 3)), undone.chunks().get(near.path()));
    assertEquals(before.records(far), undone.chunks().get(far.path()));
    assertFalse(undone.chunks().containsKey(untouched));
    assertEquals(
        before.manifest().files().get(untouched), undone.manifest().files().get(untouched));
    assertEquals(merged.manifest().roles(), undone.manifest().roles());
  }

  @Test
  void aReadBackScopedConfirmationBlocksTheNextWriteUnderAnotherScopedRole() throws IOException {
    var above = new Position(1, 1, 0);
    var far = new Position(16, 0, 0);
    seedScopedShares(above, far);

    List<List<Cell>> units = List.of(List.of(new Cell(NEIGHBOR, STONE, TERRACOTTA)));
    var confirms =
        List.of(
            new PlanReading.Confirm(CLAIMED, STONE, "stripe"),
            new PlanReading.Confirm(above, STONE, "stripe"));
    var stripe = new PlanCell.Owner("stripe", scoped(GLAZE));
    var plan =
        IndexSites.releasing(
            planOf(
                PLAN,
                units,
                confirms,
                Set.of("wall", "paint", "stripe"),
                withScoped(GLAZE),
                Map.of(CLAIMED, stripe, NEIGHBOR, stripe, above, stripe)),
            List.of("gate"),
            2);
    assertEquals(Map.of(NEIGHBOR, GLAZE), plan.cells().scopedWrites());

    StoredReceipt applying =
        IndexSites.done(
            site,
            PLAN,
            List.of(new StoredReceipt.ConfirmChunk(0, 0)),
            List.of(new StoredReceipt.ConfirmChunk(0, 0), new StoredReceipt.ConfirmChunk(1, 0)),
            id -> new TransactionRequest(PLAN + ":" + id, DIMENSION, 1728600, Map.of(), units));
    IndexSites.merge(site, applying, plan);
    IndexView read = IndexSites.view(site);
    assertEquals(
        Map.of(
            Chunk.of(DIMENSION, CLAIMED).path(),
            "sha256:095de8ef2b66d62cde998db65ea36916fb272f906e771a9dc1f12ecf3fef24f3",
            Chunk.of(DIMENSION, far).path(),
            "sha256:9d9742b171db458007bf536904bc1ab30ec9ccd0bb7f9c4a75e047f221503e4d"),
        read.manifest().files());

    var surface = scoped("shapes:surface");
    var next =
        planOf(
            PLAN,
            List.of(List.of(new Cell(above, STONE, TERRACOTTA))),
            List.of(),
            Set.of("face", "stripe"),
            withScoped(GLAZE, surface.name()),
            Map.of(above, new PlanCell.Owner("face", surface)));
    assertTrue(IndexChange.conflictsWithScopedWrites(read, IndexSites.unstaged(next)));
  }

  private void seedScopedShares(Position above, Position far) throws IOException {
    List<List<Cell>> baseWrites =
        List.of(
            List.of(
                new Cell(CLAIMED, AIR, DIRT), new Cell(NEIGHBOR, AIR, DIRT),
                new Cell(above, AIR, STONE), new Cell(far, AIR, STONE)));
    StoredReceipt baseReceipt =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(PLAN + ":" + id, DIMENSION, 1728600, Map.of(), baseWrites));
    var basePlan =
        planOf(
            PLAN,
            baseWrites,
            List.of(),
            Set.of("gate", "wall"),
            base(),
            Map.of(
                CLAIMED,
                owner("wall"),
                NEIGHBOR,
                owner("wall"),
                above,
                owner("wall"),
                far,
                owner("gate")),
            Map.of(CLAIMED, List.of("gate"), NEIGHBOR, List.of("gate")));
    IndexSites.merge(site, baseReceipt, basePlan);

    List<List<Cell>> scopedWrites =
        List.of(List.of(new Cell(CLAIMED, DIRT, STONE), new Cell(NEIGHBOR, DIRT, STONE)));
    StoredReceipt glazeReceipt =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, DIMENSION, 1728600, Map.of(), scopedWrites));
    var paint = new PlanCell.Owner("paint", scoped(GLAZE));
    IndexSites.merge(
        site,
        glazeReceipt,
        planOf(
            PLAN,
            scopedWrites,
            List.of(),
            Set.of("paint", "gate", "wall"),
            withScoped(GLAZE),
            Map.of(CLAIMED, paint, NEIGHBOR, paint)));
  }

  private static StoredReceipt doneRollback(ReceiptStore store, StoredReceipt applied)
      throws IOException {
    StoredReceipt prepared = store.prepareRollback(applied, applied.server(), 1728600, Map.of());
    var request = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    long cells = prepared.request().cellCount();
    var result =
        new TransactionState(
            prepared.sentRequest().key(), request, cells, cells, new Progress.Done(3));
    return store.complete(prepared, new StoredReceipt.Status.Done(result));
  }

  @Test
  void theLastIdLeavesAValidCounterAndRoleConflictTakesPrecedenceOverExhaustion()
      throws IOException {
    var roles = new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false)));
    var manifest =
        new IndexManifest(
            new TreeMap<>(), roles, Integer.MAX_VALUE - 1, 2, new TreeMap<>(), Optional.empty());
    var before = new IndexView(false, manifest, new TreeMap<>(), List.of());
    StoredReceipt receipt = done(List.of(), CLAIMED);
    var plan =
        planOf(
            PLAN,
            writes(CLAIMED),
            List.of(),
            Set.of("floor"),
            base(),
            Map.of(CLAIMED, owner("floor")));
    IndexChange change = IndexChange.merge(before, receipt, IndexSites.unstaged(plan));

    assertEquals(Map.of("floor", Integer.MAX_VALUE - 1), change.manifest().elements());
    assertEquals(Integer.MAX_VALUE, change.manifest().nextElement());

    var full = new IndexView(true, change.manifest(), change.chunks(), List.of());
    StoredReceipt next = done(List.of(), NEIGHBOR);
    var differentBase = new PlanCell.Role("core:base", "body", true);
    var conflict =
        planOf(
            PLAN,
            writes(NEIGHBOR),
            List.of(),
            Set.of("wall"),
            Map.of(differentBase.name(), differentBase),
            Map.of(NEIGHBOR, new PlanCell.Owner("wall", differentBase)));
    var matching =
        planOf(
            PLAN,
            writes(NEIGHBOR),
            List.of(),
            Set.of("wall"),
            base(),
            Map.of(NEIGHBOR, owner("wall")));
    assertEquals(
        "index-role-unchanged-since-apply-checked",
        assertThrows(
                EngineFault.class,
                () -> IndexChange.merge(full, next, IndexSites.unstaged(conflict)))
            .invariant());
    assertEquals(
        "index-ids-fit-the-counter",
        assertThrows(
                EngineFault.class,
                () -> IndexChange.merge(full, next, IndexSites.unstaged(matching)))
            .invariant());
  }

  private IndexView sharedOwnership() throws IOException {
    StoredReceipt first = done(List.of(), CLAIMED, RELEASE_ONLY, UNTOUCHED);
    var plan =
        planOf(
            PLAN,
            writes(CLAIMED, RELEASE_ONLY, UNTOUCHED),
            List.of(),
            Set.of("floor", "path"),
            base(),
            Map.of(
                CLAIMED, owner("floor"), RELEASE_ONLY, owner("floor"), UNTOUCHED, owner("floor")),
            Map.of(CLAIMED, List.of("path"), RELEASE_ONLY, List.of("path")));
    IndexSites.merge(site, first, plan);
    return IndexSites.view(site);
  }

  private StoredReceipt done(List<StoredReceipt.ConfirmChunk> releases, Position... cells)
      throws IOException {
    return IndexSites.done(
        site,
        PLAN,
        List.of(),
        releases,
        id -> new TransactionRequest(PLAN + ":" + id, DIMENSION, 1728600, Map.of(), writes(cells)));
  }

  private static List<List<Cell>> writes(Position... cells) {
    return List.of(Arrays.stream(cells).map(at -> new Cell(at, AIR, STONE)).toList());
  }
}
