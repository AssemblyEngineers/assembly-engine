package org.assemblyengine.engine.ownership;

import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.receipt.WaterWrites;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// A selected plan request bound to the receipt's durable writes and confirmation chunks.
public record ReceiptPlan(PlanReading.Request request, Equality equality) {
  /// The plan id and stage select a candidate. Its ownership is evidence only when the ordered
  /// request and confirmation coverage agree with the receipt. The masks come from that request.
  public static Optional<ReceiptPlan> match(
      ReceiptStore store, StoredReceipt receipt, PlanReading.Accepted whole)
      throws EngineIoException {
    if (!(receipt.kind() instanceof StoredReceipt.Kind.Apply apply)
        || !whole.planId().equals(receipt.planId())) {
      return Optional.empty();
    }
    Optional<PlanReading.Request> selected = whole.request(apply.stage());
    if (selected.isEmpty()) {
      return Optional.empty();
    }

    PlanReading.Request request = selected.get();
    if (!receipt.indexOnly()
        && !receipt
            .sentRequest()
            .runningWater()
            .equals(
                WaterWrites.of(
                    request.cells().units(), at -> request.cells().air(at) == Air.RUNNING_WATER))) {
      return Optional.empty();
    }
    return requestMasks(store, receipt, request.dimension(), request.cells().units())
        .filter(_ -> Set.copyOf(apply.confirmChunks()).equals(Set.copyOf(confirmChunks(request))))
        .map(masks -> new ReceiptPlan(request, new Equality(masks)));
  }

  /// Recovery checks release coverage against the pre-merge index because rollback relies on the
  /// recorded chunks. When there are releases, the view covers the request's whole dimension. A
  /// write under a different scoped role can proceed only if those releases retire the occupant.
  public boolean matchesIndex(StoredReceipt.Kind.Apply apply, IndexView before) {
    return before.matches(apply, request);
  }

  /// Records the confirm chunks in coordinate order so rollback can find the adoptions.
  public static List<StoredReceipt.ConfirmChunk> confirmChunks(PlanReading.Request request) {
    var chunks =
        new TreeSet<StoredReceipt.ConfirmChunk>(
            Comparator.comparingLong(StoredReceipt.ConfirmChunk::cx)
                .thenComparingLong(StoredReceipt.ConfirmChunk::cz));
    for (PlanReading.Confirm confirm : request.cells().confirms()) {
      Chunk chunk = Chunk.of(request.dimension(), confirm.at());
      chunks.add(new StoredReceipt.ConfirmChunk(chunk.cx(), chunk.cz()));
    }
    return List.copyOf(chunks);
  }

  /// Records the chunks with live primary owners or co-owners the plan releases.
  public static List<StoredReceipt.ConfirmChunk> releaseChunks(
      IndexView view, PlanReading.Releases releases) {
    return view.releaseChunks(releases);
  }

  /// Match the dimension, atomic units and ordered cells. A request can record an observed soil or
  /// leaf state in place of the planned expectation. An unsent receipt can establish only that the
  /// dimension matches and the selected request has no write units.
  public static Optional<Map<String, Mask>> requestMasks(
      ReceiptStore store, StoredReceipt receipt, String dimension, List<List<Cell>> units)
      throws EngineIoException {
    if (receipt.request() instanceof StoredReceipt.Request.Unsent unsent) {
      return dimension.equals(unsent.dimension()) && units.isEmpty()
          ? Optional.of(Map.of())
          : Optional.empty();
    }

    var cells = new OrderedCells(units.stream().flatMap(List::stream).iterator());
    TransactionRequest.Outline request = store.cells(receipt).walk(cells::accept);
    return dimension.equals(request.dimension())
            && request.purpose() == Purpose.PLAN
            && cells.matched()
            && sameUnitSizes(units, request.unitSizes())
        ? Optional.of(request.masks())
        : Optional.empty();
  }

  /// Equal cells in the same order can still have different boundaries between atomic units.
  private static boolean sameUnitSizes(List<List<Cell>> units, List<Integer> sizes) {
    if (units.size() != sizes.size()) {
      return false;
    }
    for (int i = 0; i < sizes.size(); i++) {
      if (units.get(i).size() != sizes.get(i)) {
        return false;
      }
    }
    return true;
  }

  /// Compares in one pass while the request reader continues to validate the full stream.
  private static final class OrderedCells {
    private final Iterator<Cell> expected;
    private boolean equal = true;

    private OrderedCells(Iterator<Cell> expected) {
      this.expected = expected;
    }

    /// Only a game change can replace the planned expectation. The rest of the cell must match.
    private void accept(Cell sent) {
      if (!equal || !expected.hasNext()) {
        equal = false;
        return;
      }
      var planned = expected.next();
      equal =
          planned.equals(sent)
              || (planned.at().equals(sent.at())
                  && planned.write().equals(sent.write())
                  && planned.runningWaterOf().equals(sent.runningWaterOf())
                  && ContentEquality.gameChange(sent.expect(), planned.expect())
                      != ContentEquality.GameChange.NONE);
    }

    private boolean matched() {
      return equal && !expected.hasNext();
    }
  }
}
