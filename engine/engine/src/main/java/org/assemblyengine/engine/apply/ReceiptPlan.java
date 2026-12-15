package org.assemblyengine.engine.apply;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// A selected plan request that matches the durable apply request, with its comparison masks.
record ReceiptPlan(PlanReading.Request request, Equality equality) {
  /// The plan id and optional stage number select a candidate. Before using its ownership, compare
  /// its write units with the receipt's stored request. Confirmations and releases come from the
  /// selected plan. This match leaves the receipt's chunk lists unchecked against those changes.
  static Optional<ReceiptPlan> match(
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
    return requestMasks(store, receipt, request.dimension(), request.cells().units())
        .map(masks -> new ReceiptPlan(request, new Equality(masks)));
  }

  /// Matches the dimension, atomic unit boundaries and ordered cells, including both contents of
  /// every cell. The masks govern later world comparisons. An unsent receipt can establish only
  /// that the dimension matches and the selected request has no write units.
  static Optional<Map<String, Mask>> requestMasks(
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
