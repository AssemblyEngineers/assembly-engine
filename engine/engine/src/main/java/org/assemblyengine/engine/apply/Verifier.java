package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.apply.server.NotPutBack;
import org.assemblyengine.engine.command.BuildCheck;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.OwnershipHistory;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.ownership.RecordedContent;
import org.assemblyengine.engine.ownership.ScopedClaims;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.cells.HistoryInventory;
import org.assemblyengine.engine.plan.cells.SharedBuildEvidence;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.StoreLocks;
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
  private final ApplyHistory history;

  /// A verifier for the site directory.
  public Verifier(Path site) {
    this.site = site;
    history = new ApplyHistory(site);
  }

  /// Reads the shared history, selected capture and design from the opened world.
  public Verifier(WorldView layout) {
    site = layout.root();
    history = new ApplyHistory(layout);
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
  /// @param differences the differing writes, grouped by their expected and found states
  /// @param unread the count of cells the snapshot does not read
  /// @param claimed the count of cells a later scoped claim retains, which are not compared
  /// @param judged the count of cells that are not claimed
  /// @param changes the accepted leaf distance and soil changes
  private record Comparison(
      Differences differences,
      long unread,
      long claimed,
      long judged,
      Verification.GameChanges changes) {}

  /// Count every mismatch, retaining only the first coordinates that could enter the sample. A
  /// group's final rank is known only after the last write has been compared.
  private static final class Differences {
    private static final int LIMIT = 16;
    private static final Comparator<org.assemblyengine.extension.api.space.Position> BY_COORDINATE =
        Comparator.comparingLong(org.assemblyengine.extension.api.space.Position::x)
            .thenComparingLong(org.assemblyengine.extension.api.space.Position::y)
            .thenComparingLong(org.assemblyengine.extension.api.space.Position::z);
    private static final Comparator<Verification.Group> BY_GROUP =
        Comparator.comparingLong(Verification.Group::count)
            .reversed()
            .thenComparing(group -> group.difference().expected().block(), CodePointOrder.INSTANCE)
            .thenComparing(group -> group.difference().found().block(), CodePointOrder.INSTANCE)
            .thenComparing(Verification.Group::first, BY_COORDINATE);

    /// Every occurrence of one pair contributes to its count, but only the first can be sampled.
    private static final class Occurrences {
      private long count;
      private final NavigableSet<org.assemblyengine.extension.api.space.Position> first =
          new TreeSet<>(BY_COORDINATE);

      void add(org.assemblyengine.extension.api.space.Position at) {
        count++;
        first.add(at);
        if (first.size() > LIMIT) first.pollLast();
      }
    }

    private final Map<Verification.Difference, Occurrences> pairs = new LinkedHashMap<>();
    private long total;

    /// Group the states without retaining block entity data.
    void add(org.assemblyengine.extension.api.space.Position at, Content expected, Content found) {
      var difference =
          new Verification.Difference(
              new Verification.State(expected.block(), expected.properties()),
              new Verification.State(found.block(), found.properties()));
      pairs.computeIfAbsent(difference, _ -> new Occurrences()).add(at);
      total++;
    }

    /// Rank the full counts before choosing the groups and their cell sample.
    Verification.Differs report(String planId, Verification.GameChanges changes) {
      var groups =
          pairs.entrySet().stream()
              .map(entry ->
                  new Verification.Group(
                      entry.getKey(), entry.getValue().count, entry.getValue().first.first()))
              .sorted(BY_GROUP)
              .limit(LIMIT)
              .toList();
      var cells =
          groups.stream()
              .flatMap(group ->
                  Objects.requireNonNull(pairs.get(group.difference())).first.stream()
                      .map(at -> new Verification.Cell(group.difference(), at)))
              .limit(LIMIT)
              .toList();
      return new Verification.Differs(
          planId, total, groups, pairs.size() - groups.size(), cells, changes);
    }
  }

  /// Checks the named apply receipt against the snapshot selected by its prefix. A landed verdict
  /// requires coverage of the judged writes in the request's dimension. For a sent request the
  /// snapshot tick must be at least the transaction's finish tick.
  public Verification verify(String receiptId, DigestPrefix snapshot) throws EngineIoException {
    return switch (history.receipts().checked()) {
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

  /// Read the receipt under the existing lock and reopen the selected header there. A world without
  /// a lock has no published build, even if a receipt was copied into its store.
  public static BuildCheck verifyShared(OpenedWorld world, String receiptId, DigestPrefix snapshot)
      throws EngineIoException {
    String directory = IndexReader.directory(world);
    var lock = world.root().resolve(directory).resolve("lock");
    try {
      if (Files.notExists(lock, LinkOption.NOFOLLOW_LINKS)) {
        var lookup = new Verifier(world).lookup(receiptId);
        if (lookup instanceof Outcome.Refused<Usable> refused) return refusal(refused.findings());
        return damaged(directory + "/lock", "Missing ownership lock.");
      }
      try (var held = IndexFiles.sharedReadLock(world)) {
        var initial = new Verifier(held.world());
        var lookup = initial.lookup(receiptId);
        if (lookup instanceof Outcome.Refused<Usable> refused) return refusal(refused.findings());
        var applied = ((Outcome.Done<Usable>) lookup).value();
        var entry = applied.receipt().claimEntry();
        if (entry.isEmpty()) return damaged(receiptId, "Missing recorded assembly.");
        var selected = OpenedWorld.readAssembly(world.root(), entry.orElseThrow().assembly());
        if (!selected.world().equals(world.world())
            || !selected.features().equals(world.features())) {
          return damaged(".ae-world/format.json", "The world declaration changed.");
        }
        return new Verifier(selected).shared(selected, applied, snapshot);
      }
    } catch (ClaimDesign.Refusal invalid) {
      return damaged(invalid, directory);
    } catch (WorldView.Invalid invalid) {
      return damaged(invalid.path(), Objects.requireNonNull(invalid.getMessage()));
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(directory, "checking the shared build", failure);
    }
  }

  /// Check receipt eligibility before using its assembly to select the design directory.
  private Outcome<Usable> lookup(String receiptId) throws EngineIoException {
    return switch (history.receipts().checked()) {
      case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
      case Outcome.Done<List<StoredReceipt>> read -> lookup(read.value(), receiptId);
    };
  }

  /// A refusal without a file diagnosis belongs to the ownership directory.
  private static BuildCheck damaged(ClaimDesign.Refusal invalid, String directory) {
    return damaged(invalid.path().orElse(directory), invalid.reason());
  }

  private static BuildCheck damaged(String path, String reason) {
    return refusal(List.of(HistoryInventory.finding(path, reason)));
  }

  private static BuildCheck refusal(List<Finding> findings) {
    return new BuildCheck(new Verification.NotChecked(findings), Optional.empty());
  }

  /// Keep the snapshot and plan checks in ordinary order and hold the publication lock while
  /// reading the historical comparison. Neither lock creates a file.
  private BuildCheck shared(OpenedWorld world, Usable applied, DigestPrefix prefix)
      throws IOException {
    var pending = history.unsettled();
    if (pending.isPresent()) return refusal(List.of(pending.orElseThrow()));
    var loaded = history.snapshots().loadSnapshot(prefix);
    if (loaded instanceof Outcome.Refused<SnapshotLoad> refused) return refusal(refused.findings());
    var snapshot = ((Outcome.Done<SnapshotLoad>) loaded).value().snapshot();
    try (var _ = StoreLocks.readPublication(world)) {
      var evidence = SharedBuildEvidence.read(world, applied.store(), applied.receipt());
      var verdict =
          judge(applied, evidence.matched(), evidence.plan(), snapshot, evidence.claimed());
      var details =
          new BuildCheck.Shared(
              world.assembly(),
              evidence.matched().request().stageNumber(),
              evidence.foreignCells());
      return new BuildCheck(verdict, Optional.of(details));
    }
  }

  /// A done apply supplies the finish tick for a sent request. An index-only apply has none.
  private Outcome<Usable> lookup(List<StoredReceipt> receipts, String receiptId) {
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
  private Outcome<Usable> refused(String receiptId, Cause cause) {
    return new Outcome.Refused<>(List.of(ineligible(receiptId, cause)));
  }

  /// Refuses a stored receipt that has no build. For a failed apply or rollback the refusal also
  /// names the cells it left.
  private Outcome<Usable> unusable(StoredReceipt receipt, Cause cause) {
    var findings = new ArrayList<Finding>();
    findings.add(ineligible(receipt.id(), cause));
    NotPutBack.finding(history.receipts().directory(), receipt.id(), receipt.status())
        .ifPresent(findings::add);
    return new Outcome.Refused<>(List.copyOf(findings));
  }

  /// The finding that says why a receipt has no build to check, at its directory.
  private Finding ineligible(String receiptId, Cause cause) {
    return new Finding.Named(
        Code.CHECK_BUILD,
        cause,
        new Place.WholeFile(history.receipts().directory() + "/" + receiptId),
        receiptId);
  }

  /// A snapshot must be readable before the check tries to match the receipt to the plan.
  private Verification snapshot(Usable applied, DigestPrefix prefix) throws EngineIoException {
    return switch (history.snapshots().loadSnapshot(prefix)) {
      case Outcome.Refused<SnapshotLoad> unusable ->
          new Verification.NotChecked(unusable.findings());
      case Outcome.Done<SnapshotLoad> loaded -> plan(applied, loaded.value().snapshot());
    };
  }

  /// A readable plan directory still needs a matching request before its cells can be judged.
  private Verification plan(Usable applied, SnapshotTiles snapshot) throws EngineIoException {
    var store = history.receipts();
    return switch (store.readPlan(applied.planId())) {
      case Reading.Refused(var refused) ->
          new Verification.NotChecked(
              List.of(store.unreadablePlan(applied.planId(), refused.cause())));
      case Reading.Accepted(var whole) -> {
        var own = ReceiptPlan.match(store, applied.receipt(), whole);
        if (own.isEmpty()) {
          yield notChecked(applied.receiptId(), List.of(Cause.WRONG_PLAN));
        }
        yield judge(applied, own.get(), whole, snapshot, claimed(applied, own.get().request()));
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

  /// Only the declared imported plans require the original header. Without the archive their model
  /// cannot be verified, even when the visible designs and data are unchanged.
  static boolean designsChanged(
      WorldView layout, String planId, List<String> dataFiles, String model)
      throws EngineIoException {
    if (!PlanPaths.imported(layout, planId)) {
      return ModelHash.read(layout, dataFiles).filter(model::equals).isEmpty();
    }
    var header = UndoArchive.originalHeader(layout);
    return header.isEmpty()
        || ModelHash.readImported(layout, dataFiles, header.orElseThrow())
            .filter(model::equals)
            .isEmpty();
  }

  /// An observed difference takes precedence over incomplete evidence. Physics runs only once the
  /// model, coverage, dimension and any finish tick have been checked.
  private Verification judge(
      Usable applied,
      ReceiptPlan matched,
      PlanReading.Accepted whole,
      SnapshotTiles snapshot,
      Set<Position> claimed)
      throws EngineIoException {
    PlanReading.Request request = matched.request();
    Comparison comparison = compare(request, snapshot, matched.equality(), claimed);
    if (comparison.differences().total > 0) {
      return comparison.differences().report(applied.planId(), comparison.changes());
    }

    var causes = new ArrayList<Cause>();
    if (history.layout() == null
        ? designsChanged(site, request)
        : designsChanged(
            history.layout(),
            request.planId(),
            request.metadata().dataFiles(),
            request.origin().model())) {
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

    long floating = unshownFloating(whole, request, snapshot);
    return floating > 0
        ? new Verification.Floating(applied.planId(), floating, comparison.changes())
        : landed(applied, comparison);
  }

  /// A landed verdict, with the claimed cells when there are any.
  private static Verification landed(Usable applied, Comparison comparison) {
    Optional<Verification.Claims> claims =
        comparison.claimed() == 0
            ? Optional.empty()
            : Optional.of(new Verification.Claims(comparison.claimed(), comparison.judged()));
    return new Verification.Landed(applied.planId(), List.of(), claims, comparison.changes());
  }

  /// A later scoped claim excuses a write only if the current index still carries the build's
  /// share. Follow recorded co-owner releases to establish continuity. If ownership evidence is
  /// unavailable, compare the write normally.
  private Set<Position> claimed(Usable applied, PlanReading.Request request)
      throws EngineIoException {
    // A pending merge or unmerge makes ownership evidence unreliable even for earlier receipts.
    if (applied.store().stream().anyMatch(RecordedContent::unmerged)
        || !(history.whole(applied.store()) instanceof Reading.Accepted<IndexView> accepted)) {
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
    var ownership = new OwnershipHistory(history.receipts(), view, receipts, request.dimension());
    return ownership.retainedFrom(candidates, number);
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
  /// floating, so a component is a fault only when it holds a cell that the plan did not record as
  /// floating and that is one of the writes or was held up before them.
  private static long unshownFloating(
      PlanReading.Accepted whole, PlanReading.Request request, SnapshotTiles snapshot) {
    var view = WorldFaults.view(snapshot);
    Map<org.assemblyengine.extension.api.space.Position, Content> expected =
        contents(request.cells().units(), Cell::expect);
    FloatingComponents.World before = FloatingComponents.overlay(view, expected);
    List<NavigableSet<org.assemblyengine.extension.api.space.Position>> found =
        FloatingComponents.newlyFloating(before, view::read, view.floorY(), expected.keySet());

    var shown =
        whole.floating().stream()
            .map(Coordinates::fromSync)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    var unshown =
        found.stream()
            .flatMap(Set::stream)
            .filter(at -> !shown.contains(at))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    var faults = new LinkedHashSet<>(expected.keySet());
    faults.addAll(FloatingComponents.heldUp(before, view.floorY(), expected.keySet(), unshown));
    faults.retainAll(unshown);

    return found.stream()
        .filter(component -> component.stream().anyMatch(faults::contains))
        .count();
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
    var differences = new Differences();
    long leaves = 0;
    long soil = 0;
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
          continue;
        }
        Content found = held.orElseThrow();
        switch (reportableChange(equality, found, cell.write())) {
          case LEAVES -> leaves++;
          case SOIL -> soil++;
          case NONE -> {
            if (!ContentEquality.holds(
                equality, found, cell.write(), request.cells().air(cell.at()))) {
              differences.add(at, cell.write(), found);
            }
          }
        }
      }
    }

    return new Comparison(
        differences, unread, claims, judged, new Verification.GameChanges(leaves, soil));
  }

  /// A change already hidden by the receipt's masks contributes nothing to the game counts.
  static ContentEquality.GameChange reportableChange(
      Equality equality, Content found, Content wanted) {
    var change = ContentEquality.gameChange(found, wanted);
    return change != ContentEquality.GameChange.NONE
            && ContentEquality.matchesMasks(equality, found, wanted)
        ? ContentEquality.GameChange.NONE
        : change;
  }

  /// A verdict of not checked: one `AE6010` for each cause, named by the receipt and placed at its
  /// directory.
  private Verification notChecked(String receiptId, List<Cause> causes) {
    var findings = new ArrayList<Finding>();
    var place = new Place.WholeFile(history.receipts().directory() + "/" + receiptId);
    for (Cause cause : causes) {
      findings.add(new Finding.Named(Code.CHECK_BUILD, cause, place, receiptId));
    }

    return new Verification.NotChecked(findings);
  }
}
