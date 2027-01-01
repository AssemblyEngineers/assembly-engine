package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;

/// Resolve only the changes proved by the committed prefix of this plan.
final class ClaimPreflight {
  private ClaimPreflight() {}

  /// A later read may depend on a change whose receipt introduced a source or refresh marker.
  static List<PlanRow> check(
      OpenedWorld acting, SharedCells.Checked checked, ClaimHistory.Verified history, int stage)
      throws IOException {
    var plan = checked.plan();
    var commits = history.commits();
    if (commits.size() != stage) {
      throw new Refusal(
          "AE4407 "
              + plan.planId()
              + " Expected exactly "
              + stage
              + " committed preceding stages.");
    }
    var selected = new ArrayList<PlanRow>();
    var changes = new TreeMap<Integer, List<PlanRow>>();
    var expected = new TreeMap<Position, State>();
    var seen = new TreeSet<Position>();
    for (var row : checked.rows()) {
      if (seen.add(row.at())) row.before().ifPresent(state -> expected.put(row.at(), state));
      if (row.stage() == stage) selected.add(row);
      if (row.stage() < stage && !row.before().equals(row.after())) {
        changes.computeIfAbsent(row.stage(), _ -> new ArrayList<>()).add(row);
      }
    }
    var store = new ReceiptStore(acting);
    for (int i = 0; i < stage; i++) {
      var commit = commits.get(i);
      var receipt = commit.receipt();
      var apply = (StoredReceipt.Kind.Apply) receipt.kind();
      if (apply.stage().orElse(-1) != i || ReceiptPlan.match(store, receipt, plan).isEmpty()) {
        throw new Refusal("AE4407 " + receipt.id() + " Does not match stage " + i + ".");
      }
      bind(changes.getOrDefault(i, List.of()), commit, expected);
    }
    check(selected, plan.releases().names(), history.current(), expected);
    return List.copyOf(selected);
  }

  /// Compare the entire changed set before using any of its rows to resolve a later read.
  static void bind(List<PlanRow> changes, ClaimHistory.Commit commit, Map<Position, State> expected)
      throws Refusal {
    var id = commit.receipt().id();
    var rows = resolve(changes, id);
    if (!rows.equals(commit.claims().rows())) {
      throw new Refusal("AE4407 " + id + " Claim changes differ from the checked stage.");
    }
    for (var row : rows) {
      if (row.after().isPresent()) expected.put(row.at(), row.after().orElseThrow());
      else expected.remove(row.at());
    }
  }

  /// The same resolution supplies the proposed receipt and checks a committed stage.
  static List<HistoryRow> resolve(List<PlanRow> changes, String id) {
    return changes.stream()
        .map(row ->
            new HistoryRow(
                row.at(), row.before(), row.after().map(state -> resolve(row, state, id))))
        .toList();
  }

  /// Keep surviving sources and refresh markers. Only a newly closed gap takes this receipt.
  private static State resolve(PlanRow row, State state, String id) {
    var claims =
        state.claims().stream()
            .map(claim ->
                claim.source().isPresent()
                    ? claim
                    : new Contribution(
                        claim.setter(),
                        claim.unit(),
                        claim.supports(),
                        Optional.of(id),
                        claim.place(),
                        claim.conditions()))
            .toList();
    var refresh =
        row.before().flatMap(State::legacy).isPresent() ? Optional.of(id) : state.refresh();
    return new State(state.original(), claims, state.result(), state.legacy(), refresh);
  }

  /// Check every selected lookup, including empty positions, and the whole release by name.
  static void check(
      List<PlanRow> rows,
      List<String> releases,
      Map<Position, State> current,
      Map<Position, State> expected)
      throws Refusal {
    var footprint = new TreeSet<Position>();
    for (var row : rows) {
      checkState(row.at(), expected, current);
      footprint.add(row.at());
    }
    var released = Set.copyOf(releases);
    if (!released.isEmpty()) {
      for (var entry : expected.entrySet()) {
        if (releasedName(entry.getValue(), released).isPresent()) {
          checkState(entry.getKey(), expected, current);
        }
      }
    }
    for (var entry : current.entrySet()) {
      var at = entry.getKey();
      if (footprint.contains(at)) continue;
      var state = entry.getValue();
      if (state.equals(expected.get(at))) continue;
      var extra = releasedName(state, released);
      if (extra.isPresent()) throw changed(at, "Release of " + extra.orElseThrow() + " changed");
      // A new dependent can reach a checked support from outside the recorded footprint.
      for (var claim : state.claims()) {
        if (expected.containsKey(at) && expected.get(at).claims().contains(claim)) continue;
        for (var support : claim.supports()) {
          if (footprint.contains(support)) {
            throw changed(at, "New dependent " + claim.setter().name() + " uses " + support);
          }
        }
      }
    }
  }

  /// A missing entry on either side represents an empty lookup.
  private static void checkState(
      Position at, Map<Position, State> expected, Map<Position, State> current) throws Refusal {
    if (!Objects.equals(expected.get(at), current.get(at))) {
      throw changed(at, "Claim evidence changed");
    }
  }

  /// Earlier states have no contribution list. A surviving unit can link an otherwise empty lookup
  /// to an earlier dependent through the request's recorded supports.
  static void checkEarlier(List<PlanRow> rows, EarlierClaims earlier) throws Refusal {
    var linked = new TreeSet<Position>();
    for (var row : rows) earlier.extend(row.at(), linked);
    for (var row : rows) linked.remove(row.at());
    if (!linked.isEmpty()) throw changed(linked.first(), "Earlier dependency changed");
  }

  /// Include hidden clears and earlier co-owners even when the primary owner is foreign.
  private static Optional<String> releasedName(State state, Set<String> released) {
    var result = state.result();
    if (result.owner().filter(owner -> released.contains(owner.element())).isPresent()) {
      return result.owner().map(owner -> owner.element());
    }
    for (var name : result.coOwners()) if (released.contains(name)) return Optional.of(name);
    return state.claims().stream()
        .map(claim -> claim.setter().name())
        .filter(released::contains)
        .findFirst();
  }

  private static Refusal changed(Position at, String reason) {
    return new Refusal("AE4406 " + reason + " at " + at + ". Plan again.");
  }
}
