package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.OwnershipHistory.receipt;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.OwnershipHistory.Confirmed;
import org.assemblyengine.engine.apply.OwnershipHistory.Expected;
import org.assemblyengine.engine.apply.OwnershipHistory.Written;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;

/// `ae index diff` and `ae index accept-drift` below the command line: judges whether the live
/// records of the ownership index hold, in a stored snapshot, the content their receipts left, from
/// the receipt store, the whole index, the plans of `.ae/plans/` and the snapshot. A written share
/// keeps its write's masks across releases. An adopted share uses the masks of the latest
/// successful write at the cell before confirmation, or exact equality if there is none. It sends
/// no request and loads no extension code, and the diff writes nothing.
public final class DriftJudge {
  private static final Equality EXACT = new Equality(Map.of());

  private final Path site;

  /// A judge of the index of the site in the directory.
  public DriftJudge(Path site) {
    this.site = Objects.requireNonNull(site, "site");
  }

  /// A live record the judgment read, with the path of its chunk file.
  record Read(String path, IndexRecord record) {}

  /// A read live record whose cell the snapshot gives other content than its expected content, with
  /// the id of its `since` receipt.
  record Drift(Read read, String since, Content expected, Content found) {}

  /// The judgment found the drifted records.
  ///
  /// @param receipts the receipts of the store
  /// @param view the whole index
  /// @param digest the 64 hexadecimal digits of the content hash of the selected stored snapshot or
  ///   manifest
  /// @param path the selected file, relative to the site
  /// @param snapshot the stored snapshot, or the manifest with its tiles
  /// @param drifted the drifted records, in code point order of the paths of their chunk files and
  ///   then in file order
  /// @param read the count of live records read
  /// @param unread the count of live records not read
  record Judged(
      List<StoredReceipt> receipts,
      IndexView view,
      String digest,
      String path,
      SnapshotTiles snapshot,
      List<Drift> drifted,
      long read,
      long unread) {}

  /// The cells of the records that hold, in the snapshot, what the record's receipt left, judged as
  /// [#diff] judges them. A record that cannot be judged gives no cell: every record while a
  /// receipt is not merged into the index, one a later scoped claim retains, and one whose receipts
  /// or plan do not account for it. It takes no lock and writes nothing.
  ///
  /// @param receipts the receipts of the store
  /// @param view the index the records were read from, with their chunks
  /// @param records live records of cells in the snapshot's dimension
  /// @throws EngineIoException when a request or a plan of a receipt cannot be read
  public Set<Position> asLeft(
      List<StoredReceipt> receipts,
      IndexView view,
      SnapshotTiles snapshot,
      List<IndexRecord> records)
      throws EngineIoException {
    if (records.isEmpty() || receipts.stream().anyMatch(DriftJudge::unmerged)) {
      return Set.of();
    }

    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var store = new ReceiptStore(site);
    var history = new OwnershipHistory(site, store, view, byNumber, snapshot.dimension());
    Map<IndexRecord, Expected> expected =
        history.established(unretained(view, records, snapshot.dimension()));
    var adoptionMasks =
        confirmationMasks(
            store::walk, byNumber, confirmationPositions(expected), snapshot.dimension());

    var cells = WorldFaults.view(snapshot);
    var held = new LinkedHashSet<Position>();
    expected.forEach((record, want) -> {
      Position at = record.position();
      Optional<Content> found = cells.contentAt(Coordinates.fromSync(at));
      if (found.filter(content -> !drifted(want, content, at, adoptionMasks)).isPresent()) {
        held.add(at);
      }
    });
    return held;
  }

  /// The records that no later scoped claim retains, which are those that say what a cell holds.
  private static List<IndexRecord> unretained(
      IndexView view, List<IndexRecord> records, String dimension) {
    Set<Integer> scoped = view.scopedRoles();
    var claims = new LinkedHashMap<Chunk, ScopedClaims>();
    return records.stream()
        .filter(record ->
            !claims
                .computeIfAbsent(
                    Chunk.of(dimension, record.position()),
                    chunk -> ScopedClaims.in(view.records(chunk), scoped))
                .retains(record))
        .toList();
  }

  /// Whether the index does not show yet what the receipt did to the world.
  static boolean unmerged(StoredReceipt receipt) {
    return receipt.indexAfter().isEmpty()
        && (receipt.status() instanceof StoredReceipt.Status.Prepared
            || receipt.status() instanceof StoredReceipt.Status.Done);
  }

  /// Answers whether the index has drift against the stored snapshot the prefix names. It takes no
  /// lock and writes nothing, so a pending change stops it.
  ///
  /// @throws EngineIoException when a file of the site cannot be read or the stored snapshots
  ///   cannot be listed or read
  public DiffOutcome diff(DigestPrefix prefix) throws EngineIoException {
    var store = new ReceiptStore(site);
    Outcome<Judged> judgment =
        switch (store.checked()) {
          case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
          case Outcome.Done<List<StoredReceipt>> read -> judge(store, read.value(), prefix);
        };

    return switch (judgment) {
      // Every refusal that reaches this point carries exactly one finding.
      case Outcome.Refused<Judged> refused ->
          new DiffOutcome.NotChecked(refused.findings().getFirst());
      case Outcome.Done<Judged> done -> verdict(done.value(), prefix);
    };
  }

  /// A drift outranks unread records, and without one an unread record leaves the index unchecked.
  private static DiffOutcome verdict(Judged judged, DigestPrefix prefix) {
    if (!judged.drifted().isEmpty()) {
      // Receipt ids have 12 digits each, so their code point order is the order of their numbers.
      var receipts = new TreeSet<String>(CodePointOrder.INSTANCE);
      judged.drifted().forEach(drift -> receipts.add(drift.since()));
      return new DiffOutcome.Drifted(
          judged.drifted().size(), judged.read(), List.copyOf(receipts), judged.unread());
    }
    if (judged.unread() > 0) {
      var place = new Place.WholeFile(judged.path());
      return new DiffOutcome.NotChecked(
          new Finding.Named(Code.INDEX_DRIFT, Cause.UNREAD_RECORDS, place, prefix.digits()));
    }
    return new DiffOutcome.Agrees(judged.read());
  }

  /// Retires the drifted records against the stored snapshot the prefix names and keeps their
  /// evidence in a new acceptance file. The lock is held from before the store is read until the
  /// change is made, so no merge or unmerge changes either in between.
  ///
  /// @throws EngineIoException when a file of the site cannot be read or written or the stored
  ///   snapshots cannot be listed or read
  public Outcome<DriftAccepted> accept(DigestPrefix prefix) throws EngineIoException {
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      var store = new ReceiptStore(site);
      return switch (IndexFiles.settled(lock, site, store)) {
        case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
        case Outcome.Done<List<StoredReceipt>> settled ->
            switch (judge(store, settled.value(), prefix)) {
              case Outcome.Refused<Judged> refused -> refused.refusedAs();
              case Outcome.Done<Judged> done -> retire(lock, store, done.value());
            };
      };
    }
  }

  /// Makes the change that retires the drifted records, or none when no record drifted.
  private Outcome<DriftAccepted> retire(IndexFiles.Lock lock, ReceiptStore store, Judged judged)
      throws EngineIoException {
    if (judged.drifted().isEmpty()) {
      return new Outcome.Done<>(new DriftAccepted(0, Optional.empty()));
    }

    IndexView view = judged.view();
    var retired = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (Drift drift : judged.drifted()) {
      retired
          .computeIfAbsent(drift.read().path(), _ -> new ArrayList<>())
          .add(drift.read().record());
    }

    IndexChange change = IndexChange.accept(view, retired);
    long number = view.acceptances().size() + 1L;
    var acceptance =
        new IndexAcceptance(
            Fingerprint.of(change.manifest().bytes()).text(),
            judged.snapshot().dimension(),
            view.manifest().receipt(),
            accepted(view, judged.drifted()),
            "sha256:" + judged.digest(),
            judged.snapshot().tick());

    IndexFiles.accept(
        lock, site, store, judged.receipts(), change, IndexAcceptance.path(number), acceptance);

    return new Outcome.Done<>(
        new DriftAccepted(judged.drifted().size(), Optional.of(IndexAcceptance.id(number))));
  }

  /// The drifted records by the names the manifest gives their ids.
  private static List<IndexAcceptance.Accepted> accepted(IndexView view, List<Drift> drifted) {
    var elements = new TreeMap<Integer, String>();
    view.manifest().elements().forEach((name, id) -> elements.put(id, name));
    var roles = new TreeMap<Integer, String>();
    view.manifest().roles().forEach((name, role) -> roles.put(role.id(), name));

    var records = new ArrayList<IndexAcceptance.Accepted>(drifted.size());
    for (Drift drift : drifted) {
      IndexRecord record = drift.read().record();
      var coOwners = new ArrayList<String>(record.coOwners().size());
      for (Integer coOwner : record.coOwners()) {
        coOwners.add(named(elements, coOwner));
      }

      records.add(
          new IndexAcceptance.Accepted(
              record.position(),
              coOwners,
              named(elements, record.element()),
              drift.expected(),
              drift.found(),
              named(roles, record.role()),
              drift.since()));
    }

    return records;
  }

  /// The name the manifest gives the id, which the index reader checked it gives each id a record
  /// names.
  private static String named(Map<Integer, String> names, int id) {
    String name = names.get(id);
    if (name == null) {
      throw new EngineFault("index-ids-are-in-the-manifest", "no name has the id " + id);
    }
    return name;
  }

  /// Judges the index against the snapshot, from a store the reader accepted. It reads in this
  /// order: the whole index, then the receipts for one the index does not show yet, then the
  /// snapshot, then the cells.
  private Outcome<Judged> judge(
      ReceiptStore store, List<StoredReceipt> receipts, DigestPrefix prefix)
      throws EngineIoException {
    return switch (IndexReader.whole(site, receipts)) {
      case Reading.Refused<IndexView> refused ->
          new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
      case Reading.Accepted<IndexView> accepted ->
          reconciled(store, receipts, accepted.value(), prefix);
    };
  }

  /// Stops on a receipt the index does not show yet, then reads the snapshot.
  private Outcome<Judged> reconciled(
      ReceiptStore store, List<StoredReceipt> receipts, IndexView view, DigestPrefix prefix)
      throws EngineIoException {
    // The receipts are in the order of their ids, so the first is the lowest.
    Optional<StoredReceipt> unreconciled =
        receipts.stream().filter(DriftJudge::unmerged).findFirst();
    if (unreconciled.isPresent()) {
      return drift(Cause.UNRECONCILED, unreconciled.get().id());
    }

    return switch (new SnapshotStore(site).loadSnapshot(prefix)) {
      case Outcome.Refused<SnapshotLoad> unusable -> unusable.refusedAs();
      case Outcome.Done<SnapshotLoad> loaded -> compare(store, receipts, view, loaded.value());
    };
  }

  /// Establish coverage and timing before reading receipt evidence. Refused history takes
  /// precedence over the lookup of adoption masks or any difference in the snapshot.
  private Outcome<Judged> compare(
      ReceiptStore store, List<StoredReceipt> receipts, IndexView view, SnapshotLoad loaded)
      throws EngineIoException {
    SnapshotTiles snapshot = loaded.snapshot();
    var cells = WorldFaults.view(snapshot);
    Coverage coverage = coverage(view, cells, snapshot.dimension());
    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    var liveSince = new TreeSet<Long>();
    coverage.read().forEach(read -> liveSince.add(read.record().since()));
    Optional<StoredReceipt> early = earlyReceipt(receipts, byNumber, liveSince, snapshot.tick());
    if (early.isPresent()) {
      return drift(Cause.EARLY_SNAPSHOT, early.get().id());
    }

    var history = new OwnershipHistory(site, store, view, byNumber, snapshot.dimension());
    var covered = coverage.read().stream().map(Read::record).toList();
    return switch (history.expected(covered)) {
      case Outcome.Refused<Map<IndexRecord, Expected>> refused -> refused.refusedAs();
      case Outcome.Done<Map<IndexRecord, Expected>>(var expected) -> {
        Optional<StoredReceipt> earlySource = earlySource(expected, snapshot.tick());
        if (earlySource.isPresent()) {
          yield drift(Cause.EARLY_SNAPSHOT, earlySource.get().id());
        }
        var adoptionMasks =
            confirmationMasks(
                store::walk, byNumber, confirmationPositions(expected), snapshot.dimension());
        yield new Outcome.Done<>(
            new Judged(
                receipts,
                view,
                loaded.digest(),
                loaded.path(),
                snapshot,
                differences(coverage.read(), cells, byNumber, expected, adoptionMasks),
                coverage.read().size(),
                coverage.unread()));
      }
    };
  }

  /// Coverage measures the live records eligible for drift judgment.
  private record Coverage(List<Read> read, long unread) {}

  /// Visit the records in index order so differences and acceptance evidence use that order, even
  /// though receipt evidence is read in receipt order.
  private static Coverage coverage(IndexView view, SnapshotView cells, String dimension) {
    var read = new ArrayList<Read>();
    long unread = 0;
    Set<Integer> scoped = view.scopedRoles();
    for (var chunk : view.chunks().entrySet()) {
      boolean sameDimension =
          Chunk.parse(chunk.getKey())
              .orElseThrow(() -> new EngineFault("index-paths-are-chunks", chunk.getKey()))
              .dimension()
              .equals(dimension);

      ScopedClaims claims = ScopedClaims.in(chunk.getValue(), scoped);
      for (IndexRecord record : chunk.getValue()) {
        if (!record.isLive() || claims.retains(record)) {
          continue;
        }

        var at = Coordinates.fromSync(record.position());
        if (sameDimension && cells.knows(new Box(at, at))) {
          read.add(new Read(chunk.getKey(), record));
        } else {
          unread++;
        }
      }
    }
    return new Coverage(read, unread);
  }

  /// A merged rollback can make the snapshot stale even when no surviving record names it.
  private static Optional<StoredReceipt> earlyReceipt(
      List<StoredReceipt> receipts,
      Map<Long, StoredReceipt> byNumber,
      SortedSet<Long> since,
      long tick) {
    var early = new TreeSet<Long>();
    for (long number : since) {
      if (finishedBy(receipt(byNumber, number), tick)) {
        early.add(number);
      }
    }
    for (StoredReceipt receipt : receipts) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback
          && receipt.indexAfter().isPresent()
          && finishedBy(receipt, tick)) {
        early.add(receipt.number());
      }
    }

    return early.isEmpty() ? Optional.empty() : Optional.of(receipt(byNumber, early.first()));
  }

  /// An index-only release cannot make a snapshot eligible to judge an inherited write.
  private static Optional<StoredReceipt> earlySource(
      Map<IndexRecord, Expected> expected, long tick) {
    return expected.entrySet().stream()
        .filter(entry -> entry.getKey().since() != entry.getValue().source().number())
        .map(entry -> entry.getValue().source())
        .distinct()
        .filter(source -> finishedBy(source, tick))
        .min(Comparator.comparingLong(StoredReceipt::number));
  }

  /// A later release does not move the boundary for finding a confirmed cell's last write.
  private static Map<Long, Set<Position>> confirmationPositions(
      Map<IndexRecord, Expected> expected) {
    var positions = new LinkedHashMap<Long, Set<Position>>();
    expected.forEach((record, content) -> {
      if (content instanceof Confirmed confirmed) {
        positions
            .computeIfAbsent(confirmed.source().number(), _ -> new LinkedHashSet<>())
            .add(record.position());
      }
    });
    return positions;
  }

  /// Compare in coverage order, which is also the order the acceptance file requires.
  private static List<Drift> differences(
      List<Read> read,
      SnapshotView cells,
      Map<Long, StoredReceipt> receipts,
      Map<IndexRecord, Expected> expected,
      Map<Long, Map<Position, Equality>> adoptionMasks) {
    var differences = new ArrayList<Drift>();
    for (Read each : read) {
      IndexRecord record = each.record();
      Expected want = Objects.requireNonNull(expected.get(record), "each read record's content");
      Content found = cells.contentAt(Coordinates.fromSync(record.position())).orElseThrow();
      if (drifted(want, found, record.position(), adoptionMasks)) {
        differences.add(
            new Drift(each, receipt(receipts, record.since()).id(), want.content(), found));
      }
    }
    return differences;
  }

  /// A written share's equality is already established. Only an adoption uses historical masks.
  static boolean drifted(
      Expected expected,
      Content found,
      Position at,
      Map<Long, Map<Position, Equality>> adoptionMasks) {
    Equality equality =
        switch (expected) {
          case Written written -> written.equality();
          case Confirmed confirmed ->
              adoptionMasks
                  .getOrDefault(confirmed.source().number(), Map.of())
                  .getOrDefault(at, EXACT);
        };
    return !ContentEquality.equal(equality, found, expected.content());
  }

  /// Walks the cells of the request of a receipt, as [ReceiptStore#walk] does.
  @FunctionalInterface
  interface Walk {
    /// Gives each cell of the receipt's request to `cells`, and says which dimension they are in
    /// and which masks the request has.
    ReceiptStore.Walked cells(StoredReceipt receipt, Consumer<Cell> cells) throws EngineIoException;
  }

  /// For each confirmation, find the latest done request that wrote the cell in its dimension
  /// before adoption. A confirmation with no such write has no entry and is compared exactly.
  static Map<Long, Map<Position, Equality>> confirmationMasks(
      Walk walk,
      NavigableMap<Long, StoredReceipt> byNumber,
      Map<Long, Set<Position>> confirmations,
      String dimension)
      throws EngineIoException {
    if (confirmations.isEmpty()) {
      return Map.of();
    }
    var unmatched = new TreeMap<Long, Set<Position>>();
    confirmations.forEach((confirmedAt, at) -> unmatched.put(confirmedAt, new LinkedHashSet<>(at)));
    var masks = new TreeMap<Long, Map<Position, Equality>>();

    for (StoredReceipt receipt :
        byNumber.headMap(unmatched.lastKey(), false).descendingMap().values()) {
      if (receipt.indexOnly() || !(receipt.status() instanceof StoredReceipt.Status.Done)) {
        continue;
      }
      var later = unmatched.tailMap(receipt.number(), false);
      var wanted = new LinkedHashSet<Position>();
      later.values().forEach(wanted::addAll);
      if (wanted.isEmpty()) {
        continue;
      }

      var hit = new LinkedHashSet<Position>();
      ReceiptStore.Walked walked =
          walk.cells(
              receipt,
              cell -> {
                if (wanted.contains(cell.at())) {
                  hit.add(cell.at());
                }
              });
      if (!walked.dimension().equals(dimension)) {
        continue;
      }

      var equality = new Equality(walked.masks());
      for (var entry : later.entrySet()) {
        var matched = new LinkedHashSet<>(entry.getValue());
        matched.retainAll(hit);
        matched.forEach(at ->
            masks.computeIfAbsent(entry.getKey(), _ -> new LinkedHashMap<>()).put(at, equality));
        entry.getValue().removeAll(matched);
      }
    }

    return masks;
  }

  /// Whether the snapshot's tick is at most the game time of the tick in which the receipt's
  /// transaction reached `done`. The reader accepts a receipt with `index` only when it is `done`,
  /// or `rolled_back` after it was. An index-only receipt sent no transaction, so it never finished
  /// at a tick a snapshot could precede.
  private static boolean finishedBy(StoredReceipt receipt, long snapshotTick) {
    if (receipt.indexOnly()) {
      return false;
    }

    Optional<TransactionState> result =
        switch (receipt.status()) {
          case StoredReceipt.Status.Done done -> done.result();
          case StoredReceipt.Status.RolledBack rolledBack -> rolledBack.result();
          case StoredReceipt.Status.Prepared _,
              StoredReceipt.Status.Failed _,
              StoredReceipt.Status.FailedUnanswered _ ->
              Optional.empty();
        };

    return result
        .flatMap(state ->
            state.progress() instanceof Progress.Done ended
                ? Optional.of(ended.finishedTick())
                : Optional.empty())
        .map(finishedTick -> snapshotTick <= finishedTick)
        .orElseThrow(() ->
            new EngineFault(
                "index-receipts-finished", receipt.id() + " has no finished_tick in its result"));
  }

  /// A stop with `AE5005`, named by the receipt and placed at its directory.
  static <T> Outcome<T> drift(Cause cause, String receiptId) {
    var place = new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receiptId);
    return new Outcome.Refused<>(
        List.of(new Finding.Named(Code.INDEX_DRIFT, cause, place, receiptId)));
  }
}
