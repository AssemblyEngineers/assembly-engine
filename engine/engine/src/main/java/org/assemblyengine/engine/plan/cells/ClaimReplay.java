package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.ClaimHistory.refusal;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Transition;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.receipt.WaterWrites;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Replay the recorded transitions rather than trusting a last receipt ID. A hidden update can
/// change the state without changing either the numerical ownership record or the block.
final class ClaimReplay {
  private final String directory;
  private final ClaimOwnership ownership;
  private final Map<String, Map<Position, State>> current = new TreeMap<>();
  private final Map<String, Change> reversible = new TreeMap<>();
  private final TreeSet<String> targets = new TreeSet<>();

  /// Retain the exact transition for applies named by a successful or failed inverse.
  private record Change(String assembly, String dimension, ClaimFiles.Receipt claims) {}

  /// Start from the independently checked earlier boundary, never from the final companion.
  ClaimReplay(
      OpenedWorld world,
      IndexView index,
      ReceiptStore store,
      Map<String, Role> roles,
      List<StoredReceipt> earlier,
      List<StoredReceipt> shared)
      throws IOException {
    directory = IndexReader.directory(world) + "/";
    ownership = new ClaimOwnership(index, roles, directory);
    ownership.seed(store, earlier, current);
    for (var receipt : shared) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback)
        targets.add(rollback.rollsBack());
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
        throw refusal(path, "broken claim chain at " + row.at());
      }
      if (!inverse) checkApply(path, receipt.id(), assembly, row);
    }
    checkWrites(path, claims.rows(), writes, inverse ? Direction.INVERSE : Direction.APPLY);
    if (receipt.indexAfter().isEmpty()) return;
    for (var row : claims.rows()) {
      ownership.advance(dimension, receipt, row, targets);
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
        throw refusal(path, "removed foreign claim at " + row.at());
      }
    }
    for (var claim : after) {
      if (!before.contains(claim) && before.stream().anyMatch(old -> old.sameContribution(claim))) {
        throw refusal(path, "changed source of an unchanged contribution at " + row.at());
      }
      if (!before.contains(claim)
          && (!claim.setter().name().startsWith(prefix)
              || !claim.source().equals(Optional.of(id)))) {
        throw refusal(path, "unproved contribution at " + row.at());
      }
    }
    var refresh = row.before().flatMap(State::refresh);
    if (row.before().flatMap(State::legacy).isPresent()) {
      var owner = row.before().orElseThrow().result().owner().orElseThrow();
      if (!owner.element().startsWith(prefix))
        throw refusal(path, "foreign refresh at " + row.at());
      refresh = Optional.of(id);
    }
    if (!refresh.equals(row.after().flatMap(State::refresh))
        || row.after().flatMap(State::legacy).isPresent()) {
      throw refusal(path, "invalid refresh boundary at " + row.at());
    }
  }

  /// Check the full request before publishing a proposal or advancing the chain.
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
        ? !before.equals(after)
        : before.equals(after)
            || !(before.equals(write.expect())
                || (direction == Direction.INVERSE
                    && (ContentEquality.admitsWater(write.expect(), before)
                        || ContentEquality.admitsTurnedSoil(write.expect(), before))))
            || !after.equals(write.write())) {
      throw refusal(path, "request disagrees with claim contents at " + row.at());
    }
  }

  /// Compare both directions so deleting the only hidden claim or the last refresh marker fails.
  void check(Map<String, Map<Position, State>> stored) throws Refusal {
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
