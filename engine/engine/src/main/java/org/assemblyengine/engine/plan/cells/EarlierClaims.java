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
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// Earlier receipts record external supports for a whole request, without assigning them to a
/// particular setter. Keep those positions separate from claims, including for legacy gaps.
final class EarlierClaims {
  private final Map<Position, List<Set<Position>>> links = new TreeMap<>();

  /// Resolve a carried share to the receipt that established its content. A later release can
  /// advance the record without repeating the original transaction or its support evidence.
  static EarlierClaims checked(
      OpenedWorld acting, IndexView index, List<StoredReceipt> receipts, List<IndexRecord> live)
      throws IOException {
    var result = new EarlierClaims();
    if (live.isEmpty()) return result;
    var numbered = new TreeMap<Long, StoredReceipt>();
    for (var receipt : receipts) numbered.put(receipt.number(), receipt);
    for (var record : live) {
      if (!numbered.containsKey(record.since())) {
        throw new ClaimDesign.Refusal("AE4407 Missing receipt for " + record.position() + ".");
      }
    }
    var store = new ReceiptStore(acting);
    var history = new OwnershipHistory(store, index, numbered, acting.dimension());
    var expected = history.expected(live);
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

  /// Keep complete atomic units, including unowned members. A support may be reached in either
  /// direction, so every live position of the receipt must be reachable from its supports.
  private void add(ReceiptStore store, StoredReceipt receipt, Set<Position> live, String dimension)
      throws IOException {
    var supports = new TreeSet<Position>();
    store.supports(receipt, at -> supports.add(Coordinates.fromSync(at)));
    if (!supports.isEmpty()) {
      supports.addAll(live);
      link(supports);
    }
    if (receipt.indexOnly()) return;
    var request = store.request(receipt);
    if (!dimension.equals(request.dimension())) {
      throw new ClaimDesign.Refusal("AE4407 Wrong dimension in " + receipt.id() + ".");
    }
    for (var unit : request.units()) {
      var positions = new TreeSet<Position>();
      for (var cell : unit) positions.add(Coordinates.fromSync(cell.at()));
      if (!java.util.Collections.disjoint(positions, live)) link(positions);
    }
  }

  /// Share each group across its positions without copying it for every member.
  private void link(Set<Position> group) {
    for (var at : group) links.computeIfAbsent(at, _ -> new ArrayList<>()).add(group);
  }

  /// Include earlier dependencies without reconstructing hidden claims from the current design.
  void extend(Position at, Set<Position> next) {
    for (var group : links.getOrDefault(at, List.of())) {
      next.addAll(group);
      // A large request may share one support list across many live positions.
      group.clear();
    }
  }
}
