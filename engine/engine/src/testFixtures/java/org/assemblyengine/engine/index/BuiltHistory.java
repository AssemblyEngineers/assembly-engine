package org.assemblyengine.engine.index;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// The blocks that earlier applied plans built in a world, recorded as `ae apply` records them: a
/// receipt for each plan and a merge into the ownership index. The blocks belong to no element and
/// lie in chunks west of the design, so a plan of the design has no reason to read any of them.
public final class BuiltHistory {
  /// The most blocks one unit of a transaction takes.
  private static final int UNIT_BLOCKS = 4096;

  private static final int RECEIPT_UNITS = 16;
  private static final int RECEIPT_BLOCKS = UNIT_BLOCKS * RECEIPT_UNITS;

  /// The blocks of history in one chunk column, above the layers that a design stands on.
  private static final int COLUMN_BLOCKS = 16 * 16 * 14;

  private static final int COLUMNS_PER_ROW = 64;
  private static final int LOWEST = 66;

  private BuiltHistory() {}

  /// Records the number of blocks in the world at `root`, which has no history yet.
  public static void write(Path root, int blocks) throws IOException {
    if (blocks == 0) return;
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    List<StoredReceipt> receipts = List.of();
    for (int from = 0; from < blocks; from += RECEIPT_BLOCKS) {
      String planId = "p-" + HexFormat.of().toHexDigits((long) (from / RECEIPT_BLOCKS));
      List<List<Cell>> units = units(from, Math.min(blocks, from + RECEIPT_BLOCKS));
      StoredReceipt done = done(store, planId, units);
      var all = new ArrayList<>(receipts);
      all.add(done);
      receipts = merge(layout, store, all, done, planOf(planId, units));
    }
  }

  private static StoredReceipt done(ReceiptStore store, String planId, List<List<Cell>> units)
      throws IOException {
    StoredReceipt prepared =
        store.prepare(
            new ReceiptStore.ApplyInputs(
                planId, "sandbox", List.of(), List.of(), List.of(), Optional.empty()),
            id -> request(planId + ":" + id, units));
    long cells = prepared.request().cellCount();
    var state =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            cells,
            cells,
            new Progress.Done(2));
    return store.complete(prepared, new StoredReceipt.Status.Done(state));
  }

  private static PlanReading.Request planOf(String planId, List<List<Cell>> units) {
    return IndexSites.unowned(planId, request(planId, units))
        .request(OptionalInt.empty())
        .orElseThrow();
  }

  private static TransactionRequest request(String key, List<List<Cell>> units) {
    return new TransactionRequest(key, "minecraft:overworld", 1728600, Map.of(), units);
  }

  private static List<StoredReceipt> merge(
      WorldLayout layout,
      ReceiptStore store,
      List<StoredReceipt> receipts,
      StoredReceipt done,
      PlanReading.Request plan)
      throws IOException {
    try (IndexFiles.Lock lock = IndexFiles.lock(layout)) {
      var reading = IndexReader.part(layout, receipts, IndexChange.chunks(plan, done));
      if (!(reading instanceof Reading.Accepted<IndexView> accepted)) {
        throw new IllegalStateException("the index of the built history is refused: " + reading);
      }
      return IndexFiles.commit(
          lock, layout.root(), store, receipts, IndexChange.merge(accepted.value(), done, plan));
    }
  }

  private static List<List<Cell>> units(int from, int to) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var units = new ArrayList<List<Cell>>();
    for (int start = from; start < to; start += UNIT_BLOCKS) {
      var unit = new ArrayList<Cell>();
      for (int at = start; at < Math.min(to, start + UNIT_BLOCKS); at++) {
        unit.add(new Cell(position(at), air, stone));
      }
      units.add(List.copyOf(unit));
    }
    return units;
  }

  private static Position position(int at) {
    int column = at / COLUMN_BLOCKS;
    int local = at % COLUMN_BLOCKS;
    return new Position(
        -16 * (1 + column % COLUMNS_PER_ROW) + local % 16,
        LOWEST + local / 256,
        16 * (column / COLUMNS_PER_ROW) + local % 256 / 16);
  }
}
