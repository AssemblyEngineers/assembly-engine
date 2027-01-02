package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.language.AssemblyCommands;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.receipt.StoredReceipt.ConfirmChunk;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.Coordinates;

/// Resolve only the changes proved by the committed prefix of this plan.
final class ClaimPreflight {
  private static final String STALE_PLAN = "AE4406";

  private ClaimPreflight() {}

  /// Omit unchanged reads and changes assigned to other requests.
  static List<PlanRow> changes(SharedCells.Checked checked, int stage) {
    return checked.rows().stream()
        .filter(row -> row.stage() == stage && !row.before().equals(row.after()))
        .toList();
  }

  /// Round-trip the exact role subset and resolved rows before the receipt becomes durable.
  static byte[] evidence(
      OpenedWorld world, SharedCells.Checked checked, List<PlanRow> changes, String id) {
    var identity = new ClaimFiles.Identity(world.world(), world.dimension(), world.features());
    var roles = checked.plan().declared().roles();
    var rows = resolve(changes, id);
    var bytes = ClaimFiles.writeReceipt(identity, world.assembly(), roles, rows);
    if (!rows.equals(ClaimFiles.readReceipt(identity, world.assembly(), roles, bytes))) {
      throw new IllegalArgumentException("Recorded changes differ from the checked stage.");
    }
    return bytes;
  }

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
      if (!row.before().equals(row.after())) {
        changes.computeIfAbsent(row.stage(), _ -> new ArrayList<>()).add(row);
      }
    }
    var store = new ReceiptStore(acting);
    for (var proposal : history.proposals()) {
      match(store, checked, proposal, expected, changes);
    }
    for (int i = 0; i < stage; i++) {
      var commit = commits.get(i);
      var receipt = commit.receipt();
      var apply = (StoredReceipt.Kind.Apply) receipt.kind();
      if (apply.stage().orElse(-1) != i) {
        throw new Refusal("AE4407 " + receipt.id() + " Does not match stage " + i + ".");
      }
      bind(changes.getOrDefault(i, List.of()), commit, expected);
    }
    check(acting, selected, plan.releases().names(), history.current(), expected);
    return List.copyOf(selected);
  }

  /// A failed request still names a precise stage. Its evidence must match without advancing it.
  private static void match(
      ReceiptStore store,
      SharedCells.Checked checked,
      ClaimHistory.Commit proposal,
      Map<Position, State> before,
      Map<Integer, List<PlanRow>> changes)
      throws IOException {
    var receipt = proposal.receipt();
    var plan = checked.plan();
    var apply = (StoredReceipt.Kind.Apply) receipt.kind();
    var matched = ReceiptPlan.match(store, receipt, plan);
    if (matched.isEmpty() || plan.blocking()) {
      throw new Refusal("AE4407 " + receipt.id() + " Request differs from the checked plan.");
    }
    var request = matched.orElseThrow().request();
    var supports = new LinkedHashSet<org.assemblyengine.sync.protocol.Position>();
    store.supports(receipt, supports::add);
    if (!supports.containsAll(request.supports())
        || !apply
            .releaseChunks()
            .equals(releases(request.dimension(), request.releases().names(), before))
        || !plan.declared().roles().entrySet().containsAll(proposal.claims().roles().entrySet())
        || !matches(changes.getOrDefault(apply.stage().orElse(0), List.of()), proposal)) {
      throw new Refusal("AE4407 " + receipt.id() + " Evidence differs from the checked stage.");
    }
  }

  /// The plan covers the entire release footprint, including owners and shares outside the writes.
  private static List<ConfirmChunk> releases(
      String dimension, List<String> names, Map<Position, State> before) {
    if (names.isEmpty()) return List.of();
    var released = Set.copyOf(names);
    var chunks =
        new TreeSet<>(
            Comparator.comparingLong(ConfirmChunk::cx).thenComparingLong(ConfirmChunk::cz));
    before.forEach((at, state) -> {
      var result = state.result();
      if (result.owner().filter(owner -> released.contains(owner.element())).isPresent()
          || result.coOwners().stream().anyMatch(released::contains)) {
        var chunk = Chunk.of(dimension, Coordinates.toSync(at));
        chunks.add(new ConfirmChunk(chunk.cx(), chunk.cz()));
      }
    });
    return List.copyOf(chunks);
  }

  /// Compare the entire changed set before using any of its rows to resolve a later read.
  static void bind(List<PlanRow> changes, ClaimHistory.Commit commit, Map<Position, State> expected)
      throws Refusal {
    var id = commit.receipt().id();
    if (!matches(changes, commit)) {
      throw new Refusal("AE4407 " + id + " Recorded changes differ from the checked stage.");
    }
    for (var row : commit.claims().rows()) {
      if (row.after().isPresent()) expected.put(row.at(), row.after().orElseThrow());
      else expected.remove(row.at());
    }
  }

  /// The same resolution supplies the proposed receipt and checks a committed stage.
  static List<HistoryRow> resolve(List<PlanRow> changes, String id) {
    return resolve(changes, id, Map.of());
  }

  /// A first claim that writes a cell saves the observed preimage for its eventual release.
  static List<PlanRow> withObservedOriginals(List<PlanRow> changes, Map<Position, Cell> writes) {
    var result = new ArrayList<PlanRow>(changes.size());
    for (var row : changes) {
      var write = writes.get(row.at());
      if (row.before().isEmpty() && write != null && row.after().isPresent()) {
        var state = row.after().orElseThrow();
        if (ContentEquality.gameChange(write.expect(), state.original())
            != ContentEquality.GameChange.NONE) {
          var after =
              new State(
                  write.expect(), state.claims(), state.result(), state.legacy(), state.refresh());
          row =
              new PlanRow(
                  row.at(),
                  row.stage(),
                  row.design(),
                  row.intended(),
                  row.yields(),
                  row.before(),
                  Optional.of(after));
        }
      }
      result.add(row);
    }
    return List.copyOf(result);
  }

  /// Replay already proved that a first claim's original equals the request's preimage. Only those
  /// preimages may replace the plan's originals, and only for the two game changes.
  static boolean matches(List<PlanRow> changes, ClaimHistory.Commit commit) {
    var originals = new TreeMap<Position, Content>();
    var rows = commit.claims().rows();
    if (rows.size() != changes.size()) return false;
    for (int i = 0; i < rows.size(); i++) {
      var planned = changes.get(i);
      var recorded = rows.get(i);
      if (!commit.writes().contains(planned.at())
          || planned.before().isPresent()
          || planned.after().isEmpty()
          || recorded.after().isEmpty()) {
        continue;
      }
      var original = planned.after().orElseThrow().original();
      var observed = recorded.after().orElseThrow().original();
      if (ContentEquality.gameChange(observed, original) != ContentEquality.GameChange.NONE) {
        originals.put(planned.at(), observed);
      }
    }
    return resolve(changes, commit.receipt().id(), originals).equals(rows);
  }

  /// Resolve the recorded original alongside the sources and refresh markers for this receipt.
  static List<HistoryRow> resolve(
      List<PlanRow> changes, String id, Map<Position, Content> originals) {
    return changes.stream()
        .map(row ->
            new HistoryRow(
                row.at(),
                row.before(),
                row.after().map(state -> resolve(row, state, id, originals))))
        .toList();
  }

  /// Keep surviving sources and refresh markers. Only a newly closed gap takes this receipt.
  private static State resolve(
      PlanRow row, State state, String id, Map<Position, Content> originals) {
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
    var original = originals.getOrDefault(row.at(), state.original());
    return new State(original, claims, state.result(), state.legacy(), refresh);
  }

  /// Check every selected lookup, including empty positions, and the whole release by name.
  static void check(
      OpenedWorld acting,
      List<PlanRow> rows,
      List<String> releases,
      Map<Position, State> current,
      Map<Position, State> expected)
      throws Refusal {
    var footprint = new TreeSet<Position>();
    for (var row : rows) {
      checkState(acting, row.at(), expected, current);
      footprint.add(row.at());
    }
    var released = Set.copyOf(releases);
    if (!released.isEmpty()) {
      for (var entry : expected.entrySet()) {
        if (releasedName(entry.getValue(), released).isPresent()) {
          checkState(acting, entry.getKey(), expected, current);
        }
      }
    }
    for (var entry : current.entrySet()) {
      var at = entry.getKey();
      if (footprint.contains(at)) continue;
      var state = entry.getValue();
      if (state.equals(expected.get(at))) continue;
      var extra = releasedName(state, released);
      if (extra.isPresent())
        throw changed(acting, at, "Release of " + extra.orElseThrow() + " changed");
      // A new dependent can reach a checked support from outside the recorded footprint.
      for (var claim : state.claims()) {
        if (expected.containsKey(at) && expected.get(at).claims().contains(claim)) continue;
        for (var support : claim.supports()) {
          if (footprint.contains(support)) {
            throw changed(
                acting, at, "New dependent " + claim.setter().name() + " uses " + support);
          }
        }
      }
    }
  }

  /// A missing entry on either side represents an empty lookup.
  private static void checkState(
      OpenedWorld acting, Position at, Map<Position, State> expected, Map<Position, State> current)
      throws Refusal {
    if (!Objects.equals(expected.get(at), current.get(at))) {
      throw changed(acting, at, "The recorded elements changed");
    }
  }

  /// Earlier states have no contribution list. A surviving unit can link an otherwise empty lookup
  /// to an earlier dependent through the request's recorded supports.
  static void checkEarlier(OpenedWorld acting, List<PlanRow> rows, EarlierClaims earlier)
      throws Refusal {
    var linked = new TreeSet<Position>();
    for (var row : rows) earlier.extend(row.at(), linked);
    for (var row : rows) linked.remove(row.at());
    if (!linked.isEmpty()) throw changed(acting, linked.first(), "Earlier dependency changed");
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

  private static Refusal changed(OpenedWorld acting, Position at, String reason) {
    return changed(acting, at.toString(), reason);
  }

  /// A rule change and a later apply can both invalidate a cell without changing its visible block.
  static Refusal changed(OpenedWorld acting, String at, String reason) {
    return new Refusal(
        STALE_PLAN
            + " The blocks at "
            + acting.dimension()
            + " "
            + at
            + " changed since the plan. "
            + reason
            + ". Make a new plan with "
            + AssemblyCommands.plan(acting.assembly())
            + ".");
  }
}
