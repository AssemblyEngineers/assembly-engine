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
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.core.ContentEquality.Air;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.receipt.WaterWrites;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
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
    PlanReading.Releases releases = request.releases();
    // An unsent apply can still have selected releases with no live records left to retire.
    if (request.cells().units().isEmpty() && releases.names().isEmpty()) {
      return false;
    }
    return Set.copyOf(apply.releaseChunks()).equals(Set.copyOf(releaseChunks(before, releases)))
        && !IndexChange.releasedSince(before, releases)
        && !IndexChange.conflictsWithScopedWrites(before, request);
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
    return view.releasedChunks(releases.names()).stream()
        .map(chunk -> new StoredReceipt.ConfirmChunk(chunk.cx(), chunk.cz()))
        .toList();
  }

  /// Matches the dimension, atomic unit boundaries and ordered cells, including both contents of
  /// every cell. The masks govern later world comparisons. An unsent receipt can establish only
  /// that the dimension matches and the selected request has no write units.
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

    private void accept(Cell sent) {
      equal = equal && expected.hasNext() && expected.next().equals(sent);
    }

    private boolean matched() {
      return equal && !expected.hasNext();
    }
  }
}
