package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.ClaimHistory.refusal;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Transition;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.receipt.WaterWrites;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Replay the recorded transitions rather than trusting a last receipt ID. A hidden update can
/// change the state without changing either the numerical ownership record or the block.
final class ClaimReplay {
  private final String directory;
  private final ClaimOwnership ownership;
  private final IndexView index;
  private final Map<String, Role> roles;
  private int nextAcceptance;
  private boolean sharedAcceptance;
  private final int earlierLimit;
  private final Predicate<String> selected;
  private final Map<String, Map<Position, State>> current = new TreeMap<>();
  private final Map<String, Map<Position, Long>> retiredAt = new TreeMap<>();
  private final Map<String, Change> reversible = new TreeMap<>();
  private final TreeSet<String> targets = new TreeSet<>();

  /// Retain the exact transition for applies named by a successful or failed inverse.
  private record Change(String assembly, String dimension, ClaimFiles.Receipt claims) {}

  /// Acceptance numbers and the activation boundary always refer to the original sequence.
  record Scope(int earlierLimit, Predicate<String> ids, Predicate<String> paths) {}

  /// Start from the independently checked earlier boundary, never from the final companion.
  ClaimReplay(
      OpenedWorld world,
      IndexView index,
      ReceiptStore store,
      Map<String, Role> roles,
      List<StoredReceipt> earlier,
      List<StoredReceipt> shared)
      throws IOException {
    this(
        world,
        index,
        store,
        roles,
        earlier,
        shared,
        new Scope(earlier.size(), _ -> true, _ -> true));
  }

  /// Keep the original receipt numbers and acceptance pointers across gaps in the selected history.
  ClaimReplay(
      OpenedWorld world,
      IndexView index,
      ReceiptStore store,
      Map<String, Role> roles,
      List<StoredReceipt> earlier,
      List<StoredReceipt> shared,
      Scope scope)
      throws IOException {
    directory = IndexReader.directory(world) + "/";
    this.index = index;
    this.roles = roles;
    earlierLimit = scope.earlierLimit();
    selected = scope.ids();
    ownership = new ClaimOwnership(index, roles, directory, world.assembly(), scope.paths());
    ownership.seed(store, earlier, earlierLimit, current);
    for (var receipt : shared) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback) {
        targets.add(rollback.rollsBack());
        if (receipt.indexAfter().isPresent()) ownership.expectInverse(rollback);
      }
    }
  }

  /// Each acceptance follows its indexed receipt and precedes the next receipt, even when several
  /// acceptances keep the same receipt pointer.
  private void acceptNext() throws Refusal {
    var acceptance = index.acceptances().get(nextAcceptance);
    var path = directory + IndexAcceptance.path(++nextAcceptance);
    if (acceptance.claims().isEmpty()) {
      if (Long.parseLong(acceptance.receipt().substring(2)) > earlierLimit || sharedAcceptance) {
        throw refusal(path, "missing shared acceptance evidence");
      }
      return;
    }
    sharedAcceptance = true;
    if (!selected.test(IndexAcceptance.id(nextAcceptance))) return;
    try {
      retire(path, acceptance);
    } catch (Abort | IllegalArgumentException e) {
      throw refusal(path, String.valueOf(e.getMessage()));
    }
  }

  /// A failed proposal consumes no index pointer. It can precede or follow an acceptance at that
  /// pointer. Its checked before states determine how far to advance without changing the chain.
  private void before(StoredReceipt receipt, Map<Position, State> cells, List<HistoryRow> rows)
      throws Refusal {
    while (nextAcceptance < index.acceptances().size()) {
      var next = index.acceptances().get(nextAcceptance);
      if (Long.parseLong(next.receipt().substring(2)) >= receipt.number()) return;
      if (receipt.indexAfter().isEmpty()
          && rows.stream()
              .allMatch(row -> row.before().equals(Optional.ofNullable(cells.get(row.at())))))
        return;
      acceptNext();
    }
  }

  /// Pair the position-ordered history with the chunk-ordered numerical records.
  private void retire(String path, IndexAcceptance acceptance) throws Refusal {
    var rows = new TreeMap<Position, HistoryRow>();
    for (var row : ClaimFiles.readAcceptance(roles, acceptance.claims().orElseThrow(), path))
      rows.put(row.at(), row);
    var dimension = acceptance.dimension();
    var cells = current.computeIfAbsent(dimension, _ -> new TreeMap<>());
    String previous = "";
    Position last = null;
    for (var entry : acceptance.records()) {
      var at = Coordinates.fromSync(entry.at());
      var chunk = Chunk.of(dimension, entry.at()).path();
      var row = rows.remove(at);
      var state = cells.get(at);
      if (row == null
          || state == null
          || state.result().owner().isEmpty()
          || CodePointOrder.INSTANCE.compare(previous, chunk) > 0
          || (chunk.equals(previous) && last != null && last.compareTo(at) >= 0)) {
        throw refusal(path, "missing or misplaced acceptance at " + at);
      }
      previous = chunk;
      last = at;
      checkRetirement(path, entry, row, state);
      ownership.accept(path, dimension, SharedDrift.numerical(index, entry), state);
      retiredAt
          .computeIfAbsent(dimension, _ -> new TreeMap<>())
          .put(at, Long.parseLong(acceptance.receipt().substring(2)));
      if (row.after().isPresent()) cells.put(at, row.after().orElseThrow());
      else cells.remove(at);
    }
    if (!rows.isEmpty()) throw refusal(path, "unexpected acceptance rows");
  }

  /// Reconstruct the only permitted transition from the complete preceding state.
  private static void checkRetirement(
      String path, IndexAcceptance.Accepted entry, HistoryRow row, State state) throws Refusal {
    if (SharedDrift.shared(SharedDrift.contributors(state))
        || !entry.expected().equals(state.result().content())
        || entry.expected().equals(entry.found())
        || !row.equals(SharedDrift.retirement(row.at(), state, entry))) {
      throw refusal(path, "invalid retirement at " + row.at());
    }
  }

  /// Failed receipts must have valid proposed evidence but cannot advance the chain.
  void accept(
      String path,
      StoredReceipt receipt,
      String dimension,
      ClaimFiles.Receipt claims,
      Map<Position, Cell> writes)
      throws Refusal {
    String assembly = receipt.claimEntry().orElseThrow().assembly();
    var change = new Change(assembly, dimension, claims);
    boolean inverse = receipt.kind() instanceof StoredReceipt.Kind.Rollback;
    if (!inverse && claims.rows().isEmpty()) throw refusal(path, "missing changed rows");
    var cells = current.computeIfAbsent(dimension, _ -> new TreeMap<>());
    before(receipt, cells, claims.rows());
    if (!inverse) {
      SharedOwnership.checkChunks(dimension, receipt, claims.rows(), writes.keySet(), cells);
    }
    if (!receipt.indexOnly()) checkWater(path, receipt, claims.rows(), writes);
    if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback) {
      checkInverse(path, rollback, change);
    } else if (targets.contains(receipt.id())) {
      reversible.put(receipt.id(), change);
    }
    for (var row : claims.rows()) {
      if (!row.before().equals(Optional.ofNullable(cells.get(row.at())))) {
        throw refusal(path, "applied changes disagree at " + row.at());
      }
      if (!inverse) checkApply(path, receipt.id(), assembly, row);
    }
    checkWrites(path, claims.rows(), writes, inverse ? Direction.INVERSE : Direction.APPLY);
    if (receipt.indexAfter().isEmpty()) return;
    for (var row : claims.rows()) {
      ownership.advance(dimension, receipt, row);
      if (row.after().isPresent()) cells.put(row.at(), row.after().orElseThrow());
      else cells.remove(row.at());
    }
  }

  /// The ordinal is in transaction order. The permission belongs to the resulting owner.
  private static void checkWater(
      String path, StoredReceipt receipt, List<HistoryRow> rows, Map<Position, Cell> writes)
      throws Refusal {
    var allowed = new TreeSet<Position>();
    for (var row : rows) {
      if (row.after()
          .flatMap(state -> state.result().owner())
          .filter(owner -> owner.role().runningWater())
          .isPresent()) allowed.add(row.at());
    }
    var expected =
        WaterWrites.of(
            List.of(List.copyOf(writes.values())),
            at -> allowed.contains(Coordinates.fromSync(at)));
    if (!expected.equals(receipt.sentRequest().runningWater())) {
      throw refusal(path, "running water permissions differ from the recorded owners");
    }
  }

  /// An inverse restores the original sources and declarations, including hidden contributors.
  private void checkInverse(String path, StoredReceipt.Kind.Rollback rollback, Change inverse)
      throws Refusal {
    var target = reversible.get(rollback.rollsBack());
    if (target == null
        || !target.dimension().equals(inverse.dimension())
        || !target.assembly().equals(inverse.assembly())) {
      throw refusal(path, "missing matching apply " + rollback.rollsBack());
    }
    if (!target.claims().inverse(SharedRollback.skipped(rollback)).equals(inverse.claims())) {
      throw refusal(path, "changes differ from the inverse of " + rollback.rollsBack());
    }
    // An acceptance can leave an empty refresh identical to the result of an older release.
    // Equality alone cannot authorize the restoration of that release's predecessor.
    var boundaries = retiredAt.getOrDefault(inverse.dimension(), Map.of());
    long number = Long.parseLong(rollback.rollsBack().substring(2));
    for (var row : target.claims().rows()) {
      if (boundaries.getOrDefault(row.at(), 0L) >= number)
        throw refusal(path, "inverse crosses an acceptance at " + row.at());
    }
  }

  /// Only the acting assembly may replace claims. A surviving contribution retains its original
  /// receipt, even when its visibility changes or another contributor is removed.
  private static void checkApply(String path, String id, String assembly, HistoryRow row)
      throws Refusal {
    var before = row.before().map(State::claims).orElse(List.of());
    var after = row.after().map(State::claims).orElse(List.of());
    String prefix = assembly + ".";
    for (var claim : before) {
      if (!after.contains(claim) && !claim.setter().name().startsWith(prefix)) {
        throw refusal(path, "removed another assembly's element at " + row.at());
      }
    }
    for (var claim : after) {
      if (!before.contains(claim) && before.stream().anyMatch(old -> old.sameContribution(claim))) {
        throw refusal(path, "changed the source of an unchanged recorded element at " + row.at());
      }
      if (!before.contains(claim)
          && (!claim.setter().name().startsWith(prefix)
              || !claim.source().equals(Optional.of(id)))) {
        throw refusal(path, "could not verify the recorded element at " + row.at());
      }
    }
    var refresh = row.before().flatMap(State::refresh);
    if (row.before().flatMap(State::legacy).isPresent()) {
      var owner = row.before().orElseThrow().result().owner().orElseThrow();
      if (!owner.element().startsWith(prefix))
        throw refusal(path, "another assembly was applied again at " + row.at());
      refresh = Optional.of(id);
    }
    if (!refresh.equals(row.after().flatMap(State::refresh))
        || row.after().flatMap(State::legacy).isPresent()) {
      throw refusal(path, "invalid limit on undo at " + row.at());
    }
  }

  /// Check the full request before publishing a proposal or advancing the chain.
  static void checkProposal(
      String path, StoredReceipt receipt, List<HistoryRow> rows, Map<Position, Cell> writes)
      throws Refusal {
    boolean inverse = receipt.kind() instanceof StoredReceipt.Kind.Rollback;
    if (!inverse && rows.isEmpty()) throw refusal(path, "missing changed rows");
    if (!receipt.indexOnly()) checkWater(path, receipt, rows, writes);
    if (!inverse) {
      for (var row : rows)
        checkApply(path, receipt.id(), receipt.claimEntry().orElseThrow().assembly(), row);
    }
    checkWrites(path, rows, writes, inverse ? Direction.INVERSE : Direction.APPLY);
  }

  static void checkWrites(String path, List<? extends Transition> rows, Map<Position, Cell> writes)
      throws Refusal {
    checkWrites(path, rows, writes, Direction.APPLY);
  }

  /// CrossReceiptRules also checks the original water permission and the named request.
  private enum Direction {
    APPLY,
    INVERSE
  }

  /// Compare every changed row to the corresponding transaction cell, if any.
  private static void checkWrites(
      String path, List<? extends Transition> rows, Map<Position, Cell> writes, Direction direction)
      throws Refusal {
    for (var row : rows) checkWrite(path, row, writes.remove(row.at()), direction);
    if (!writes.isEmpty())
      throw refusal(path, "missing row for request cell " + writes.keySet().iterator().next());
  }

  /// A missing state means the saved original. An ownership-only change must leave the visible
  /// content unchanged, including on the first claim and on release of the last claim.
  private static void checkWrite(
      String path, Transition row, @Nullable Cell write, Direction direction) throws Refusal {
    var original = row.before().or(() -> row.after()).orElseThrow().original();
    if (row.after().isPresent() && !original.equals(row.after().orElseThrow().original())) {
      throw refusal(path, "changed original at " + row.at());
    }
    var before = row.before().map(state -> state.result().content()).orElse(original);
    var after = row.after().map(state -> state.result().content()).orElse(original);
    if (write == null
        ? !sameBlock(before, after)
        : !matches(row, write, direction, before, after)) {
      throw refusal(path, "request disagrees with the recorded blocks at " + row.at());
    }
  }

  /// A change of ownership alone can retain a cell that the game has already updated.
  private static boolean sameBlock(Content first, Content second) {
    return first.equals(second)
        || ContentEquality.gameChange(first, second) != ContentEquality.GameChange.NONE;
  }

  /// First claims bind the original exactly. An existing claim keeps its saved original even when
  /// its visible content has changed. The inverse is also checked against its named apply.
  private static boolean matches(
      Transition row, Cell write, Direction direction, Content before, Content after) {
    // An older plan may still carry a write whose freshly observed preimage already equals
    // its target. Only the exact pair can accompany the change in ownership.
    if (direction == Direction.APPLY && before.equals(after)) {
      return ContentEquality.canChange(before)
          && !row.before().equals(row.after())
          && before.equals(write.expect())
          && after.equals(write.write());
    }
    if (direction == Direction.APPLY) {
      return (row.before().isEmpty()
              ? before.equals(write.expect())
              : sameBlock(before, write.expect()))
          && after.equals(write.write());
    }
    return (sameBlock(before, write.expect())
            || ContentEquality.admitsWater(write.expect(), before))
        && (row.after().isEmpty() ? after.equals(write.write()) : sameBlock(after, write.write()));
  }

  /// Compare both directions so deleting the only hidden claim or the last refresh marker fails.
  void check(Map<String, Map<Position, State>> stored) throws Refusal {
    while (nextAcceptance < index.acceptances().size()) acceptNext();
    for (var dimension : current.entrySet()) {
      for (var cell : dimension.getValue().entrySet()) {
        var actual = stored.getOrDefault(dimension.getKey(), Map.of()).get(cell.getKey());
        if (!cell.getValue().equals(actual)) throw mismatch(dimension.getKey(), cell.getKey());
      }
    }
    for (var dimension : stored.entrySet()) {
      for (var cell : dimension.getValue().entrySet()) {
        if (!current.getOrDefault(dimension.getKey(), Map.of()).containsKey(cell.getKey())) {
          throw mismatch(dimension.getKey(), cell.getKey());
        }
      }
    }
    ownership.check(stored);
  }

  private Refusal mismatch(String dimension, Position at) {
    var chunk = Chunk.of(dimension, Coordinates.toSync(at));
    return refusal(directory + chunk.claimsPath(), "differs from surviving history at " + at);
  }
}
