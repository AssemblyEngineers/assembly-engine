package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.ClaimHistory.refusal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.ownership.OwnershipHistory;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.PlanCell.Owner;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// The numerical records prove visible ownership. They can establish an incomplete state at the
/// feature boundary, but cannot account for hidden claims or ownerless clears.
final class ClaimOwnership {
  private final IndexView index;
  private final String directory;
  private final Map<Integer, String> elements = new TreeMap<>();
  private final Map<Integer, Role> roles = new TreeMap<>();
  private final Map<String, Map<Position, Long>> spans = new TreeMap<>();
  private final Map<String, Map<Position, Long>> reversed = new TreeMap<>();

  /// Resolve numeric IDs once, preserving the original full names for the comparison.
  ClaimOwnership(IndexView index, Map<String, Role> declarations, String directory) {
    this.index = index;
    this.directory = directory;
    index.manifest().elements().forEach((name, id) -> elements.put(id, name));
    index.manifest().roles().forEach((name, role) -> roles.put(role.id(), declarations.get(name)));
  }

  /// A later merge can retire the old span. Select the records that were live immediately before
  /// the first shared receipt, independently of which assembly still has a design on disk.
  void seed(
      ReceiptStore store, List<StoredReceipt> earlier, Map<String, Map<Position, State>> states)
      throws IOException {
    var numbered = new TreeMap<Long, StoredReceipt>();
    for (var receipt : earlier) numbered.put(receipt.number(), receipt);
    for (var acceptance : index.acceptances()) {
      if (earlier.stream().noneMatch(receipt -> receipt.id().equals(acceptance.receipt()))) {
        throw refusal(directory + "accepted", "missing shared acceptance evidence");
      }
    }
    var byDimension = new TreeMap<String, List<IndexRecord>>();
    for (var file : index.chunks().entrySet()) {
      var chunk = Chunk.parse(file.getKey()).orElseThrow();
      var live =
          file.getValue().stream()
              .filter(record ->
                  record.since() <= earlier.size()
                      && (record.isLive() || record.until() > earlier.size()))
              .toList();
      if (!live.isEmpty())
        byDimension.computeIfAbsent(chunk.dimension(), _ -> new ArrayList<>()).addAll(live);
    }
    for (var entry : byDimension.entrySet()) {
      var dimension = entry.getKey();
      var live = entry.getValue();
      var cells = states.computeIfAbsent(dimension, _ -> new TreeMap<>());
      var history = new OwnershipHistory(store, index, numbered, dimension);
      var expected = history.expected(live);
      if (expected instanceof Outcome.Refused<?> refused) {
        throw refusal(directory + "manifest.json", refused.findings().getFirst().message());
      }
      var evidence = ((Outcome.Done<Map<IndexRecord, OwnershipHistory.Expected>>) expected).value();
      var originals = originals(store, earlier, dimension, live);
      for (var record : live) {
        var at = Coordinates.fromSync(record.position());
        var visible = Objects.requireNonNull(evidence.get(record));
        var source = Objects.requireNonNull(numbered.get(record.since()));
        var path = directory + Chunk.of(dimension, record.position()).path();
        var state = earlierState(path, record, visible, source, originals.get(at));
        spans.computeIfAbsent(dimension, _ -> new TreeMap<>()).put(at, record.since());
        if (cells.putIfAbsent(at, state) != null) {
          throw refusal(path, "ambiguous earlier ownership at " + at);
        }
      }
    }
  }

  /// A checked confirmation establishes the unchanged original when no write preceded it.
  private State earlierState(
      String path,
      IndexRecord record,
      OwnershipHistory.Expected visible,
      StoredReceipt source,
      @Nullable Content original)
      throws Refusal {
    var at = Coordinates.fromSync(record.position());
    var result = result(record, visible.content());
    String prefix = source.claimEntry().orElseThrow().assembly() + ".";
    if (!result.owner().orElseThrow().element().startsWith(prefix)
        || !result.coOwners().stream().allMatch(name -> name.startsWith(prefix))) {
      throw refusal(path, "earlier owner differs from its receipt at " + at);
    }
    if (original == null && visible instanceof OwnershipHistory.Confirmed)
      original = visible.content();
    if (original == null) throw refusal(path, "missing original at " + at);
    return new State(original, List.of(), result, Optional.of(source.id()), Optional.empty());
  }

  /// A clean reversal removes its write from the origin search. A partial reversal leaves its
  /// skipped positions uncertain, so they cannot supply an original for a refresh.
  private Map<Position, Content> originals(
      ReceiptStore store, List<StoredReceipt> earlier, String dimension, List<IndexRecord> live)
      throws IOException {
    var wanted = new TreeMap<Position, Content>();
    var positions =
        new TreeSet<>(
            live.stream().map(record -> Coordinates.fromSync(record.position())).toList());
    for (var receipt : earlier) {
      checkRestoration(store, receipt, dimension, positions);
      if (!(receipt.kind() instanceof StoredReceipt.Kind.Apply)
          || !(receipt.status() instanceof StoredReceipt.Status.Done)
          || receipt.indexOnly()) continue;
      var writes = new TreeMap<Position, Content>();
      var request =
          store.walk(
              receipt,
              cell -> {
                var at = Coordinates.fromSync(cell.at());
                if (positions.contains(at)) writes.put(at, cell.expect());
              });
      if (request.dimension().equals(dimension)) writes.forEach(wanted::putIfAbsent);
    }
    return wanted;
  }

  /// Skipped restoration and partial inverses leave an uncertain original only in their dimension.
  private void checkRestoration(
      ReceiptStore store, StoredReceipt receipt, String dimension, Set<Position> positions)
      throws IOException {
    var skipped = new TreeSet<Position>();
    if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback
        && receipt.status() instanceof StoredReceipt.Status.Done) {
      for (var cell : rollback.left()) skipped.add(new Position(cell.x(), cell.y(), cell.z()));
    }
    if (receipt.status() instanceof StoredReceipt.Status.Failed failed
        && failed.result().progress() instanceof Progress.Failed result) {
      if (result.skipped().size() > failed.result().written()) {
        throw refusal(store.directory() + "/" + receipt.id(), "invalid skipped restoration count");
      }
      result.skipped().forEach(at -> skipped.add(Coordinates.fromSync(at)));
    }
    if (skipped.isEmpty()) return;
    var remaining = new TreeSet<>(skipped);
    var request = store.walk(receipt, cell -> remaining.remove(Coordinates.fromSync(cell.at())));
    if (receipt.status() instanceof StoredReceipt.Status.Failed && !remaining.isEmpty()) {
      throw refusal(
          store.directory() + "/" + receipt.id(), "skipped restoration outside the request");
    }
    if (!dimension.equals(request.dimension())) return;
    for (var at : skipped) {
      if (positions.contains(at))
        throw refusal(store.directory() + "/" + receipt.id(), "uncertain original at " + at);
    }
  }

  /// A hidden change does not advance the visible span. A rollback restores the exact old span,
  /// including a predecessor whose original apply has since been superseded.
  void advance(String dimension, StoredReceipt receipt, ClaimEvidence.HistoryRow row) {
    var current = spans.computeIfAbsent(dimension, _ -> new TreeMap<>());
    var at = row.at();
    if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback) {
      var old = reversed.getOrDefault(rollback.rollsBack(), Map.of()).get(at);
      if (old == null) current.remove(at);
      else current.put(at, old);
      return;
    }
    if (receipt.status() instanceof StoredReceipt.Status.RolledBack && current.containsKey(at)) {
      reversed.computeIfAbsent(receipt.id(), _ -> new TreeMap<>()).put(at, current.get(at));
    }
    var before = row.before().map(State::result);
    var after = row.after().map(State::result);
    if (after.flatMap(Result::owner).isEmpty()) current.remove(at);
    else if (!after.equals(before)) current.put(at, receipt.number());
  }

  /// Co-owners are ordered by numeric ID in a chunk and by full name in a companion.
  private Result result(IndexRecord record, Content content) {
    var owner =
        new Owner(
            Objects.requireNonNull(elements.get(record.element())),
            Objects.requireNonNull(roles.get(record.role())));
    var shares =
        record.coOwners().stream().map(elements::get).sorted(CodePointOrder.INSTANCE).toList();
    return new Result(content, Optional.of(owner), shares);
  }

  /// Every live record must match the visible result, and every visible owner needs one record.
  void check(Map<String, Map<Position, State>> states) throws Refusal {
    var owners = new TreeMap<String, Map<Position, Result>>();
    for (var entry : index.chunks().entrySet()) {
      var chunk = Chunk.parse(entry.getKey()).orElseThrow();
      var visible = owners.computeIfAbsent(chunk.dimension(), _ -> new TreeMap<>());
      var cells = states.getOrDefault(chunk.dimension(), Map.of());
      for (var record : entry.getValue()) {
        if (!record.isLive()) continue;
        var at = Coordinates.fromSync(record.position());
        var state = cells.get(at);
        if (state == null
            || !Objects.equals(
                spans.getOrDefault(chunk.dimension(), Map.of()).get(at), record.since())
            || !result(record, state.result().content()).equals(state.result())
            || visible.putIfAbsent(at, state.result()) != null) {
          throw refusal(directory + entry.getKey(), "live ownership disagrees at " + at);
        }
      }
    }
    for (var dimension : states.entrySet()) {
      var visible = owners.getOrDefault(dimension.getKey(), Map.of());
      for (var cell : dimension.getValue().entrySet()) {
        if (cell.getValue().result().owner().isPresent() && !visible.containsKey(cell.getKey())) {
          var chunk = Chunk.of(dimension.getKey(), Coordinates.toSync(cell.getKey()));
          throw refusal(directory + chunk.path(), "missing live ownership at " + cell.getKey());
        }
      }
    }
  }
}
