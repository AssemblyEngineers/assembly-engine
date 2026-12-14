package org.assemblyengine.engine.apply;

import java.nio.file.Path;
import java.util.ArrayList;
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
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DiffOutcome;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.DriftAccepted;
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
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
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
/// the receipt store, the whole index, the plans of `.ae/plans/` and the snapshot. Content is equal
/// under the masks of the request that last wrote the cell, so a property the game owns is no
/// drift. It sends no request and loads no extension code, and the diff writes nothing.
public final class DriftJudge {
  /// The equality of a record that no request wrote: the masks are empty, so it is exact.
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
        receipts.stream()
            .filter(receipt ->
                receipt.indexAfter().isEmpty()
                    && (receipt.status() instanceof StoredReceipt.Status.Prepared
                        || receipt.status() instanceof StoredReceipt.Status.Done))
            .findFirst();
    if (unreconciled.isPresent()) {
      return drift(Cause.UNRECONCILED, unreconciled.get().id());
    }

    return switch (new SnapshotStore(site).loadSnapshot(prefix)) {
      case Outcome.Refused<SnapshotLoad> unusable -> unusable.refusedAs();
      case Outcome.Done<SnapshotLoad> loaded -> compare(store, receipts, view, loaded.value());
    };
  }

  /// Establish coverage and timing before reading receipt evidence. The first refusal from expected
  /// content takes precedence over mask lookup or any difference in the snapshot.
  private Outcome<Judged> compare(
      ReceiptStore store, List<StoredReceipt> receipts, IndexView view, SnapshotLoad loaded)
      throws EngineIoException {
    SnapshotTiles snapshot = loaded.snapshot();
    var cells = WorldFaults.view(snapshot);
    Coverage coverage = coverage(view, cells, snapshot.dimension());
    var byNumber = new TreeMap<Long, StoredReceipt>();
    receipts.forEach(receipt -> byNumber.put(receipt.number(), receipt));
    NavigableMap<Long, Set<Position>> positions = positionsByReceipt(coverage.read());

    Optional<StoredReceipt> early =
        earlyReceipt(receipts, byNumber, positions.navigableKeySet(), snapshot.tick());
    if (early.isPresent()) {
      return drift(Cause.EARLY_SNAPSHOT, early.get().id());
    }

    return switch (expectedByReceipt(store, byNumber, positions)) {
      case Outcome.Refused<Map<Long, Map<Position, Content>>> refused -> refused.refusedAs();
      case Outcome.Done<Map<Long, Map<Position, Content>>> expected -> {
        var evidence =
            new ReceiptEvidence(
                byNumber,
                expected.value(),
                judgingMasks(store::walk, byNumber, positions, snapshot.dimension()));
        yield new Outcome.Done<>(
            new Judged(
                receipts,
                view,
                loaded.digest(),
                loaded.path(),
                snapshot,
                evidence.differences(coverage.read(), cells),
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

  /// Expected content is read by ascending receipt number so the oldest refusal wins.
  private static NavigableMap<Long, Set<Position>> positionsByReceipt(List<Read> read) {
    var positions = new TreeMap<Long, Set<Position>>();
    read.forEach(each ->
        positions
            .computeIfAbsent(each.record().since(), _ -> new LinkedHashSet<>())
            .add(each.record().position()));
    return positions;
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

  /// A refusal to establish the content at any covered position stops the whole judgment.
  private Outcome<Map<Long, Map<Position, Content>>> expectedByReceipt(
      ReceiptStore store,
      Map<Long, StoredReceipt> byNumber,
      NavigableMap<Long, Set<Position>> positions)
      throws EngineIoException {
    var expected = new TreeMap<Long, Map<Position, Content>>();
    for (var entry : positions.entrySet()) {
      StoredReceipt since = receipt(byNumber, entry.getKey());
      switch (expected(store, since, entry.getValue())) {
        case Outcome.Refused<Map<Position, Content>> refused -> {
          return refused.refusedAs();
        }
        case Outcome.Done<Map<Position, Content>> left ->
            expected.put(entry.getKey(), left.value());
      }
    }
    return new Outcome.Done<>(expected);
  }

  /// The receipt supplying expected content may differ from the one supplying its equality mask,
  /// for example when an apply adopts a cell that an earlier receipt wrote.
  private record ReceiptEvidence(
      Map<Long, StoredReceipt> receipts,
      Map<Long, Map<Position, Content>> expected,
      Map<Long, Map<Position, Equality>> judging) {
    /// Compare in coverage order, which is also the order the acceptance file requires.
    List<Drift> differences(List<Read> read, SnapshotView cells) {
      var differences = new ArrayList<Drift>();
      for (Read each : read) {
        IndexRecord record = each.record();
        Map<Position, Content> left =
            Objects.requireNonNull(expected.get(record.since()), "each read record's receipt");
        Content want = Objects.requireNonNull(left.get(record.position()), "each record's content");
        Content found = cells.contentAt(Coordinates.fromSync(record.position())).orElseThrow();
        if (drifted(judging, record, found, want)) {
          differences.add(new Drift(each, receipt(receipts, record.since()).id(), want, found));
        }
      }
      return differences;
    }
  }

  /// Whether the record has drifted: the content the snapshot gives its cell is not equal to the
  /// content its receipt left there under the equality the record is judged by.
  static boolean drifted(
      Map<Long, Map<Position, Equality>> judging, IndexRecord record, Content found, Content want) {
    Equality equality =
        judging.getOrDefault(record.since(), Map.of()).getOrDefault(record.position(), EXACT);

    return !ContentEquality.equal(equality, found, want);
  }

  /// Walks the cells of the request of a receipt, as [ReceiptStore#walk] does.
  @FunctionalInterface
  interface Walk {
    /// Gives each cell of the receipt's request to `cells`, and says which dimension they are in
    /// and which masks the request has.
    ReceiptStore.Walked cells(StoredReceipt receipt, Consumer<Cell> cells) throws EngineIoException;
  }

  /// The equality each read record is judged by, by the record's `since` and then its position. A
  /// record is judged under the masks of the request of the receipt its content last came from: the
  /// one of the highest number not above its `since` that is `done` and whose request has a cell at
  /// the record's position. A failed receipt is passed over, since its cells did not land as a done
  /// transaction. A record that no such request wrote has no entry here, so it is compared exactly.
  static Map<Long, Map<Position, Equality>> judgingMasks(
      Walk walk,
      NavigableMap<Long, StoredReceipt> byNumber,
      Map<Long, Set<Position>> positions,
      String dimension)
      throws EngineIoException {
    // The positions of the read records no request has been matched to, by `since`.
    var unmatched = new TreeMap<Long, Set<Position>>();
    positions.forEach((since, at) -> unmatched.put(since, new LinkedHashSet<>(at)));
    var judging = new TreeMap<Long, Map<Position, Equality>>();

    for (StoredReceipt receipt : byNumber.descendingMap().values()) {
      var wanted = new LinkedHashSet<Position>();
      unmatched.tailMap(receipt.number(), true).values().forEach(wanted::addAll);
      if (wanted.isEmpty()
          || receipt.indexOnly()
          || !(receipt.status() instanceof StoredReceipt.Status.Done)) {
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
      for (var entry : unmatched.tailMap(receipt.number(), true).entrySet()) {
        var matched = new LinkedHashSet<>(entry.getValue());
        matched.retainAll(hit);
        matched.forEach(at ->
            judging.computeIfAbsent(entry.getKey(), _ -> new LinkedHashMap<>()).put(at, equality));
        entry.getValue().removeAll(matched);
      }
    }

    return judging;
  }

  /// The content the receipt left at each position: the `write` of the cell of its request there,
  /// or else the `from` of the `confirm` cell of its plan there. Refused with the plan's own
  /// finding when the plan is needed and cannot be read, and with `wrong_plan` when a position has
  /// neither.
  private Outcome<Map<Position, Content>> expected(
      ReceiptStore store, StoredReceipt receipt, Set<Position> positions) throws EngineIoException {
    var left = new LinkedHashMap<Position, Content>();
    store.walk(
        receipt,
        cell -> {
          if (positions.contains(cell.at())) {
            left.putIfAbsent(cell.at(), cell.write());
          }
        });

    if (left.size() == positions.size()) {
      return new Outcome.Done<>(left);
    }

    return switch (PlanReader.read(site, receipt.planId())) {
      case Reading.Refused(var refused) ->
          new Outcome.Refused<>(List.of(PlanReader.unreadable(receipt.planId(), refused.cause())));
      case Reading.Accepted(var plan) -> confirmed(receipt, positions, left, plan);
    };
  }

  /// Completes what the receipt left with the `from` of the plan's `confirm` cells, or refuses with
  /// `wrong_plan` when a position is still missing.
  private static Outcome<Map<Position, Content>> confirmed(
      StoredReceipt receipt,
      Set<Position> positions,
      Map<Position, Content> left,
      PlanReading.Accepted plan) {
    for (PlanReading.Confirm confirm : plan.cells().confirms()) {
      if (positions.contains(confirm.at())) {
        left.putIfAbsent(confirm.at(), confirm.from());
      }
    }

    return left.size() == positions.size()
        ? new Outcome.Done<>(left)
        : drift(Cause.WRONG_PLAN, receipt.id());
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

  /// The receipt of the store with the number, which the index reader checked each record names.
  private static StoredReceipt receipt(Map<Long, StoredReceipt> byNumber, long number) {
    StoredReceipt receipt = byNumber.get(number);
    if (receipt == null) {
      throw new EngineFault(
          "index-records-name-stored-receipts", "receipt " + number + " is not in the store");
    }
    return receipt;
  }

  /// A stop with `AE5005`, named by the receipt and placed at its directory.
  private static <T> Outcome<T> drift(Cause cause, String receiptId) {
    var place = new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receiptId);
    return new Outcome.Refused<>(
        List.of(new Finding.Named(Code.INDEX_DRIFT, cause, place, receiptId)));
  }
}
