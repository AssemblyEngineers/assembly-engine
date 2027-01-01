package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.ownership.OwnershipHistory;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.core.DirectSupport;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;

/// Earlier receipts record external supports for a whole request, without assigning them to a
/// particular setter. Keep those positions separate from claims, including for legacy gaps.
final class EarlierClaims {
  private final Map<Position, List<Set<Position>>> links = new TreeMap<>();
  private final Map<Position, Set<Position>> required = new TreeMap<>();

  /// Resolve a carried share to the receipt that established its content. A later release can
  /// advance the record without repeating the original transaction or its support evidence.
  static EarlierClaims checked(
      OpenedWorld acting,
      IndexView index,
      List<StoredReceipt> receipts,
      List<IndexRecord> live,
      Map<Position, State> states)
      throws IOException {
    var result = new EarlierClaims();
    var incomplete =
        live.stream()
            .filter(record -> {
              var state = states.get(Coordinates.fromSync(record.position()));
              return state != null && state.legacy().isPresent();
            })
            .toList();
    if (incomplete.isEmpty()) return result;
    var numbered = new TreeMap<Long, StoredReceipt>();
    for (var receipt : receipts) numbered.put(receipt.number(), receipt);
    for (var record : incomplete) {
      if (!numbered.containsKey(record.since())) {
        throw new ClaimDesign.Refusal("AE4407 Missing receipt for " + record.position() + ".");
      }
    }
    var store = new ReceiptStore(acting);
    var history = new OwnershipHistory(store, index, numbered, acting.dimension());
    var expected = history.expected(incomplete);
    if (expected instanceof Outcome.Refused<?> refused) {
      throw new ClaimDesign.Refusal("AE4407 " + refused.findings().getFirst().message());
    }
    var sources = new TreeMap<Long, Set<Position>>();
    var proven = ((Outcome.Done<Map<IndexRecord, OwnershipHistory.Expected>>) expected).value();
    proven.forEach((record, evidence) ->
        sources
            .computeIfAbsent(evidence.source().number(), _ -> new TreeSet<>())
            .add(Coordinates.fromSync(record.position())));
    for (var source : sources.entrySet()) {
      result.add(
          store,
          OwnershipHistory.receipt(numbered, source.getKey()),
          source.getValue(),
          acting.dimension());
    }
    return result;
  }

  /// Keep complete surviving units, including unowned members. Confirmations have no write unit.
  private void add(ReceiptStore store, StoredReceipt receipt, Set<Position> live, String dimension)
      throws IOException {
    var supports = new TreeSet<Position>();
    store.supports(receipt, at -> supports.add(Coordinates.fromSync(at)));
    if (receipt.indexOnly()) {
      for (var at : live) link(Set.of(at), supports, live);
      return;
    }
    var request = store.request(receipt);
    if (!dimension.equals(request.dimension())) {
      throw new ClaimDesign.Refusal("AE4407 Wrong dimension in " + receipt.id() + ".");
    }
    var confirmed = new TreeSet<>(live);
    for (var unit : request.units()) {
      var positions = new TreeSet<Position>();
      for (var cell : unit) positions.add(Coordinates.fromSync(cell.at()));
      if (confirmed.removeAll(positions)) link(positions, supports, live);
    }
    for (var at : confirmed) link(Set.of(at), supports, live);
  }

  /// A receipt-wide support list can include retired dependents. Only a support within the direct
  /// reach of a surviving unit can still be a dependency of that unit.
  private void link(Set<Position> unit, Set<Position> supports, Set<Position> live) {
    var group = new TreeSet<>(unit);
    for (var member : unit) {
      for (var direction : Registry.Direction.values()) {
        var at = member;
        for (int distance = 0; distance < DirectSupport.REACH; distance++) {
          at = CellPrediction.step(at, direction);
          if (supports.contains(at)) {
            group.add(at);
            for (var position : unit) {
              if (live.contains(position))
                required.computeIfAbsent(position, _ -> new TreeSet<>()).add(at);
            }
          }
        }
      }
    }
    link(group);
  }

  /// Preserve the possible supports separately from the consumed traversal groups.
  Set<Position> supports(Position at) {
    return required.getOrDefault(at, Set.of());
  }

  /// Share each group across its positions without copying it for every member.
  private void link(Set<Position> group) {
    for (var at : group) links.computeIfAbsent(at, _ -> new ArrayList<>()).add(group);
  }

  /// Include earlier dependencies without reconstructing hidden claims from the current design.
  void extend(Position at, Set<Position> next) {
    for (var group : links.getOrDefault(at, List.of())) {
      next.addAll(group);
      // Each group needs to be visited only once, even when several members are reached.
      group.clear();
    }
  }
}
