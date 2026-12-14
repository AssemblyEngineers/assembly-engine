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

/// The plan view an apply receipt sent and the equality it asked the server to use.
record ReceiptPlan(PlanReading.Accepted plan, Equality equality) {
  /// A stage number only selects a candidate. The receipt store can validate its files on its own,
  /// but only a match against the plan permits using the candidate's cells and owners.
  static Optional<ReceiptPlan> match(
      ReceiptStore store, StoredReceipt receipt, PlanReading.Accepted whole)
      throws EngineIoException {
    if (!(receipt.kind() instanceof StoredReceipt.Kind.Apply apply)
        || !whole.planId().equals(receipt.planId())) {
      return Optional.empty();
    }
    var stage = apply.stage();
    Optional<PlanReading.Accepted> selected =
        stage.isPresent() ? whole.forReceipt(stage.getAsInt()) : whole.forReceipt();
    if (selected.isEmpty()) {
      return Optional.empty();
    }

    PlanReading.Accepted plan = selected.get();
    return requestMasks(store, receipt, plan.dimension(), plan.cells().units())
        .map(masks -> new ReceiptPlan(plan, new Equality(masks)));
  }

  /// Returns the masks only when the dimension, unit boundaries and every cell in write order
  /// match. Cell equality is exact here because the request must carry both contents the plan
  /// supplied. The masks govern comparison with the world.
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

  /// The request reader validates the full stream while retaining only the current sent cell.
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
