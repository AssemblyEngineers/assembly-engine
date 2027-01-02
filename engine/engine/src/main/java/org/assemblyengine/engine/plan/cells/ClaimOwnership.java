package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.ClaimHistory.refusal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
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
  private final String assembly;
  private final Predicate<String> includes;
  private final List<Map.Entry<String, List<IndexRecord>>> chunks;
  private final Map<Integer, String> elements = new TreeMap<>();
  private final Map<Integer, Role> roles = new TreeMap<>();
  private final Map<String, Map<Position, Long>> spans = new TreeMap<>();
  private final Map<String, Reversal> reversed = new TreeMap<>();
  private final Map<String, BitSet> matched = new TreeMap<>();
  private long earlierLimit;

  /// An indexed inverse restores the prior start except at skipped cells.
  private record Reversal(Set<Position> skipped, Map<Position, Long> starts) {}

  /// A skipped restoration can leave an uncertain original only in its request's dimension.
  private record Restoration(String dimension, Set<Position> skipped) {}

  /// Resolve numeric IDs once, preserving the original full names for the comparison.
  ClaimOwnership(
      IndexView index, Map<String, Role> declarations, String directory, String assembly) {
    this(index, declarations, directory, assembly, _ -> true);
  }

  /// Use the same numerical paths for the earlier boundary and the surviving records.
  ClaimOwnership(
      IndexView index,
      Map<String, Role> declarations,
      String directory,
      String assembly,
      Predicate<String> includes) {
    this.index = index;
    this.directory = directory;
    this.assembly = assembly;
    this.includes = includes;
    chunks = index.chunks().entrySet().stream().filter(e -> includes.test(e.getKey())).toList();
    index.manifest().elements().forEach((name, id) -> elements.put(id, name));
    index.manifest().roles().forEach((name, role) -> roles.put(role.id(), declarations.get(name)));
  }

  /// A later merge can retire the old span. Select the records that were live immediately before
  /// the first shared receipt, independently of which assembly still has a design on disk.
  void seed(
      ReceiptStore store, List<StoredReceipt> earlier, Map<String, Map<Position, State>> states)
      throws IOException {
    seed(store, earlier, earlier.size(), states);
  }

  /// The activation boundary is a receipt number in the complete sequence. A sparse replay can omit
  /// ordinary receipts without moving that boundary or renumbering any surviving span.
  void seed(
      ReceiptStore store,
      List<StoredReceipt> earlier,
      int boundary,
      Map<String, Map<Position, State>> states)
      throws IOException {
    earlierLimit = boundary;
    var numbered = new TreeMap<Long, StoredReceipt>();
    for (var receipt : earlier) numbered.put(receipt.number(), receipt);
    var restorations = restorations(store, earlier);
    var byDimension = earlierAcceptances(numbered);
    for (var file : chunks) {
      var chunk = Chunk.parse(file.getKey()).orElseThrow();
      var live =
          file.getValue().stream()
              .filter(record ->
                  record.since() <= earlierLimit
                      && (record.isLive() || record.until() > earlierLimit))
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
      var originals = originals(store, earlier, dimension, live, restorations);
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

  /// A shared acceptance can remove a span before the first shared apply. Prove its earlier state
  /// from the same receipts as any surviving span at the activation boundary.
  private Map<String, List<IndexRecord>> earlierAcceptances(Map<Long, StoredReceipt> numbered)
      throws Refusal {
    var byDimension = new TreeMap<String, List<IndexRecord>>();
    for (var acceptance : index.acceptances()) {
      if (acceptance.claims().isEmpty()) continue;
      for (var entry : acceptance.records()) {
        if (!includes.test(Chunk.of(acceptance.dimension(), entry.at()).path())) continue;
        if (!numbered.containsKey(Long.parseLong(entry.since().substring(2)))) continue;
        var live = byDimension.computeIfAbsent(acceptance.dimension(), _ -> new ArrayList<>());
        live.add(SharedDrift.numerical(index, entry));
      }
    }
    return byDimension;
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
    // Before activation the ordinary receipt reader already checks the sole assembly's identity.
    String prefix =
        source.claimEntry().map(StoredReceipt.ClaimEntry::assembly).orElse(assembly) + ".";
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
      ReceiptStore store,
      List<StoredReceipt> earlier,
      String dimension,
      List<IndexRecord> live,
      Map<Long, Restoration> restorations)
      throws IOException {
    var wanted = new TreeMap<Position, Content>();
    var boundaries = new TreeMap<Position, Long>();
    for (var record : live) boundaries.put(Coordinates.fromSync(record.position()), 0L);
    // Ordinary acceptance removes the span. Its receipt pointer, not the retired span's start,
    // separates earlier writes and skipped restorations from the next owner's evidence.
    for (var acceptance : index.acceptances()) {
      if (acceptance.claims().isPresent() || !dimension.equals(acceptance.dimension())) continue;
      long after = Long.parseLong(acceptance.receipt().substring(2));
      for (var entry : acceptance.records()) {
        boundaries.replace(Coordinates.fromSync(entry.at()), after);
      }
    }
    for (var receipt : earlier) {
      Predicate<Position> positions =
          at -> boundaries.getOrDefault(at, Long.MAX_VALUE) < receipt.number();
      checkOriginal(store, receipt, restorations.get(receipt.number()), dimension, positions);
      if (!(receipt.kind() instanceof StoredReceipt.Kind.Apply)
          || !(receipt.status() instanceof StoredReceipt.Status.Done)
          || receipt.indexOnly()) continue;
      var writes = new TreeMap<Position, Content>();
      var request =
          store.walk(
              receipt,
              cell -> {
                var at = Coordinates.fromSync(cell.at());
                if (positions.test(at)) writes.put(at, cell.expect());
              });
      if (request.dimension().equals(dimension)) writes.forEach(wanted::putIfAbsent);
    }
    return wanted;
  }

  /// A skipped cell only compromises an original that still depends on that historical write.
  private static void checkOriginal(
      ReceiptStore store,
      StoredReceipt receipt,
      @Nullable Restoration restoration,
      String dimension,
      Predicate<Position> positions)
      throws Refusal {
    if (restoration == null || !dimension.equals(restoration.dimension())) return;
    for (var at : restoration.skipped()) {
      if (positions.test(at))
        throw refusal(store.directory() + "/" + receipt.id(), "uncertain original at " + at);
    }
  }

  /// Validate failures even when the selected chunks have no live ownership at activation. Only the
  /// subsequent search for an original depends on which positions survived.
  private static Map<Long, Restoration> restorations(
      ReceiptStore store, List<StoredReceipt> earlier) throws IOException {
    var restorations = new TreeMap<Long, Restoration>();
    for (var receipt : earlier) {
      var skipped = new TreeSet<Position>();
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback
          && receipt.status() instanceof StoredReceipt.Status.Done) {
        for (var cell : rollback.left()) skipped.add(new Position(cell.x(), cell.y(), cell.z()));
      }
      if (receipt.status() instanceof StoredReceipt.Status.Failed failed
          && failed.result().progress() instanceof Progress.Failed result) {
        if (result.skipped().size() > failed.result().written()) {
          throw refusal(
              store.directory() + "/" + receipt.id(), "invalid skipped restoration count");
        }
        result.skipped().forEach(at -> skipped.add(Coordinates.fromSync(at)));
      }
      if (skipped.isEmpty()) continue;
      var remaining = new TreeSet<>(skipped);
      var request = store.walk(receipt, cell -> remaining.remove(Coordinates.fromSync(cell.at())));
      if (receipt.status() instanceof StoredReceipt.Status.Failed && !remaining.isEmpty()) {
        throw refusal(
            store.directory() + "/" + receipt.id(), "skipped restoration outside the request");
      }
      restorations.put(receipt.number(), new Restoration(request.dimension(), skipped));
    }
    return restorations;
  }

  /// Replay independently checks the inverse rows against the target and its skipped cells.
  void expectInverse(StoredReceipt.Kind.Rollback rollback) throws Refusal {
    var reversal = new Reversal(SharedRollback.skipped(rollback), new TreeMap<>());
    if (reversed.putIfAbsent(rollback.rollsBack(), reversal) != null)
      throw refusal(rollback.rollsBack(), "repeated indexed inverse");
  }

  /// A hidden change does not advance the visible span. A rollback restores the exact old span,
  /// including a predecessor whose original apply has since been superseded.
  void advance(String dimension, StoredReceipt receipt, ClaimEvidence.HistoryRow row)
      throws Refusal {
    var current = spans.computeIfAbsent(dimension, _ -> new TreeMap<>());
    var at = row.at();
    if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback) {
      var reversal = reversed.get(rollback.rollsBack());
      if (reversal == null) throw refusal(receipt.id(), "missing indexed inverse target");
      var old = reversal.starts().remove(at);
      if (old == null) current.remove(at);
      else current.put(at, old);
      return;
    }
    var since = current.get(at);
    var reversal = reversed.get(receipt.id());
    if (reversal != null && !reversal.skipped().contains(at) && since != null) {
      reversal.starts().put(at, since);
    } else if (row.changesOwnership()
        && row.before().flatMap(state -> state.result().owner()).isPresent()) {
      if (since == null) throw refusal(receipt.id(), "Missing prior span at " + at);
      matchRetirement(dimension, at, since, receipt.number(), row.before().orElseThrow().result());
    }
    var after = row.after().map(State::result);
    if (after.flatMap(Result::owner).isEmpty()) current.remove(at);
    else if (row.changesOwnership()) current.put(at, receipt.number());
  }

  /// Chunk order uniquely identifies a span by position, role and start. Check the remaining fields
  /// against the predecessor while it is available, retaining only the matched ordinal.
  private void matchRetirement(String dimension, Position at, long since, long until, Result prior)
      throws Refusal {
    var position = Coordinates.toSync(at);
    var chunk = Chunk.of(dimension, position);
    var path = chunk.path();
    var records = index.records(chunk);
    var role = index.manifest().roles().get(prior.owner().orElseThrow().role().name());
    if (role == null) throw refusal(directory + path, "missing retired role at " + at);
    var key = IndexRecord.live(position, role.id(), 0, since);
    int ordinal = Collections.binarySearch(records, key, IndexRecord.ORDER);
    if (ordinal < 0) throw refusal(directory + path, "missing retirement at " + at);
    var record = records.get(ordinal);
    var seen = matched.computeIfAbsent(path, _ -> new BitSet(records.size()));
    if (seen.get(ordinal)
        || record.until() != until
        || !result(record, prior.content()).equals(prior)) {
      throw refusal(directory + path, "retired ownership disagrees at " + at);
    }
    seen.set(ordinal);
  }

  /// Count the bits allocated for checked retirements across chunks.
  int retirementBits() {
    return matched.values().stream().mapToInt(BitSet::size).sum();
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

  /// A drift acceptance removes the live span without opening a new receipt.
  void accept(String path, String dimension, IndexRecord record, State state) throws Refusal {
    var at = Coordinates.fromSync(record.position());
    var starts = spans.getOrDefault(dimension, Map.of());
    if (!Objects.equals(starts.get(at), record.since())
        || !result(record, state.result().content()).equals(state.result())) {
      throw refusal(path, "acceptance differs from ownership at " + at);
    }
    starts.remove(at);
  }

  /// Check both sides of the numerical history. Older retirements predate shared evidence.
  void check(Map<String, Map<Position, State>> states) throws Refusal {
    var owners = new TreeMap<String, Map<Position, Result>>();
    for (var entry : chunks) {
      var chunk = Chunk.parse(entry.getKey()).orElseThrow();
      var visible = owners.computeIfAbsent(chunk.dimension(), _ -> new TreeMap<>());
      var cells = states.getOrDefault(chunk.dimension(), Map.of());
      var seen = matched.get(entry.getKey());
      var records = entry.getValue();
      for (int ordinal = 0; ordinal < records.size(); ordinal++) {
        var record = records.get(ordinal);
        if (!record.isLive()) {
          if (record.until() > earlierLimit && (seen == null || !seen.get(ordinal))) {
            throw refusal(
                directory + entry.getKey(), "unexpected retirement at " + record.position());
          }
          continue;
        }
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
