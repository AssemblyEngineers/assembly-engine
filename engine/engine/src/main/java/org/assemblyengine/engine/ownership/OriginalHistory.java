package org.assemblyengine.engine.ownership;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.index.OriginalIndex;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.solve.OriginalBlocks.Answer;
import org.assemblyengine.engine.solve.OriginalBlocks.History;
import org.assemblyengine.engine.solve.OriginalBlocks.Origin;
import org.assemblyengine.engine.solve.OriginalBlocks.Prefix;
import org.assemblyengine.engine.solve.OriginalBlocks.Unknown;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// A projection of checked direct writes, independent of the current ownership run. A missing
/// change list means untouched only after the complete store has passed its coverage checks.
public final class OriginalHistory implements History {
  private final String dimension;
  private final @Nullable WorldView layout;
  private final Function<Position, Optional<Content>> snapshot;
  private final List<JsonValue> receipts = new ArrayList<>();
  private final List<JsonValue> acceptances = new ArrayList<>();
  private final List<Integer> indexedThrough = new ArrayList<>();
  private final List<Integer> acceptanceReceipts = new ArrayList<>();
  private final Set<String> reversible = new LinkedHashSet<>();
  private final Map<Boundary, Prefix> prefixes = new LinkedHashMap<>();
  private final Map<Position, Changes> cells = new LinkedHashMap<>();
  private final Map<Position, Answer> baselines = new LinkedHashMap<>();
  private OriginalIndex.@Nullable Coverage coverage;
  private boolean checked;

  /// Cache by both counts since a drift acceptance consumes no receipt.
  private record Boundary(int receipts, int acceptances) {}

  /// Keep the original prefix namespace alongside the projected world records.
  private OriginalHistory(
      @Nullable WorldView layout,
      String dimension,
      Function<Position, Optional<Content>> snapshot) {
    this.layout = layout;
    this.dimension = dimension;
    this.snapshot = snapshot;
  }

  /// Even without a matching snapshot the question records the checked prefix, if available.
  public static OriginalHistory withoutSnapshot(Path site, String dimension) {
    var history =
        open(site, ElementWrites.Reads.of(site), dimension, Long.MAX_VALUE, _ -> Optional.empty());
    history.coverage = null;
    return history;
  }

  /// Preserve the world history prefix even when a snapshot is unavailable.
  public static OriginalHistory withoutSnapshot(WorldView layout, String dimension) {
    return withoutSnapshot(layout, ElementWrites.Reads.of(layout), dimension);
  }

  /// Keep the selected reader's history checks even without a snapshot.
  public static OriginalHistory withoutSnapshot(
      WorldView layout, ElementWrites.Reads reads, String dimension) {
    var history = open(layout, reads, dimension, Long.MAX_VALUE, _ -> Optional.empty());
    history.coverage = null;
    return history;
  }

  /// Check the complete store once. No partially built projection escapes a refusal.
  public static OriginalHistory open(
      Path site,
      ElementWrites.Reads reads,
      String dimension,
      long tick,
      Function<Position, Optional<Content>> snapshot) {
    return open(site, null, reads, dimension, tick, snapshot);
  }

  /// Resolves the complete world history, including evidence in dimensions outside the snapshot.
  public static OriginalHistory open(
      WorldView layout,
      ElementWrites.Reads reads,
      String dimension,
      long tick,
      Function<Position, Optional<Content>> snapshot) {
    return open(layout.root(), layout, reads, dimension, tick, snapshot);
  }

  /// No incomplete projection can answer questions about original content.
  private static OriginalHistory open(
      Path site,
      @Nullable WorldView layout,
      ElementWrites.Reads reads,
      String dimension,
      long tick,
      Function<Position, Optional<Content>> snapshot) {
    var history = new OriginalHistory(layout, dimension, snapshot);
    try {
      if (!Files.isDirectory(site)) return history;
      var receipts = reads.receipts().orElseThrow(OriginalHistory::invalid);
      var index =
          (layout == null ? reads.whole(site, receipts) : reads.whole(layout, receipts))
              .orElseThrow(OriginalHistory::invalid);
      history.scan(
          layout == null ? new ReceiptStore(site) : new ReceiptStore(layout),
          receipts,
          index,
          tick);
      history.checked = true;
      return history;
    } catch (EngineIoException | IllegalStateException | IllegalArgumentException unreadable) {
      return new OriginalHistory(layout, dimension, _ -> Optional.empty());
    }
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("inconsistent original block history");
  }

  @Override
  public String dimension() {
    return dimension;
  }

  @Override
  public Optional<Prefix> prefix() {
    return checked
        ? Optional.of(prefix(new Boundary(receipts.size(), acceptances.size())))
        : Optional.empty();
  }

  @Override
  public boolean contains(Prefix prefix) {
    return checked
        && prefix.receipts() <= receipts.size()
        && prefix.acceptances() <= acceptances.size()
        && consistent(prefix)
        && prefix.equals(prefix(new Boundary(prefix.receipts(), prefix.acceptances())));
  }

  /// Failures count toward the prefix but leave the index pointer at the last merge. An acceptance
  /// at that pointer may follow the saved prefix, even after intervening failures.
  private boolean consistent(Prefix prefix) {
    int count = prefix.acceptances();
    int indexed = prefix.receipts() == 0 ? 0 : indexedThrough.get(prefix.receipts() - 1);
    if (count > 0 && acceptanceReceipts.get(count - 1) > indexed) return false;
    return count == acceptanceReceipts.size() || acceptanceReceipts.get(count) >= indexed;
  }

  /// A prefix includes failures, rollbacks and the complete acceptance objects.
  private Prefix prefix(Boundary boundary) {
    return prefixes.computeIfAbsent(
        boundary,
        counts -> {
          var proof =
              new JsonArray(
                  List.of(
                      new JsonString(dimension),
                      new JsonArray(receipts.subList(0, counts.receipts())),
                      new JsonArray(acceptances.subList(0, counts.acceptances()))));
          return new Prefix(counts.receipts(), counts.acceptances(), Fingerprint.of(proof));
        });
  }

  @Override
  public Answer answer(Position at) {
    if (!covered(at)) return Unknown.INSTANCE;
    var changes = cells.get(at);
    if (changes != null && !changes.active.isEmpty()) return changes.active.firstEntry().getValue();
    return baselines.computeIfAbsent(at, cell -> plain(null, snapshot.apply(cell).orElse(null)));
  }

  @Override
  public boolean established(int count, Position at, Origin saved) {
    if (!covered(at)) return false;
    var changes = cells.get(at);
    var past = changes == null ? null : changes.origins.floorEntry((long) count);
    if (past == null || past.getValue().answer() == null) return saved.receipt().isEmpty();
    return saved.equals(past.getValue().answer());
  }

  private boolean covered(Position at) {
    return coverage != null && coverage.knows(dimension, Coordinates.toSync(at));
  }

  private static Answer plain(@Nullable String receipt, @Nullable Content content) {
    if (!(content instanceof Content.Plain plain)) return Unknown.INSTANCE;
    return new Origin(
        Optional.ofNullable(receipt), new BlockState(plain.block(), plain.properties()));
  }

  /// The first surviving change, or null when all changes at that point were undone.
  private record First(@Nullable Answer answer) {}

  /// Keep the first surviving origin at each boundary, even after its clean undo.
  private static final class Changes {
    private final TreeMap<Long, Answer> active = new TreeMap<>();
    private final TreeMap<Long, First> origins = new TreeMap<>();

    void add(long number, Answer origin) {
      active.put(number, origin);
      record(number);
    }

    /// A reversal can erase only the change it names.
    void undo(
        long number, long target, Set<org.assemblyengine.sync.protocol.Position> left, Cell cell) {
      if (active.remove(target) != null && left.contains(cell.at()))
        active.put(target, Unknown.INSTANCE);
      record(number);
    }

    private void record(long number) {
      origins.put(number, new First(active.isEmpty() ? null : active.firstEntry().getValue()));
    }
  }

  private Changes changes(Cell cell) {
    return cells.computeIfAbsent(Coordinates.fromSync(cell.at()), _ -> new Changes());
  }

  /// Walk transactions in order, interleaving each acceptance at its recorded index boundary.
  private void scan(ReceiptStore store, List<StoredReceipt> history, IndexView index, long tick)
      throws EngineIoException {
    var proof = new OriginalIndex(index);
    var plans = new LinkedHashMap<String, Reading<PlanReading.Accepted>>();
    var applies = new LinkedHashMap<String, List<Cell>>();
    var accepted = index.acceptances().iterator();
    var next = accepted.hasNext() ? accepted.next() : null;
    String lastMerged = null;
    int indexed = 0;
    for (var receipt : history) {
      requireMerged(receipt);
      receipts.add(store.prefixReceipt(receipt));
      var request = new ArrayList<Cell>();
      var walked = store.walk(receipt, request::add);
      var result = result(receipt);
      if (dimension.equals(walked.dimension()) && result != null && finished(result) >= tick)
        throw invalid();
      if (receipt.status() instanceof StoredReceipt.Status.Failed) failed(receipt, request, walked);
      if (receipt.indexAfter().isPresent()) {
        indexed = receipts.size();
        lastMerged = receipt.id();
        var transaction = new Transaction(receipt, request, walked, result);
        merge(store, transaction, proof, plans, applies);
        while (next != null && next.receipt().equals(receipt.id())) {
          accept(proof, next, tick);
          next = accepted.hasNext() ? accepted.next() : null;
        }
      }
      indexedThrough.add(indexed);
    }
    if (next != null || !index.manifest().writtenBy().equals(Optional.ofNullable(lastMerged)))
      throw invalid();
    coverage = proof.complete();
  }

  private static void requireMerged(StoredReceipt receipt) {
    if (RecordedContent.unmerged(receipt)
        || (receipt.status() instanceof StoredReceipt.Status.RolledBack
            && receipt.indexAfter().isEmpty())) throw invalid();
  }

  /// An acceptance has its own watermark but can share the snapshot's tick.
  private void accept(OriginalIndex proof, IndexAcceptance next, long tick) {
    if (next.dimension().equals(dimension) && next.tick() > tick) throw invalid();
    proof.accept(next);
    acceptances.add(acceptance(next));
    acceptanceReceipts.add(receipts.size());
  }

  /// All the cells of one checked request and the result that identifies its writes.
  private record Transaction(
      StoredReceipt receipt,
      List<Cell> cells,
      ReceiptStore.Walked walked,
      @Nullable TransactionState result) {}

  /// Only a successful, merged apply can add a direct change. An undo cancels the named changes.
  private void merge(
      ReceiptStore store,
      Transaction transaction,
      OriginalIndex proof,
      Map<String, Reading<PlanReading.Accepted>> plans,
      Map<String, List<Cell>> applies) {
    var receipt = transaction.receipt();
    boolean relevant = dimension.equals(transaction.walked().dimension());
    if (receipt.kind() instanceof StoredReceipt.Kind.Apply apply) {
      if (receipt.status() instanceof StoredReceipt.Status.RolledBack) reversible.add(receipt.id());
      var plan = plan(store, receipt, plans).orElse(null);
      proof.apply(
          receipt,
          apply,
          transaction.walked().dimension(),
          transaction.cells(),
          plan == null ? null : plan.request());
      if (relevant) {
        recordWrites(transaction, plan);
        if (reversible.contains(receipt.id())) applies.put(receipt.id(), transaction.cells());
      } else {
        writes(transaction);
      }
    } else if (receipt.kind() instanceof StoredReceipt.Kind.Rollback undo) {
      if (!reversible.remove(undo.rollsBack())) throw invalid();
      writes(transaction);
      proof.undo(receipt, undo);
      if (relevant) undo(receipt, undo, applies.remove(undo.rollsBack()));
    }
  }

  /// Imported acceptances contribute their local fields to a prefix, even after a new merge.
  private JsonValue acceptance(IndexAcceptance acceptance) {
    byte[] bytes =
        layout == null
            ? acceptance.bytes()
            : acceptance.prefixBytes(layout, acceptances.size() + 1L);
    if (CanonicalJson.read(bytes) instanceof ReadResult.Accepted(var value)) return value;
    throw invalid();
  }

  /// Stages of one plan share a checked directory, but each has its own request and coverage.
  private static Optional<ReceiptPlan> plan(
      ReceiptStore store, StoredReceipt receipt, Map<String, Reading<PlanReading.Accepted>> plans) {
    try {
      var whole = plans.get(receipt.planId());
      if (whole == null) {
        whole = store.readPlan(receipt.planId());
        plans.put(receipt.planId(), whole);
      }
      return whole instanceof Reading.Accepted<PlanReading.Accepted>(var plan)
          ? ReceiptPlan.match(store, receipt, plan)
          : Optional.empty();
    } catch (EngineIoException unreadable) {
      return Optional.empty();
    }
  }

  /// Old refusals and index-only receipts have no transaction outcome.
  private static @Nullable TransactionState result(StoredReceipt receipt) {
    return switch (receipt.status()) {
      case StoredReceipt.Status.Done done -> done.result().orElse(null);
      case StoredReceipt.Status.RolledBack rolled -> rolled.result().orElse(null);
      case StoredReceipt.Status.Failed failed -> failed.result();
      case StoredReceipt.Status.Prepared _, StoredReceipt.Status.FailedUnanswered _ -> null;
    };
  }

  /// A snapshot at the finish tick cannot establish what survived that transaction.
  private static long finished(TransactionState result) {
    return switch (result.progress()) {
      case Progress.Done done -> done.finishedTick();
      case Progress.Failed failed -> failed.finishedTick();
      case Progress.Queued _, Progress.Running _, Progress.Restoring _ -> throw invalid();
    };
  }

  /// A failed transaction leaves uncertainty only at cells restoration skipped.
  private void failed(StoredReceipt receipt, List<Cell> request, ReceiptStore.Walked walked) {
    var failed = (StoredReceipt.Status.Failed) receipt.status();
    var skipped = new LinkedHashSet<>(((Progress.Failed) failed.result().progress()).skipped());
    if (skipped.size() > failed.result().written()) throw invalid();
    for (var cell : request) {
      if (skipped.remove(cell.at()) && dimension.equals(walked.dimension()))
        changes(cell).add(receipt.number(), Unknown.INSTANCE);
    }
    if (!skipped.isEmpty()) throw invalid();
  }

  /// The count can settle all predicted-property candidates at either extreme. Between those
  /// extremes the receipt cannot identify which candidates were written.
  private void recordWrites(Transaction transaction, @Nullable ReceiptPlan plan) {
    var writes = writes(transaction);
    if (plan == null) return;
    for (var cell : writes.uncertain())
      changes(cell).add(transaction.receipt().number(), Unknown.INSTANCE);
    for (var cell : writes.required()) {
      changes(cell)
          .add(transaction.receipt().number(), plain(transaction.receipt().id(), cell.expect()));
    }
  }

  /// The cells proved written and those the aggregate result leaves ambiguous.
  private record Writes(List<Cell> required, List<Cell> uncertain) {}

  /// Validate the aggregate result of a transaction, including its reversed units on undo.
  private static Writes writes(Transaction transaction) {
    var result = transaction.result();
    if (result == null) return new Writes(List.of(), List.of());
    var masks = new Equality(transaction.walked().masks());
    var required = new ArrayList<Cell>();
    var possible = new ArrayList<Cell>();
    for (var cell : transaction.cells()) {
      if (!masks.matches(cell.expect(), cell.write())) required.add(cell);
      else if (masks.needsWrite(cell.expect(), cell.write())) possible.add(cell);
    }
    long extra = result.written() - required.size();
    if (extra < 0 || extra > possible.size()) throw invalid();
    if (extra == possible.size()) required.addAll(possible);
    return new Writes(required, extra > 0 && extra < possible.size() ? possible : List.of());
  }

  /// Leaving a cell behind destroys proof of the named origin, even after a refill.
  private void undo(
      StoredReceipt receipt, StoredReceipt.Kind.Rollback undo, @Nullable List<Cell> target) {
    if (target == null) throw invalid();
    var left = new LinkedHashSet<org.assemblyengine.sync.protocol.Position>();
    undo.left()
        .forEach(cell ->
            left.add(new org.assemblyengine.sync.protocol.Position(cell.x(), cell.y(), cell.z())));
    long number = Long.parseLong(undo.rollsBack().substring(2));
    for (var cell : target) {
      var changes = cells.get(Coordinates.fromSync(cell.at()));
      if (changes != null) changes.undo(receipt.number(), number, left, cell);
    }
  }
}
