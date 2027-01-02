package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.command.BuildCheck.ForeignCell;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimHistory.Verified;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// A historical check needs the applied rows, not the current preflight for a new apply.
public record SharedBuildEvidence(
    PlanReading.Accepted plan, ReceiptPlan matched, List<ForeignCell> foreignCells,
    Set<org.assemblyengine.sync.protocol.Position> claimed) {

  /// The caller holds the read locks. Prove every head and every transition before using the
  /// surviving owners in the selected dimension.
  public static SharedBuildEvidence read(
      OpenedWorld world, List<StoredReceipt> receipts, StoredReceipt receipt) throws IOException {
    var index = switch (IndexReader.shared(world, receipts)) {
      case Reading.Accepted<IndexView> accepted -> accepted.value();
      case Reading.Refused<IndexView> refused -> {
        var problem = refused.refusal();
        throw ClaimHistory.refusal(
            problem.file().orElse(IndexReader.directory(world)), problem.reason());
      }
    };
    HistoryInventory.verifyChecked(world, index, receipts, null);
    var history = ClaimHistory.verify(world, index, receipts, receipt.planId());
    var store = new ReceiptStore(world);
    var plan = readPlan(world, store, receipt, history);
    var matched = ReceiptPlan.match(store, receipt, plan)
        .orElseThrow(() -> ClaimHistory.refusal(receipt.id(), "Request differs from the plan."));
    var request = matched.request();
    return new SharedBuildEvidence(
        plan, matched, owners(world, request, history.current()),
        retained(receipt, request, history.current()));
  }

  /// Only the checked prefix before activation can use a plan without a claim companion.
  private static PlanReading.Accepted readPlan(
      OpenedWorld world, ReceiptStore store, StoredReceipt receipt, Verified history)
      throws IOException {
    var id = receipt.planId();
    if (receipt.claimEntry().orElseThrow().fingerprint().isEmpty()) {
      return switch (store.readPlan(id)) {
        case Reading.Accepted<PlanReading.Accepted> accepted -> accepted.value();
        case Reading.Refused<PlanReading.Accepted> refused ->
            throw ClaimHistory.refusal(id, refused.refusal().reason());
      };
    }
    var files = SharedCells.files(world, id, PlanReader.Location.PUBLISHED);
    var checked = SharedCells.historical(world, id, files);
    var commit = history.commits().stream().filter(c -> c.receipt().equals(receipt)).findFirst()
        .orElseThrow(() -> ClaimHistory.refusal(receipt.id(), "Missing applied changes."));
    var apply = (StoredReceipt.Kind.Apply) receipt.kind();
    var changes = ClaimPreflight.changes(checked, apply.stage().orElse(0));
    if (checked.plan().blocking()
        || !ClaimPreflight.resolve(changes, receipt.id()).equals(commit.claims().rows())) {
      throw ClaimHistory.refusal(receipt.id(), "Evidence differs from the checked stage.");
    }
    return checked.plan();
  }

  /// A later assembly can own a written cell or a confirmation. Report each position once, in
  /// coordinate order, even if several of its owners belong to the same assembly.
  private static List<ForeignCell> owners(
      OpenedWorld world, PlanReading.Request request, Map<Position, State> states) {
    var positions = new TreeSet<Position>();
    request.cells().units().forEach(unit ->
        unit.forEach(cell -> positions.add(Coordinates.fromSync(cell.at()))));
    request.cells().confirms().forEach(cell -> positions.add(Coordinates.fromSync(cell.at())));
    var foreign = new ArrayList<ForeignCell>();
    for (var at : positions) {
      var state = states.get(at);
      if (state == null) continue;
      var names = new TreeSet<String>();
      state.result().owner().ifPresent(owner -> names.add(assembly(owner.element())));
      state.result().coOwners().forEach(name -> names.add(assembly(name)));
      names.remove(world.assembly());
      if (!names.isEmpty()) foreign.add(new ForeignCell(at, List.copyOf(names)));
    }
    return List.copyOf(foreign);
  }

  private static String assembly(String element) {
    return element.substring(0, element.indexOf('.'));
  }

  /// Only a surviving contribution from this receipt can be set aside. A later owner alone
  /// proves neither retention nor a scoped claim.
  private static Set<org.assemblyengine.sync.protocol.Position> retained(
      StoredReceipt receipt, PlanReading.Request request, Map<Position, State> states) {
    var claimed = new java.util.LinkedHashSet<org.assemblyengine.sync.protocol.Position>();
    for (var unit : request.cells().units()) {
      for (var cell : unit) {
        var state = states.get(Coordinates.fromSync(cell.at()));
        var owner = request.cells().owners().get(cell.at());
        if (state == null || owner == null) continue;
        var current = state.result().owner();
        if (current.isEmpty() || !current.orElseThrow().role().scoped()
            || current.orElseThrow().role().equals(owner.role())) continue;
        boolean survives = state.claims().stream().anyMatch(claim ->
            claim.setter().owner().filter(owner::equals).isPresent()
                && claim.source().filter(receipt.id()::equals).isPresent());
        boolean later = state.claims().stream().anyMatch(claim ->
            claim.setter().owner().equals(current)
                && claim.source().orElseThrow().compareTo(receipt.id()) > 0);
        if (survives && later) claimed.add(cell.at());
      }
    }
    return claimed;
  }
}
