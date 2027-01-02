package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.ownership.OwnershipHistory.receipt;
import static org.assemblyengine.engine.ownership.RecordedContent.finishedBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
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
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.OwnershipHistory;
import org.assemblyengine.engine.ownership.OwnershipHistory.Expected;
import org.assemblyengine.engine.ownership.RecordedContent;
import org.assemblyengine.engine.ownership.ScopedClaims;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
import org.assemblyengine.engine.plan.cells.SharedDrift;
import org.assemblyengine.engine.plan.compose.PlanCell.Air;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.jspecify.annotations.Nullable;

/// `ae index diff` and `ae index accept-drift` below the command line: judges whether the live
/// records of the ownership index hold, in a stored snapshot, the content their receipts left, from
/// the receipt store, the whole index, the plans of `.ae/plans/` and the snapshot. A written share
/// keeps its write's masks across releases. An adopted share uses the masks of the latest
/// successful write at the cell before confirmation, or exact equality if there is none. It sends
/// no request and loads no extension code, and the diff writes nothing.
public final class DriftJudge {
  private final Path site;
  private final ApplyHistory history;

  /// A judge of the index of the site in the directory.
  public DriftJudge(Path site) {
    this.site = Objects.requireNonNull(site, "site");
    history = new ApplyHistory(site);
  }

  /// Judges the selected world's index against its shared snapshot store.
  public DriftJudge(WorldView layout) {
    site = layout.root();
    history = new ApplyHistory(layout);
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
    var store = history.receipts();
    Outcome<Judged> judgment =
        switch (store.checked()) {
          case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
          case Outcome.Done<List<StoredReceipt>> read -> judge(store, read.value(), prefix);
        };

    return switch (judgment) {
      // Every refusal that reaches this point carries exactly one finding.
      case Outcome.Refused<Judged> refused ->
          new DiffOutcome.NotChecked(refused.findings().getFirst());
      case Outcome.Done<Judged> done -> verdict(done.value(), prefix, List.of());
    };
  }

  /// A drift outranks unread records, and without one an unread record leaves the index unchecked.
  private static DiffOutcome verdict(
      Judged judged, DigestPrefix prefix, List<DiffOutcome.Cell> records) {
    if (!judged.drifted().isEmpty()) {
      // Receipt ids have 12 digits each, so their code point order is the order of their numbers.
      var receipts = new TreeSet<String>(CodePointOrder.INSTANCE);
      judged.drifted().forEach(drift -> receipts.add(drift.since()));
      return new DiffOutcome.Drifted(
          judged.drifted().size(), judged.read(), List.copyOf(receipts), judged.unread(), records);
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
    try (IndexFiles.Lock lock = history.lock()) {
      var pending = history.unsettled();
      if (pending.isPresent()) return new Outcome.Refused<>(List.of(pending.orElseThrow()));
      var store = history.receipts();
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

  /// Read the same complete history as acceptance without taking a lock or starting recovery.
  public static DiffOutcome diffShared(OpenedWorld world, DigestPrefix prefix)
      throws EngineIoException {
    return switch (judgeShared(world, prefix, null)) {
      case Outcome.Refused<SharedJudgment> refused ->
          new DiffOutcome.NotChecked(refused.findings().getFirst());
      case Outcome.Done<SharedJudgment>(var checked) ->
          verdict(checked.judged(), prefix, checked.records());
    };
  }

  /// Keep the visible owner separate from the complete set of applied contributors.
  private record SharedJudgment(Judged judged, SharedDrift shared) {
    /// Report contributors from the checked state, including setters hidden by the visible owner.
    List<DiffOutcome.Cell> records() {
      var dimension = judged.snapshot().dimension();
      return recordsForDrift().stream()
          .map(entry -> {
            var at = entry.at();
            var owner = entry.element();
            return new DiffOutcome.Cell(
                dimension,
                at.x(),
                at.y(),
                at.z(),
                owner.substring(0, owner.indexOf('.')),
                List.copyOf(SharedDrift.contributors(shared.state(at))));
          })
          .toList();
    }

    List<IndexAcceptance.Accepted> recordsForDrift() {
      return accepted(judged.view(), judged.drifted());
    }
  }

  /// Judge and publish under the same shared lock. A partial acceptance carries both the retired
  /// count and all blocked positions.
  public static Outcome<SharedDrift.Decision> acceptShared(
      IndexFiles.SharedLock lock, DigestPrefix prefix) throws IOException {
    var world = lock.world();
    try {
      var pending = PendingOperation.read(world);
      if (pending.isPresent()) throw new Refusal(pending.orElseThrow().path(), "unsettled world");
    } catch (PendingOperation.InvalidReceipt invalid) {
      return new Outcome.Refused<>(
          List.of(HistoryInventory.finding(invalid.path(), invalid.reason())));
    }
    return switch (judgeShared(world, prefix, lock)) {
      case Outcome.Refused<SharedJudgment> refused -> refused.refusedAs();
      case Outcome.Done<SharedJudgment>(var checked) ->
          new Outcome.Done<>(checked.shared().accept(checked.recordsForDrift()));
    };
  }

  /// Check the whole index and receipt chain before selecting any assembly's records.
  private static Outcome<SharedJudgment> judgeShared(
      OpenedWorld world, DigestPrefix prefix, IndexFiles.@Nullable SharedLock lock)
      throws EngineIoException {
    var judge = new DriftJudge(world);
    var store = judge.history.receipts();
    var checked = store.readEvidence();
    if (checked instanceof Reading.Refused<List<StoredReceipt>> refused) {
      var problem = refused.refusal();
      return new Outcome.Refused<>(
          List.of(HistoryInventory.finding(problem.file().orElseThrow(), problem.reason())));
    }
    var receipts = ((Reading.Accepted<List<StoredReceipt>>) checked).value();
    var read = IndexReader.shared(world, receipts);
    if (read instanceof Reading.Refused<IndexView> refused) {
      var problem = refused.refusal();
      return new Outcome.Refused<>(
          List.of(
              HistoryInventory.finding(
                  problem.file().orElseGet(() -> IndexReader.directory(world)), problem.reason())));
    }
    var view = ((Reading.Accepted<IndexView>) read).value();
    var loaded = judge.history.snapshots().loadForIndex(prefix);
    if (loaded instanceof Outcome.Refused<SnapshotLoad> refused) return refused.refusedAs();
    var snapshot = ((Outcome.Done<SnapshotLoad>) loaded).value();
    try {
      var shared = new SharedDrift(world, lock, view, receipts, snapshot);
      return judge
          .compare(store, receipts, view, snapshot, shared)
          .map(judged -> new SharedJudgment(judged, shared));
    } catch (Refusal refused) {
      return new Outcome.Refused<>(
          List.of(HistoryInventory.finding(refused.path().orElseThrow(), refused.reason())));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(IndexReader.directory(world), "checking shared history", failure);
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
            Fingerprint.of(change.manifest().bytes(history.layout())).text(),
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
    return switch (history.whole(receipts)) {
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
        receipts.stream().filter(RecordedContent::unmerged).findFirst();
    if (unreconciled.isPresent()) {
      return drift(Cause.UNRECONCILED, unreconciled.get().id());
    }

    return switch (history.snapshots().loadSnapshot(prefix)) {
      case Outcome.Refused<SnapshotLoad> unusable -> unusable.refusedAs();
      case Outcome.Done<SnapshotLoad> loaded ->
          compare(store, receipts, view, loaded.value(), null);
    };
  }

  /// Establish coverage and timing before reading receipt evidence. Refused history takes
  /// precedence over the lookup of adoption masks or any difference in the snapshot.
  private Outcome<Judged> compare(
      ReceiptStore store,
      List<StoredReceipt> receipts,
      IndexView view,
      SnapshotLoad loaded,
      @Nullable SharedDrift shared)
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

    var history = new OwnershipHistory(store, view, byNumber, snapshot.dimension());
    var covered = coverage.read().stream().map(Read::record).toList();
    var evidence =
        shared == null
            ? history.expected(covered)
            : sharedExpected(store, byNumber, covered, shared);
    return switch (evidence) {
      case Outcome.Refused<Map<IndexRecord, Expected>> refused -> refused.refusedAs();
      case Outcome.Done<Map<IndexRecord, Expected>>(var expected) -> {
        Optional<StoredReceipt> earlySource = earlySource(expected, snapshot.tick());
        if (earlySource.isPresent()) {
          yield drift(Cause.EARLY_SNAPSHOT, earlySource.get().id());
        }
        var inherited = new TreeMap<Long, StoredReceipt>();
        var adoptionMasks =
            RecordedContent.confirmationMasks(
                store::walk,
                byNumber,
                RecordedContent.confirmationPositions(expected),
                snapshot.dimension(),
                source -> {
                  if (shared != null && finishedBy(source, snapshot.tick()))
                    inherited.put(source.number(), source);
                });
        if (!inherited.isEmpty())
          yield drift(Cause.EARLY_SNAPSHOT, inherited.firstEntry().getValue().id());
        yield new Outcome.Done<>(
            new Judged(
                receipts,
                view,
                loaded.digest(),
                loaded.path(),
                snapshot,
                differences(
                    coverage.read(),
                    cells,
                    byNumber,
                    expected,
                    adoptionMasks,
                    view.runningWaterRoles()),
                coverage.read().size(),
                coverage.unread()));
      }
    };
  }

  /// Claim replay already checked the content and provenance. Read each source request once to
  /// distinguish a write with its own masks from an ownership change with inherited masks.
  private static Outcome<Map<IndexRecord, Expected>> sharedExpected(
      ReceiptStore store,
      Map<Long, StoredReceipt> receipts,
      List<IndexRecord> covered,
      SharedDrift shared)
      throws EngineIoException {
    var expected = new TreeMap<IndexRecord, Expected>(IndexRecord.ORDER);
    var changes = new TreeMap<Long, List<IndexRecord>>();
    for (var record : covered)
      changes.computeIfAbsent(record.since(), _ -> new ArrayList<>()).add(record);
    for (var group : changes.entrySet()) {
      var source = receipt(receipts, group.getKey());
      var written = new LinkedHashSet<Position>();
      var request = store.walk(source, cell -> written.add(cell.at()));
      for (var record : group.getValue()) {
        var content = shared.state(record.position()).result().content();
        expected.put(
            record,
            written.contains(record.position())
                ? new OwnershipHistory.Written(source, content, new Equality(request.masks()))
                : new OwnershipHistory.Confirmed(source, content));
      }
    }
    return new Outcome.Done<>(expected);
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

  /// Compare in coverage order, which is also the order the acceptance file requires.
  private static List<Drift> differences(
      List<Read> read,
      SnapshotView cells,
      Map<Long, StoredReceipt> receipts,
      Map<IndexRecord, Expected> expected,
      Map<Long, Map<Position, Equality>> adoptionMasks,
      Set<Integer> runningWater) {
    var differences = new ArrayList<Drift>();
    for (Read each : read) {
      IndexRecord record = each.record();
      Expected want = Objects.requireNonNull(expected.get(record), "each read record's content");
      Content found = cells.contentAt(Coordinates.fromSync(record.position())).orElseThrow();
      Air air = runningWater.contains(record.role()) ? Air.RUNNING_WATER : Air.EXACT;
      if (RecordedContent.drifted(want, found, record.position(), adoptionMasks, air)) {
        differences.add(
            new Drift(each, receipt(receipts, record.since()).id(), want.content(), found));
      }
    }
    return differences;
  }

  /// A stop with `AE5005`, named by the receipt and placed at its directory.
  private <T> Outcome<T> drift(Cause cause, String receiptId) {
    var place = new Place.WholeFile(history.receipts().directory() + "/" + receiptId);
    return new Outcome.Refused<>(
        List.of(new Finding.Named(Code.INDEX_DRIFT, cause, place, receiptId)));
  }
}
