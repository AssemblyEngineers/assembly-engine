package org.assemblyengine.engine.plan;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.DirectSupport;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// The checked target, block packs and review used to prepare one transaction.
public record ApplyPreparation(
    String server,
    long notAfterTick,
    RequestMasks.Form form,
    Registry registry,
    List<Family> families,
    ReceiptStore.Review review,
    Map<Position, Content> observed) {
  /// Keep the family declarations fixed across request and metadata construction.
  public ApplyPreparation {
    families = List.copyOf(families);
    observed = Map.copyOf(observed);
  }

  /// A request with no changes to its planned expectations.
  public ApplyPreparation(
      String server,
      long notAfterTick,
      RequestMasks.Form form,
      Registry registry,
      List<Family> families,
      ReceiptStore.Review review) {
    this(server, notAfterTick, form, registry, families, review, Map.of());
  }

  /// Only the observed preimage can differ. Keep the planned unit boundaries and writes.
  public List<List<Cell>> units(PlanReading.Request request) {
    var units = request.cells().units();
    if (observed.isEmpty()) return units;
    return units.stream().map(unit -> unit.stream().map(this::observedCell).toList()).toList();
  }

  /// Reject any substitution that does not match the selected plan's original cell.
  private Cell observedCell(Cell cell) {
    var found = observed.get(cell.at());
    if (found == null) return cell;
    if (ContentEquality.gameChange(found, cell.expect()) == ContentEquality.GameChange.NONE) {
      throw new IllegalArgumentException("Unrecognized change at " + cell.at());
    }
    return new Cell(cell.at(), found, cell.write());
  }

  /// Use the same request and rollback metadata for ordinary and shared plans.
  public ReceiptStore.ApplyInputs inputs(
      PlanReading.Request request,
      List<StoredReceipt.ConfirmChunk> releases,
      List<Position> supports) {
    var cells = request.cells();
    return new ReceiptStore.ApplyInputs(
        request.planId(),
        server,
        ReceiptPlan.confirmChunks(request),
        request.releases().names().isEmpty() ? List.of() : releases,
        supports,
        Optional.of(RollbackOrder.of(units(request), registry, families)),
        at -> cells.air(at) == Air.RUNNING_WATER);
  }

  /// The receipt ID supplies the last part of the transaction key.
  public ReceiptStore.RequestBuilder builder(PlanReading.Request request) {
    var units = units(request);
    var masks = Fidelity.masks(families, units, form);
    return id ->
        new TransactionRequest(
            request.planId() + ":" + id, request.dimension(), notAfterTick, masks, units);
  }

  /// Include gravity supports even when they are writes in an earlier stage.
  public static List<Position> supports(PlanReading.Request request, Set<String> falling) {
    if (falling.isEmpty()) return request.supports();
    var supports =
        new TreeSet<>(
            Comparator.comparingLong(Position::y)
                .thenComparingLong(Position::z)
                .thenComparingLong(Position::x));
    for (var unit : request.cells().units()) {
      for (var cell : unit) {
        if (falling.contains(cell.write().block())) supports.add(DirectSupport.below(cell.at()));
      }
    }
    request.cells().units().forEach(unit -> unit.forEach(cell -> supports.remove(cell.at())));
    supports.addAll(request.supports());
    return List.copyOf(supports);
  }

  /// Derive external supports from the checked pack declarations.
  public List<Position> supports(PlanReading.Request request) {
    return supports(request, Planner.fallingBlocks(families));
  }
}
