package org.assemblyengine.engine.ownership;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.reader.Reading;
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

/// A rollback can revive several stages of the same plan, including the first stage's adoptions.
class RestoredWaterTest {
  private static final String PLAN = "p-e4747f74a8ae269a";
  private static final String DIMENSION = "minecraft:overworld";
  private static final Position FIRST = new Position(0, 0, 0);
  private static final Position SECOND = new Position(1, 0, 0);
  private static final Position ADOPTED = new Position(2, 0, 0);
  private static final Position SOURCE = new Position(3, 0, 0);
  private static final Position WATER = new Position(4, 0, 0);
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content RUNNING = new Content.Plain("minecraft:water", Map.of("level", "6"));
  private static final PlanCell.Role FLOW = new PlanCell.Role("channel:flow", "body", false, true);
  private static final PlanCell.Owner OWNER = new PlanCell.Owner("bed", FLOW);

  @TempDir Path site;

  @Test
  void readsThePlanOnceAndDistinguishesAdoptedAirFromWaterWrites() throws IOException {
    var store = new ReceiptStore(site);
    var plan = plan();
    var first = stage(store, plan.stage(0));
    var second = stage(store, plan.stage(1));
    var records =
        List.of(
            IndexRecord.live(FIRST, 1, 1, 1),
            IndexRecord.live(SECOND, 1, 1, 2),
            IndexRecord.live(ADOPTED, 1, 1, 1),
            IndexRecord.live(SOURCE, 1, 1, 1),
            IndexRecord.live(WATER, 1, 1, 2));
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("bed", 1)),
            new TreeMap<>(Map.of(FLOW.name(), new IndexManifest.Role("body", 1, false, true))),
            2,
            2,
            new TreeMap<>(),
            second.id());
    var chunks = new TreeMap<>(Map.of(Chunk.of(DIMENSION, FIRST).path(), records));
    var view = new IndexView(true, manifest, chunks, List.of());
    var history = new OwnershipHistory(site, store, view, Map.of(1L, first, 2L, second), DIMENSION);
    var reads = new ArrayList<String>();
    var restored =
        history.restoredAir(
            records,
            id -> {
              reads.add(id);
              return new Reading.Accepted<>(plan);
            });
    assertEquals(List.of(PLAN), reads);
    assertEquals(Set.of(FIRST, SECOND, ADOPTED), restored);
  }

  /// The first stage adopts running water and a source. The second also writes water directly.
  private static PlanReading.Accepted plan() {
    var units =
        List.of(
            List.of(new Cell(FIRST, STONE, WriteCell.AIR)),
            List.of(new Cell(SECOND, STONE, WriteCell.AIR), new Cell(WATER, STONE, RUNNING)));
    var confirms =
        List.of(
            new PlanReading.Confirm(ADOPTED, RUNNING, "bed"),
            new PlanReading.Confirm(
                SOURCE, new Content.Plain("minecraft:water", Map.of("level", "0")), "bed"));
    var owners = Map.of(FIRST, OWNER, SECOND, OWNER, ADOPTED, OWNER, SOURCE, OWNER, WATER, OWNER);
    return new PlanReading.Accepted(
        PLAN,
        DIMENSION,
        new PlanReading.Origin("", ""),
        false,
        new PlanReading.Cells(units, confirms, List.of(), owners, Map.of()),
        new PlanReading.Declared(
            new TreeSet<>(List.of("bed")), new TreeMap<>(Map.of(FLOW.name(), FLOW))),
        new PlanReading.Supports(List.of(), List.of(List.of(), List.of())),
        Optional.of(new Staging(2, List.of(1, 1))),
        new PlanReading.Releases(List.of(), 0),
        Set.of(),
        new PlanReading.PlanMetadata(new TreeMap<>(), List.of(), List.of()));
  }

  /// Persist each request so the same fingerprint and stage checks run as during rollback.
  private static StoredReceipt stage(ReceiptStore store, PlanReading.Request request)
      throws IOException {
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN,
            "sandbox",
            ReceiptPlan.confirmChunks(request),
            List.of(),
            List.of(),
            Optional.empty(),
            _ -> true);
    var prepared =
        store.prepareStage(
            inputs,
            request.stageNumber().orElseThrow(),
            new ReceiptStore.Review(Optional.empty()),
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, DIMENSION, 1728600, Map.of(), request.cells().units()));
    long count = prepared.request().cellCount();
    var result =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            count,
            count,
            new Progress.Done(1728003));
    return store.complete(prepared, new StoredReceipt.Status.Done(result));
  }
}
