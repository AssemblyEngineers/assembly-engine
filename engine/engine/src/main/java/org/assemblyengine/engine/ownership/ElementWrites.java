package org.assemblyengine.engine.ownership;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.OwnershipHistory.Written;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.engine.solve.WholeOwnership.Complete;
import org.assemblyengine.engine.solve.WholeOwnership.Reason;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// What the ownership index and the receipts say of the cells a solve asks about: which of some
/// elements wrote the block that each still holds, and what each held before the design built
/// there. A block that an element adopted is not one it wrote. A solver may ask cell by cell, so
/// the receipts and the index are read at the first question and kept, and each request and plan is
/// read once however many questions follow.
///
/// It takes no lock and writes nothing. A store it cannot judge gives no answer and no finding.
public final class ElementWrites {
  private final ReceiptStore history;
  private final @Nullable WorldView layout;
  private final Reads reads;
  private final String dimension;
  private final Function<Position, Optional<Content>> blocks;
  private final Set<String> elements;
  private final Predicate<Position> cells;
  private boolean opened;
  private @Nullable Store store;

  /// Where a judgment reads the store from, so that a compile can give what it reads anyway.
  public interface Reads {
    /// The receipts of the store, or empty when they are refused.
    Optional<List<StoredReceipt>> receipts() throws EngineIoException;

    /// Original states need complete coverage, including the files outside the selected dimension.
    default Optional<IndexView> whole(Path site, List<StoredReceipt> receipts)
        throws EngineIoException {
      return IndexReader.whole(site, receipts) instanceof Reading.Accepted<IndexView>(var view)
          ? Optional.of(view)
          : Optional.empty();
    }

    /// A whole-world read checks all dimensions against the same qualified table.
    default Optional<IndexView> whole(WorldView layout, List<StoredReceipt> receipts)
        throws EngineIoException {
      return IndexReader.whole(layout, receipts) instanceof Reading.Accepted<IndexView>(var view)
          ? Optional.of(view)
          : Optional.empty();
    }

    /// The index with every chunk file of the dimension, or empty when it is refused.
    Optional<IndexView> index(List<StoredReceipt> receipts, String dimension)
        throws EngineIoException;

    /// Reads the store of a site.
    static Reads of(Path site) {
      return new Reads() {
        @Override
        public Optional<List<StoredReceipt>> receipts() throws EngineIoException {
          return new ReceiptStore(site).checked()
                  instanceof Outcome.Done<List<StoredReceipt>>(var receipts)
              ? Optional.of(receipts)
              : Optional.empty();
        }

        @Override
        public Optional<IndexView> index(List<StoredReceipt> receipts, String dimension)
            throws EngineIoException {
          return IndexReader.partWithDimension(site, receipts, List.of(), dimension)
                  instanceof Reading.Accepted<IndexView>(var view)
              ? Optional.of(view)
              : Optional.empty();
        }
      };
    }

    /// Uses the selected world for both the receipt sequence and the ownership records.
    static Reads of(WorldView layout) {
      return new Reads() {
        @Override
        public Optional<List<StoredReceipt>> receipts() throws EngineIoException {
          return new ReceiptStore(layout).checked()
                  instanceof Outcome.Done<List<StoredReceipt>>(var receipts)
              ? Optional.of(receipts)
              : Optional.empty();
        }

        @Override
        public Optional<IndexView> index(List<StoredReceipt> receipts, String dimension)
            throws EngineIoException {
          return IndexReader.partWithDimension(layout, receipts, List.of(), dimension)
                  instanceof Reading.Accepted<IndexView>(var view)
              ? Optional.of(view)
              : Optional.empty();
        }
      };
    }
  }

  /// Answers for cells of one dimension of a site.
  ///
  /// @param blocks what the snapshot holds in a cell, or empty for an unknown cell
  /// @param elements the names of the elements to answer for
  /// @param cells the cells that questions can be about, so that the history of no other is read
  public ElementWrites(
      Path site,
      Reads reads,
      String dimension,
      Function<Position, Optional<Content>> blocks,
      Set<String> elements,
      Predicate<Position> cells) {
    this(new ReceiptStore(site), null, reads, dimension, blocks, elements, cells);
  }

  /// The published solver sees the assembly's local names, while the history keeps full names.
  public ElementWrites(
      WorldView layout,
      Reads reads,
      String dimension,
      Function<Position, Optional<Content>> blocks,
      Set<String> elements,
      Predicate<Position> cells) {
    this(new ReceiptStore(layout), layout, reads, dimension, blocks, elements, cells);
  }

  /// Keep the evidence source fixed for all subsequent solver queries.
  private ElementWrites(
      ReceiptStore history,
      @Nullable WorldView layout,
      Reads reads,
      String dimension,
      Function<Position, Optional<Content>> blocks,
      Set<String> elements,
      Predicate<Position> cells) {
    this.history = history;
    this.layout = layout;
    this.reads = reads;
    this.dimension = dimension;
    this.blocks = blocks;
    this.elements = Set.copyOf(elements);
    this.cells = cells;
  }

  /// The element that wrote the block at each position, with no entry for a position that none of
  /// the elements answers for, or empty when the store cannot be judged.
  public Optional<Map<Position, String>> writers(Collection<Position> positions) {
    return judged(opened -> judge(opened, positions));
  }

  /// The position-free question shares the checked records of the point queries.
  public WholeOwnership whole(String target) {
    return judged(opened -> whole(opened, target, null, null))
        .orElseGet(() -> unavailable(target, Reason.STORE, null));
  }

  /// An unchanged answer needs no plan. Only a gain can require proof of a subsequent apply.
  public boolean matchesWhole(String target, WholeOwnership.Saved saved, Supplier<String> model) {
    var current = whole(target).saved();
    if (!(saved instanceof Complete before)) return saved.equals(current);
    if (!(current instanceof Complete now) || now.through() < before.through()) return false;
    if (before.sameAnswer(now)) return true;
    if (now.count() <= before.count()
        || !now.target().equals(before.target())
        || !now.dimension().equals(before.dimension())) return false;
    return judged(
            opened -> {
              if (crossedBoundary(opened, before.through())) return false;
              var reduced = whole(opened, target, before, model.get()).saved();
              return reduced instanceof Complete answer && before.sameAnswer(answer);
            })
        .orElse(false);
  }

  /// A rollback removes the reversed apply's records and reopens earlier spans. If it crossed the
  /// saved boundary, the surviving index alone cannot prove that a share was absent then.
  private static boolean crossedBoundary(Store opened, long through) {
    for (var receipt : opened.receipts().tailMap(through, false).values()) {
      if (receipt.status() instanceof StoredReceipt.Status.Done
          && receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback
          && Long.parseLong(rollback.rollsBack().substring(2)) <= through) return true;
    }
    return false;
  }

  private String identity(String target) {
    return layout == null ? target : layout.scope().qualify(target);
  }

  /// A failure never exposes the candidates already judged.
  private WholeOwnership unavailable(String target, Reason reason, @Nullable Position cell) {
    return new WholeOwnership(
        new WholeOwnership.Unavailable(
            identity(target), Optional.of(dimension), reason, Optional.ofNullable(cell)),
        List.of());
  }

  /// The records map has one unretained live primary record per cell. Sort globally, since the
  /// index orders the records of each chunk separately.
  private WholeOwnership whole(
      Store opened, String target, @Nullable Complete before, @Nullable String model) {
    var candidates = new ArrayList<IndexRecord>();
    for (var record : opened.records().values()) {
      if (target.equals(opened.names().get(record.element()))) candidates.add(record);
    }
    candidates.sort(IndexRecord.ORDER);
    var result = new ArrayList<Position>(candidates.size());
    var digest = new WholeOwnership.Digest();
    for (var record : candidates) {
      var at = Coordinates.fromSync(record.position());
      var block = blocks.apply(at);
      if (block.isEmpty()) return unavailable(target, Reason.OUTSIDE_CAPTURE, at);
      var found = block.orElseThrow();
      try {
        var resolved = opened.history().resolve(record);
        if (!(resolved instanceof Outcome.Done<OwnershipHistory.Expected>(var evidence)))
          return unavailable(target, Reason.EVIDENCE, at);
        if (!(evidence instanceof Written written)
            || RecordedContent.drifted(written, found, record.position(), Map.of())) continue;
        if (before != null && addedBy(opened, record, written, before.through(), model)) continue;
        digest.add(at, new CapturedWorld.State(found.block(), found.properties()));
        result.add(at);
      } catch (EngineIoException unreadable) {
        return unavailable(target, Reason.EVIDENCE, at);
      }
    }
    long through = opened.receipts().isEmpty() ? 0 : opened.receipts().lastKey();
    return new WholeOwnership(digest.finish(identity(target), dimension, through), result);
  }

  /// A later replacement of a share already held at the boundary must still be compared.
  private static boolean addedBy(
      Store opened, IndexRecord record, Written written, long through, @Nullable String model)
      throws EngineIoException {
    if (model == null || written.source().number() <= through) return false;
    var target = Set.of(record.element());
    for (var earlier : opened.cells().getOrDefault(record.position(), List.of())) {
      if (earlier.heldBy(target)
          && earlier.since() <= through
          && (earlier.isLive() || earlier.until() > through)) return false;
    }
    return opened.history().writtenBy(record, written.source(), model);
  }

  /// What each position held before the design built there, whichever elements own it since, with
  /// no entry for a position of which the store says nothing, or empty when it cannot be judged.
  public Optional<Map<Position, BlockState>> firstBlocks(Collection<Position> positions) {
    return judged(opened -> first(opened, positions));
  }

  /// Whether each cell still has the first block it was said to have. A cell that is still owned
  /// has to be given it again. One that no element owns any more has to hold it, as after a plan
  /// that put the ground back. Empty when the store cannot be judged.
  public Optional<Boolean> stillFirst(Map<Position, BlockState> told) {
    return judged(opened -> confirm(opened, told));
  }

  /// A judgment of the opened store, which reads requests and plans as it goes.
  @FunctionalInterface
  private interface Judgment<T> {
    /// What the judgment makes of the store.
    T of(Store opened) throws EngineIoException;
  }

  /// Opens the store at the first judgment. A file that cannot be read fails this judgment alone.
  private <T> Optional<T> judged(Judgment<T> judgment) {
    try {
      if (!opened) {
        opened = true;
        store = open();
      }
      return store == null ? Optional.empty() : Optional.of(judgment.of(store));
    } catch (EngineIoException unreadable) {
      return Optional.empty();
    }
  }

  /// What the first question reads: the records an answer of an element can rest on, by cell, every
  /// record of each cell, the receipts, the history that accounts for the records and the names of
  /// the elements.
  private record Store(
      Map<org.assemblyengine.sync.protocol.Position, IndexRecord> records,
      Map<org.assemblyengine.sync.protocol.Position, List<IndexRecord>> cells,
      NavigableMap<Long, StoredReceipt> receipts,
      Map<Integer, String> names,
      OwnershipHistory history) {}

  /// Nothing when a receipt is not merged, since the index then does not say what the cells hold,
  /// or when a store is refused.
  private @Nullable Store open() throws EngineIoException {
    var receipts = reads.receipts().orElse(null);
    if (receipts == null || receipts.stream().anyMatch(RecordedContent::unmerged)) {
      return null;
    }
    var view = reads.index(receipts, dimension).orElse(null);
    if (view == null) {
      return null;
    }

    var names = new LinkedHashMap<Integer, String>();
    for (String local : elements) {
      Integer id = view.manifest().elements().get(identity(local));
      if (id != null) names.put(id, local);
    }
    var records = new LinkedHashMap<org.assemblyengine.sync.protocol.Position, IndexRecord>();
    var byCell = new LinkedHashMap<org.assemblyengine.sync.protocol.Position, List<IndexRecord>>();
    for (List<IndexRecord> chunk : view.chunks().values()) {
      ScopedClaims claims = ScopedClaims.in(chunk, view.scopedRoles());
      for (IndexRecord record : chunk) {
        if (!cells.test(Coordinates.fromSync(record.position()))) continue;
        byCell.computeIfAbsent(record.position(), _ -> new ArrayList<>()).add(record);
        if (record.isLive() && names.containsKey(record.element()) && !claims.retains(record)) {
          records.put(record.position(), record);
        }
      }
    }

    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var accounts = new OwnershipHistory(history, view, byNumber, dimension);
    // Each request is read once and keeps the cells named by then, so every record of an owned cell
    // is named before the first judgment.
    accounts.covering(
        byCell.values().stream().filter(ElementWrites::owned).flatMap(List::stream).toList());
    return new Store(records, byCell, byNumber, names, accounts);
  }

  private static boolean owned(List<IndexRecord> records) {
    return records.stream().anyMatch(IndexRecord::isLive);
  }

  /// The cells that have a live record, whose run starts with a write that found no block entity,
  /// and that still hold what the last write of the run left.
  private Map<Position, BlockState> first(Store opened, Collection<Position> positions)
      throws EngineIoException {
    var first = new LinkedHashMap<Position, BlockState>();
    for (Position at : positions) {
      var records = opened.cells().get(Coordinates.toSync(at));
      if (records == null || !owned(records)) continue;
      var start = CellRun.of(records, opened.history()).orElse(null);
      if (start == null || !(start.first() instanceof Content.Plain plain)) continue;
      if (holds(at, start.last())) {
        first.put(at, new BlockState(plain.block(), plain.properties()));
      }
    }
    return first;
  }

  /// Whether the cell of the snapshot holds what the write left.
  private boolean holds(Position at, Written written) {
    var sync = Coordinates.toSync(at);
    return blocks
        .apply(at)
        .filter(found -> !RecordedContent.drifted(written, found, sync, Map.of()))
        .isPresent();
  }

  /// As [#stillFirst] says, with the store open.
  private boolean confirm(Store opened, Map<Position, BlockState> told) throws EngineIoException {
    var now = first(opened, told.keySet());
    for (var cell : told.entrySet()) {
      var records = opened.cells().getOrDefault(Coordinates.toSync(cell.getKey()), List.of());
      boolean same =
          owned(records)
              ? cell.getValue().equals(now.get(cell.getKey()))
              : givenBack(opened, records, cell.getKey(), cell.getValue());
      if (!same) return false;
    }
    return true;
  }

  /// Whether a cell that no element owns holds the block, compared under the masks of the request
  /// that ended its last record, or exactly where the index keeps none.
  private boolean givenBack(Store opened, List<IndexRecord> records, Position at, BlockState first)
      throws EngineIoException {
    long ended = records.stream().mapToLong(IndexRecord::until).max().orElse(0);
    Equality masks =
        ended == 0
            ? new Equality(Map.of())
            : opened.history().equality(OwnershipHistory.receipt(opened.receipts(), ended));
    var block = new Content.Plain(first.block(), first.properties());
    return blocks
        .apply(at)
        .filter(
            found -> found instanceof Content.Plain && ContentEquality.equal(masks, found, block))
        .isPresent();
  }

  /// The records of the positions that the history accounts for as written, and whose cells still
  /// hold what was written.
  private Map<Position, String> judge(Store opened, Collection<Position> positions)
      throws EngineIoException {
    var asked = new ArrayList<IndexRecord>();
    for (Position at : positions) {
      IndexRecord record = opened.records().get(Coordinates.toSync(at));
      if (record != null) asked.add(record);
    }

    var writers = new LinkedHashMap<Position, String>();
    opened
        .history()
        .established(asked)
        .forEach((record, evidence) -> {
          if (!(evidence instanceof Written written)) return;
          Position at = Coordinates.fromSync(record.position());
          if (holds(at, written)) writers.put(at, opened.names().get(record.element()));
        });
    return writers;
  }
}
