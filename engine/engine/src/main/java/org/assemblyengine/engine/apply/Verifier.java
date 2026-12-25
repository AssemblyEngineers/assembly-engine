package org.assemblyengine.engine.apply;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.server.NotPutBack;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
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

/// Checks the writes of a completed apply receipt against a stored snapshot. The receipt selects
/// the whole request or a single stage, and its masks govern comparisons. The content comparison
/// skips confirmations and writes whose proven live share a later scoped claim covers.
///
/// A landed verdict requires a matching model hash, sufficient snapshot coverage and no newly
/// floating components around the selected writes but those the plan itself showed. The check uses
/// local files and loads no extension code.
public final class Verifier {
  private final Path site;

  /// A verifier for the site directory.
  public Verifier(Path site) {
    this.site = site;
  }

  /// A done apply receipt with the checked store needed to judge ownership. An index-only receipt
  /// has no transaction finish tick.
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

  /// Checks the named apply receipt against the snapshot selected by its prefix. A landed verdict
  /// requires coverage of the judged writes in the request's dimension. For a sent request the
  /// snapshot tick must be at least the transaction's finish tick.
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

  /// A done apply supplies the finish tick for a sent request. An index-only apply has none.
  private static Outcome<Usable> lookup(List<StoredReceipt> receipts, String receiptId) {
    return receipts.stream()
        .filter(receipt -> receipt.id().equals(receiptId))
        .findFirst()
        .map(receipt -> {
          if (!(receipt.kind() instanceof StoredReceipt.Kind.Apply)) {
            return unusable(receipt, Cause.NOT_APPLY);
          }
          // The reader accepts a `done` receipt only with a `done` result, except an
          // index-only receipt, which has none and so no tick at which it finished.
          if (!(receipt.status() instanceof StoredReceipt.Status.Done done)) {
            return unusable(receipt, Cause.NOT_DONE);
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

  /// Places a receipt eligibility finding at the selected receipt directory.
  private static Outcome<Usable> refused(String receiptId, Cause cause) {
    return new Outcome.Refused<>(List.of(ineligible(receiptId, cause)));
  }

  /// Refuses a stored receipt that has no build. For a failed apply or rollback the refusal also
  /// names the cells it left.
  private static Outcome<Usable> unusable(StoredReceipt receipt, Cause cause) {
    var findings = new ArrayList<Finding>();
    findings.add(ineligible(receipt.id(), cause));
    NotPutBack.finding(receipt.id(), receipt.status()).ifPresent(findings::add);
    return new Outcome.Refused<>(List.copyOf(findings));
  }

  /// The finding that says why a receipt has no build to check, at its directory.
  private static Finding ineligible(String receiptId, Cause cause) {
    return new Finding.Named(
        Code.CHECK_BUILD,
        cause,
        new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receiptId),
        receiptId);
  }

  /// A snapshot must be readable before the check tries to match the receipt to the plan.
  private Verification snapshot(Usable applied, DigestPrefix prefix) throws EngineIoException {
    return switch (new SnapshotStore(site).loadSnapshot(prefix)) {
      case Outcome.Refused<SnapshotLoad> unusable ->
          new Verification.NotChecked(unusable.findings());
      case Outcome.Done<SnapshotLoad> loaded -> plan(applied, loaded.value().snapshot());
    };
  }

  /// A readable plan directory still needs a matching request before its cells can be judged.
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
        yield judge(applied, own.get(), whole, snapshot);
      }
    };
  }

  /// The model hash covers the canonical designs, the plan's listed data files and discovered
  /// solved paths. An unavailable hash cannot establish that the inputs still match.
  static boolean designsChanged(Path site, PlanReading.Request request) throws EngineIoException {
    return ModelHash.read(site, request.metadata().dataFiles())
        .filter(request.origin().model()::equals)
        .isEmpty();
  }

  /// An observed difference takes precedence over incomplete evidence. Physics runs only once the
  /// model, coverage, dimension and any finish tick have been checked.
  private Verification judge(
      Usable applied, ReceiptPlan matched, PlanReading.Accepted whole, SnapshotTiles snapshot)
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

    return switch (unshownFloating(whole, request, snapshot)) {
      case Outcome.Refused<Long> refused -> new Verification.NotChecked(refused.findings());
      case Outcome.Done<Long> floating ->
          floating.value() > 0
              ? new Verification.Floating(applied.planId(), floating.value())
              : landed(applied, comparison);
    };
  }

  /// A landed verdict, with the claimed cells when there are any.
  private static Verification landed(Usable applied, Comparison comparison) {
    Optional<Verification.Claims> claims =
        comparison.claimed() == 0
            ? Optional.empty()
            : Optional.of(new Verification.Claims(comparison.claimed(), comparison.judged()));
    return new Verification.Landed(applied.planId(), List.of(), claims);
  }

  /// A later scoped claim excuses a write only if the current index still carries the build's
  /// share. Follow recorded co-owner releases to establish continuity. If ownership evidence is
  /// unavailable, compare the write normally.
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

  /// Counts the newly floating components that the plan did not show. A component floats newly by
  /// comparison of the snapshot with an overlay of the selected writes' expected contents, which
  /// holds surrounding cells fixed and keeps claimed writes in the check. A plan may leave blocks
  /// floating, so a component found is held against the plan laid over the snapshot it was made
  /// from: it is a fault when it holds a cell that does not float there and that is one of the
  /// writes or was held up before them. The plan's snapshot is read only when a component is found.
  private Outcome<Long> unshownFloating(
      PlanReading.Accepted whole, PlanReading.Request request, SnapshotTiles snapshot)
      throws EngineIoException {
    var view = WorldFaults.view(snapshot);
    Map<org.assemblyengine.extension.api.space.Position, Content> expected =
        contents(request.cells().units(), Cell::expect);
    FloatingComponents.World before = FloatingComponents.overlay(view, expected);
    List<NavigableSet<org.assemblyengine.extension.api.space.Position>> found =
        FloatingComponents.newlyFloating(before, view::read, view.floorY(), expected.keySet());
    if (found.isEmpty()) {
      return new Outcome.Done<>(0L);
    }

    var planned = new DigestPrefix(new Fingerprint(whole.origin().snapshot()).digits());
    return switch (new SnapshotStore(site).loadSnapshot(planned)) {
      case Outcome.Refused<SnapshotLoad> unusable -> new Outcome.Refused<>(unusable.findings());
      case Outcome.Done<SnapshotLoad> loaded -> {
        var shown = shown(whole, loaded.value().snapshot());
        var unshown =
            found.stream()
                .flatMap(Set::stream)
                .filter(at -> !shown.contains(at))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        var faults = new LinkedHashSet<>(expected.keySet());
        faults.addAll(FloatingComponents.heldUp(before, view.floorY(), expected.keySet(), unshown));
        faults.retainAll(unshown);
        yield new Outcome.Done<>(
            found.stream()
                .filter(component -> component.stream().anyMatch(faults::contains))
                .count());
      }
    };
  }

  /// The cells of the components that float newly once every write of the plan, whichever stage
  /// holds it, is laid over the snapshot the plan was made from.
  private static Set<org.assemblyengine.extension.api.space.Position> shown(
      PlanReading.Accepted whole, SnapshotTiles planned) {
    var view = WorldFaults.view(planned);
    Map<org.assemblyengine.extension.api.space.Position, Content> written =
        contents(whole.cells().units(), Cell::write);

    return FloatingComponents.newlyFloating(
            view::read, FloatingComponents.overlay(view, written), view.floorY(), written.keySet())
        .stream()
        .flatMap(Set::stream)
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /// One side of each cell of the units, from the bottom up.
  private static Map<org.assemblyengine.extension.api.space.Position, Content> contents(
      List<List<Cell>> units, Function<Cell, Content> side) {
    return units.stream()
        .flatMap(List::stream)
        .collect(
            Collectors.toMap(
                cell -> Coordinates.fromSync(cell.at()),
                side,
                (first, second) -> second,
                () -> new TreeMap<>(Coordinates.BOTTOM_UP)));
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
