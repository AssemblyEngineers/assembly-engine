package org.assemblyengine.engine.apply;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.Verification;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.ModelHash;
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
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.FloatingComponents;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// Checks that a build landed: after an apply whose receipt is `done`, with a snapshot of the same
/// box fetched afterward, every cell the applied plan writes holds what the plan writes there, and
/// the site's designs are the ones the plan was made from. It never plans the site again, since
/// planning runs the extensions that lower the designs and checking loads no extension code. The
/// check compares the cells the receipt's transaction wrote and no others: all the cells the
/// applied plan writes, or those of the receipt's stage when the plan is staged, so a stage that
/// landed is not called different for the stages that follow it. A cell that was already in place
/// when the site was planned is not in the plan, or is a `confirm` cell when its element adopts its
/// cells, which apply re-read before it wrote. The check compares neither, so it does not see such
/// a cell change afterward.
///
/// A build whose cells all hold is also held to the physical rules: the check runs the
/// unsupported-component rule on the applied plan's cells and the snapshot, and a component that
/// floats in the world after and did not before the plan fails it. The applied plan has no
/// physical-rule finding, since a plan with one blocks and apply refuses it, so every finding the
/// check raises is new.
///
/// The check reads the receipt store, the masks of the receipt's request, the applied plan, the
/// ownership index, the stored snapshot and the design files. It compares the cells under those
/// masks, so a property the game owns is never a difference. A cell that a later scoped claim
/// retains is set aside, as `ae index diff` leaves the record unjudged. It contacts no server,
/// since the caller fetches the snapshot, and it writes nothing.
public final class Verifier {
  private final Path site;

  /// A verifier for the site directory.
  public Verifier(Path site) {
    this.site = site;
  }

  /// Data from an apply receipt the check can use.
  ///
  /// @param receipt the receipt
  /// @param planId the plan it applied
  /// @param finishedTick the game time of the tick in which the transaction reached `done`, and
  ///   none for an index-only receipt, which sent no transaction
  /// @param store every receipt of the store, which the reader of the index reads against
  private record Usable(
      StoredReceipt receipt, String planId, OptionalLong finishedTick, List<StoredReceipt> store) {
    private Usable {
      store = List.copyOf(store);
    }

    private String receiptId() {
      return receipt.id();
    }
  }

  /// What the snapshot shows of the applied plan's cells.
  ///
  /// @param differing the count of cells read that hold other content than the plan writes
  /// @param unread the count of cells the snapshot does not read
  /// @param claimed the count of cells a later scoped claim retains, which are not compared
  /// @param judged the count of cells that are not claimed
  private record Comparison(long differing, long unread, long claimed, long judged) {}

  /// Checks the build the done apply receipt `receiptId` landed, against the stored snapshot the
  /// prefix names. The snapshot must have been fetched after the apply, of the box the plan was
  /// made from.
  public Verification verify(String receiptId, DigestPrefix snapshot) throws EngineIoException {
    return switch (new ReceiptStore(site).checked()) {
      case Outcome.Refused<List<StoredReceipt>> refused ->
          new Verification.NotChecked(refused.findings());
      case Outcome.Done<List<StoredReceipt>> read -> {
        Outcome<Usable> lookup = lookup(read.value(), receiptId);
        yield switch (lookup) {
          case Outcome.Refused<Usable> refused -> new Verification.NotChecked(refused.findings());
          case Outcome.Done<Usable> usable -> snapshot(usable.value(), snapshot);
        };
      }
    };
  }

  /// Finds the receipt, which must be an apply receipt that is `done`: a build that did not end, or
  /// that was rolled back, cannot be said to have landed.
  private static Outcome<Usable> lookup(List<StoredReceipt> receipts, String receiptId) {
    return receipts.stream()
        .filter(receipt -> receipt.id().equals(receiptId))
        .findFirst()
        .map(receipt -> {
          if (!(receipt.kind() instanceof StoredReceipt.Kind.Apply)) {
            return refused(receiptId, Cause.NOT_APPLY);
          }
          // The reader accepts a `done` receipt only with a `done` result, except an
          // index-only receipt, which has none and so no tick at which it finished.
          if (!(receipt.status() instanceof StoredReceipt.Status.Done done)) {
            return refused(receiptId, Cause.NOT_DONE);
          }
          return done.result()
              .map(result ->
                  result.progress() instanceof Progress.Done ended
                      ? new Outcome.Done<>(
                          new Usable(
                              receipt,
                              receipt.planId(),
                              OptionalLong.of(ended.finishedTick()),
                              receipts))
                      : refused(receiptId, Cause.NOT_DONE))
              .orElseGet(() ->
                  new Outcome.Done<>(
                      new Usable(receipt, receipt.planId(), OptionalLong.empty(), receipts)));
        })
        .orElseGet(() -> refused(receiptId, Cause.UNKNOWN));
  }

  /// Refuses a receipt at its directory with the check's existing finding.
  private static Outcome<Usable> refused(String receiptId, Cause cause) {
    return new Outcome.Refused<>(
        List.of(
            new Finding.Named(
                Code.CHECK_BUILD,
                cause,
                new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receiptId),
                receiptId)));
  }

  /// Reads the stored snapshot, without which there is nothing to compare.
  private Verification snapshot(Usable applied, DigestPrefix prefix) throws EngineIoException {
    return switch (new SnapshotStore(site).loadSnapshot(prefix)) {
      case Outcome.Refused<SnapshotLoad> unusable ->
          new Verification.NotChecked(unusable.findings());
      case Outcome.Done<SnapshotLoad> loaded -> plan(applied, loaded.value().snapshot());
    };
  }

  /// Reads the applied plan, whose cells are what the check compares; a plan directory that is not
  /// there or that the reader refuses cannot be checked. The receipt has to match the plan view
  /// before the check can use its cells.
  private Verification plan(Usable applied, SnapshotTiles snapshot) throws EngineIoException {
    return switch (PlanReader.read(site, applied.planId())) {
      case Reading.Refused(var refused) ->
          new Verification.NotChecked(
              List.of(PlanReader.unreadable(applied.planId(), refused.cause())));
      case Reading.Accepted(var whole) -> {
        var own = ReceiptPlan.match(new ReceiptStore(site), applied.receipt(), whole);
        if (own.isEmpty()) {
          yield notChecked(applied.receiptId(), List.of(Cause.WRONG_PLAN));
        }
        yield judge(applied, own.get(), snapshot);
      }
    };
  }

  /// Whether the designs are not those the plan was made from. Designs with no canonical form have
  /// no model hash, so they are not the applied designs, and nor are designs whose data files,
  /// which the plan's manifest lists, are gone or changed. Solved paths are inventoried so a first
  /// solve cannot pass unnoticed; other unlisted files are not inputs.
  static boolean designsChanged(Path site, PlanReading.Request request) throws EngineIoException {
    return ModelHash.read(site, request.metadata().dataFiles())
        .filter(request.origin().model()::equals)
        .isEmpty();
  }

  /// A difference fails the check whatever else could not be checked. Without one, designs that
  /// changed or anything the snapshot left unknown means the world was not checked, and only a plan
  /// whose cells all hold what it writes, from the same designs and a snapshot read after the apply
  /// in its dimension, is a build that landed.
  private Verification judge(Usable applied, ReceiptPlan matched, SnapshotTiles snapshot)
      throws EngineIoException {
    PlanReading.Request request = matched.request();
    Comparison comparison =
        compare(request, snapshot, matched.equality(), claimed(applied, request));
    if (comparison.differing() > 0) {
      return new Verification.Differs(applied.planId(), comparison.differing());
    }

    var causes = new ArrayList<Cause>();
    if (designsChanged(site, request)) {
      causes.add(Cause.DESIGNS_CHANGED);
    }
    if (comparison.unread() > 0) {
      causes.add(Cause.UNREAD_CELLS);
    }
    if (applied.finishedTick().isPresent()
        && snapshot.tick() < applied.finishedTick().getAsLong()) {
      causes.add(Cause.EARLY_SNAPSHOT);
    }
    if (!snapshot.dimension().equals(request.dimension())) {
      causes.add(Cause.OTHER_DIMENSION);
    }

    if (!causes.isEmpty()) {
      return notChecked(applied.receiptId(), causes);
    }

    long floating = floating(request, snapshot);
    if (floating > 0) {
      return new Verification.Floating(applied.planId(), floating);
    }

    Optional<Verification.Claims> claims =
        comparison.claimed() == 0
            ? Optional.empty()
            : Optional.of(new Verification.Claims(comparison.claimed(), comparison.judged()));
    return new Verification.Landed(applied.planId(), List.of(), claims);
  }

  /// A later scoped claim can cover the build's own live share even after a release advances it. A
  /// refused index or a pending merge or unmerge leaves no reliable evidence of claims.
  private Set<Position> claimed(Usable applied, PlanReading.Request request)
      throws EngineIoException {
    if (indexBehind(applied.store())
        || !(IndexReader.whole(site, applied.store())
            instanceof Reading.Accepted<IndexView> accepted)) {
      return Set.of();
    }

    IndexView view = accepted.value();
    long number = applied.receipt().number();
    List<IndexRecord> candidates = claimCandidates(view, request, number);
    if (candidates.isEmpty()) {
      return Set.of();
    }
    var receipts = new TreeMap<Long, StoredReceipt>();
    applied.store().forEach(receipt -> receipts.put(receipt.number(), receipt));
    var history =
        new OwnershipHistory(site, new ReceiptStore(site), view, receipts, request.dimension());
    return history.retainedFrom(candidates, number);
  }

  /// A pending merge or unmerge makes ownership evidence unreliable even for earlier receipts.
  private static boolean indexBehind(List<StoredReceipt> receipts) {
    return receipts.stream()
        .anyMatch(receipt ->
            receipt.indexAfter().isEmpty()
                && (receipt.status() instanceof StoredReceipt.Status.Prepared
                    || receipt.status() instanceof StoredReceipt.Status.Done));
  }

  /// Only shares at writes in the build's dimension can affect this comparison.
  private static List<IndexRecord> claimCandidates(
      IndexView view, PlanReading.Request request, long number) {
    Set<Integer> scoped = view.scopedRoles();
    if (scoped.isEmpty()) {
      return List.of();
    }
    Set<Position> written =
        request.cells().units().stream()
            .flatMap(List::stream)
            .map(Cell::at)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    var candidates = new ArrayList<IndexRecord>();
    for (var chunk : view.chunks().entrySet()) {
      if (!Chunk.parse(chunk.getKey())
          .orElseThrow(() -> new EngineFault("index-paths-are-chunks", chunk.getKey()))
          .dimension()
          .equals(request.dimension())) {
        continue;
      }
      ScopedClaims claims = ScopedClaims.in(chunk.getValue(), scoped);
      for (IndexRecord record : chunk.getValue()) {
        if (record.isLive()
            && record.since() >= number
            && written.contains(record.position())
            && claims.retainsAfter(record, number)) {
          candidates.add(record);
        }
      }
    }

    return candidates;
  }

  /// The count of components of blocks that float in the world the snapshot shows and did not float
  /// in the world before the apply. The world before is the snapshot with each cell the plan writes
  /// at the content the plan expects there. The check reads the plan's cells instead of planning
  /// the site again, which would load the extensions that lowered it.
  private static long floating(PlanReading.Request request, SnapshotTiles snapshot) {
    var view = WorldFaults.view(snapshot);
    var expected =
        request.cells().units().stream()
            .flatMap(List::stream)
            .collect(
                Collectors.toMap(
                    cell -> Coordinates.fromSync(cell.at()),
                    Cell::expect,
                    (first, second) -> second,
                    () -> new TreeMap<>(Coordinates.BOTTOM_UP)));

    return FloatingComponents.newlyFloating(
            FloatingComponents.overlay(view, expected),
            view::read,
            view.floorY(),
            expected.keySet())
        .size();
  }

  /// Compares each cell the plan writes with the snapshot, except the claimed ones, which are
  /// neither read nor unread. A snapshot of another dimension reads none of them, whatever its
  /// coordinates, and a cell it does not read never differs.
  private static Comparison compare(
      PlanReading.Request request,
      SnapshotTiles snapshot,
      Equality equality,
      Set<Position> claimed) {
    var view = WorldFaults.view(snapshot);
    boolean sameDimension = snapshot.dimension().equals(request.dimension());
    long differing = 0;
    long unread = 0;
    long claims = 0;
    long judged = 0;

    for (List<Cell> unit : request.cells().units()) {
      for (Cell cell : unit) {
        if (claimed.contains(cell.at())) {
          claims++;
          continue;
        }
        judged++;
        var at = Coordinates.fromSync(cell.at());
        Optional<Content> held =
            sameDimension && view.knows(new Box(at, at)) ? view.contentAt(at) : Optional.empty();
        if (held.isEmpty()) {
          unread++;
        } else if (!ContentEquality.equal(equality, held.get(), cell.write())) {
          differing++;
        }
      }
    }

    return new Comparison(differing, unread, claims, judged);
  }

  /// A verdict of not checked: one `AE6010` for each cause, named by the receipt and placed at its
  /// directory.
  private static Verification notChecked(String receiptId, List<Cause> causes) {
    var findings = new ArrayList<Finding>();
    var place = new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receiptId);
    for (Cause cause : causes) {
      findings.add(new Finding.Named(Code.CHECK_BUILD, cause, place, receiptId));
    }

    return new Verification.NotChecked(findings);
  }
}
