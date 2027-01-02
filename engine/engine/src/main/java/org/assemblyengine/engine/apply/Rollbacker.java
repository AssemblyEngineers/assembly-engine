package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.apply.server.NotPutBack;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.apply.server.Submission;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.RestoredWater;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.RollbackProtections;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.SharedRollback;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.ServersFile;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Rolls back a done apply receipt. The stored request supplies the inverse changes, and the site's
/// block packs supply post properties for the rollback masks. Once reconciliation is complete, the
/// original plan and server journal can both be gone.
///
/// Hold the index lock through reconciliation, eligibility checks, submission and unmerge.
/// Reconciliation can contact a server or reopen a plan for an unfinished apply before the
/// requested rollback is considered. Check eligibility against the settled receipts and index
/// before selecting the rollback server, applying its gate and reading block packs for a rollback
/// that sends a request. Each of these checks can stop the run before submission.
///
/// A sent sandbox rollback uses the full inverse request and reads only marked air writes, soil and
/// leaves for fresh expectations. [LiveRollback] reads all cells and omits whole units with
/// observed changes. Server checks still apply to the submitted units. A support failure can lead
/// to a new attempt that also leaves the units beside the places the mod named.
///
/// A later `done` stage of the same plan on the same server blocks an earlier stage. With
/// `--stage`, roll back the original server's `done` stages from last to first, stopping at the
/// first unsuccessful rollback.
public final class Rollbacker {
  // The posts of the target of an index-only receipt, which sends no request and so reads no block
  // pack data.
  private static final SortedMap<String, String> EMPTY = new TreeMap<>();

  private final Path site;
  private final ApplyHistory history;
  private final Consumer<List<Finding>> warned;
  private final int maxBodyBytes;

  /// A rollback client for the site directory.
  public Rollbacker(Path site) {
    this(site, _ -> {});
  }

  /// Reports a fallback before sending the exact inverse, even if the transaction later fails.
  public Rollbacker(Path site, Consumer<List<Finding>> warned) {
    this(site, warned, TransactionRequest.MAX_BODY_BYTES);
  }

  /// A smaller bound exercises the same selection without a 64 MiB test body.
  Rollbacker(Path site, Consumer<List<Finding>> warned, int maxBodyBytes) {
    this(new ApplyHistory(site), warned, maxBodyBytes);
  }

  /// A rollback reads the shared history under the world operation lock.
  public Rollbacker(WorldView layout) {
    this(layout, _ -> {});
  }

  /// Reports fallback findings before submitting the inverse.
  public Rollbacker(WorldView layout, Consumer<List<Finding>> warned) {
    this(new ApplyHistory(layout), warned, TransactionRequest.MAX_BODY_BYTES);
  }

  /// Keep the selected receipt and index namespace for the whole operation.
  private Rollbacker(ApplyHistory history, Consumer<List<Finding>> warned, int maxBodyBytes) {
    this.history = history;
    this.site = history.root();
    this.warned = warned;
    this.maxBodyBytes = maxBodyBytes;
  }

  /// What the steps after the store is read need: the receipt to roll back, where the server is,
  /// and whether the run rolls back every `done` stage of the receipt's plan.
  private record Run(
      String receiptId,
      String serversFile,
      String serverName,
      boolean stages,
      Consumer<RollbackOutcome.StageRolledBack> finished) {}

  /// Which index decision can publish a completed inverse under the held lock.
  private sealed interface Journal {
    /// An ordinary rollback unmerges the numerical records alone.
    record Ordinary(IndexFiles.Lock lock) implements Journal {}

    /// A shared rollback binds both the selection and the preceding ownership.
    record Shared(IndexFiles.SharedLock lock, SharedRollback.Ready ready) implements Journal {
      /// Check the exact selection before allocating a receipt, including each support input.
      byte[] evidence(ReceiptStore.RollbackExtras extras) throws EngineIoException {
        var left = new TreeSet<org.assemblyengine.extension.api.space.Position>();
        for (var cell : extras.left())
          left.add(
              new org.assemblyengine.extension.api.space.Position(cell.x(), cell.y(), cell.z()));
        try {
          var evidence = ready.inverse(left);
          var writes = ready.protectionWrites(left);
          if (!writes.inverse().isEmpty()) {
            RollbackProtections.check(
                lock.world(), writes.assembly(), writes.dimension(), writes.inverse());
          }
          return evidence;
        } catch (Refusal refusal) {
          throw new EngineIoException("claims.json", refusal.reason(), refusal);
        } catch (EngineIoException failure) {
          throw failure;
        } catch (IOException failure) {
          throw new EngineIoException(
              ".ae-world/protection-shares.json", "checking protections", failure);
        }
      }
    }
  }

  /// What the rollback holds once reconciliation is done: the index lock, the store, and its
  /// receipts as reconciliation, or the rollback of the stage before, left them.
  private record Held(Journal journal, ReceiptStore store, List<StoredReceipt> receipts) {
    /// The same lock and store with later receipts.
    Held withReceipts(List<StoredReceipt> later) {
      return new Held(journal, store, later);
    }
  }

  /// The apply receipt being undone, its cells and the index covering them before unmerge.
  record Undo(StoredReceipt applied, Cells cells, IndexView view, String directory) {}

  /// The server a rollback is sent to, the post property and the corner property of each block that
  /// has one, by block id, which the rollback's masks may add, and the bytes of the record the gate
  /// read when the server is live.
  private record Target(
      String name,
      Servers.Server server,
      SortedMap<String, String> posts,
      SortedMap<String, String> corners,
      Optional<byte[]> review) {
    /// What the rollback receipt of one attempt on this server adds: the cells it leaves and the
    /// record the gate read.
    ReceiptStore.RollbackExtras extras(List<RollbackOutcome.LeftCell> left) {
      return new ReceiptStore.RollbackExtras(left, new ReceiptStore.Review(review));
    }
  }

  /// How one rollback of a receipt ended: done, with the receipts as it left them, or with the
  /// outcome that stops the run.
  sealed interface Step {
    /// What the rollback comes to if it ends with this step.
    RollbackOutcome outcome();

    /// The rollback completed and its ownership change is recorded. The updated receipts are used
    /// to check eligibility for the next stage.
    record Done(RollbackOutcome.RolledBack outcome, List<StoredReceipt> receipts) implements Step {}

    /// The rollback did not go on, for the reason the outcome gives.
    record Stopped(RollbackOutcome.Stopped outcome) implements Step {}
  }

  /// The cells of the apply receipt's request, its dimension and its positions, and the rollback's
  /// chunks: those of the positions and those of the receipt's `confirm_chunks` and
  /// `release_chunks`.
  ///
  /// @param released the paths of the chunk files of the receipt's `release_chunks`
  /// @param eligible positions that can expect running water with a verified inverse
  /// @param hasWater whether the apply marked running water or wrote water itself
  /// @param soil whether the apply replaced or placed soil
  record Cells(
      String dimension,
      Set<Position> positions,
      List<Chunk> chunks,
      Set<String> released,
      Set<Position> eligible,
      boolean hasWater,
      RollbackOutcome.Soil soil) {
    /// A caller with no soil evidence cannot report a soil change.
    ///
    /// @param hasWater whether the recorded request can admit running water
    Cells(
        String dimension,
        Set<Position> positions,
        List<Chunk> chunks,
        Set<String> released,
        Set<Position> eligible,
        boolean hasWater) {
      this(dimension, positions, chunks, released, eligible, hasWater, RollbackOutcome.Soil.ABSENT);
    }
  }

  /// Route a single shared inverse under one lock. The recorded apply supplies the identity even
  /// when a sibling opens the world. An index-only inverse needs no server configuration.
  public RollbackOutcome sharedRollback(
      String receiptId, String serversFile, String serverName, FileDurability durability)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(opened(), durability)) {
      var receipts = SharedRollback.receipts(lock);
      var named = receipts.stream().filter(r -> r.id().equals(receiptId)).findFirst();
      if (named.isEmpty()) return declined(receiptId, RollbackOutcome.Reason.UNKNOWN_RECEIPT);
      var target = named.orElseThrow();
      var reason = declined(receipts, target);
      if (reason.isPresent() && reason.orElseThrow() != RollbackOutcome.Reason.LATER_STAGE) {
        return refusal(target, reason.orElseThrow());
      }
      return reverseShared(lock, receiptId, serversFile, serverName);
    }
  }

  private OpenedWorld opened() {
    if (history.layout() instanceof OpenedWorld opened) return opened;
    throw new IllegalArgumentException("Expected a shared world.");
  }

  /// Keep the same lock across all stages. Each inverse must check the history left by the last.
  public RollbackOutcome sharedStages(
      String receiptId,
      String serversFile,
      String serverName,
      Consumer<RollbackOutcome.StageRolledBack> finished)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(opened(), FileDurability.SYSTEM)) {
      var receipts = SharedRollback.receipts(lock);
      var named = receipts.stream().filter(r -> r.id().equals(receiptId)).findFirst();
      if (named.isEmpty()) return declined(receiptId, RollbackOutcome.Reason.UNKNOWN_RECEIPT);
      var target = named.orElseThrow();
      var reason = unstaged(target);
      if (reason.isPresent()) return refusal(target, reason.orElseThrow());
      var stages = sharedDoneStages(receipts, target);
      if (stages.isEmpty()) return refusal(target, declined(receipts, target).orElseThrow());
      var rolledBack = new ArrayList<RollbackOutcome.StageRolledBack>();
      for (var stage : stages) {
        var result = reverseShared(lock, stage.id(), serversFile, serverName);
        if (result instanceof RollbackOutcome.SharedBlocked blocked) return blocked;
        if (result instanceof RollbackOutcome.Stopped stopped) {
          if (rolledBack.isEmpty()) return stopped;
          return stoppedStages(rolledBack, stopped);
        }
        var done = stageRolledBack(stage, (RollbackOutcome.RolledBack) result);
        rolledBack.add(done);
        finished.accept(done);
      }
      return new RollbackOutcome.StagesRolledBack(rolledBack, List.of());
    }
  }

  /// Use the recorded identity for both the offline and the sent inverse.
  private RollbackOutcome reverseShared(
      IndexFiles.SharedLock lock, String receiptId, String serversFile, String serverName)
      throws IOException {
    try {
      var selection = SharedRollback.inspectLocked(lock, receiptId);
      if (selection.result() instanceof SharedRollback.Blocked blocked) {
        return sharedBlocked(blocked);
      }
      var target = selection.target();
      if (target.indexOnly()) {
        var inverse = selection.offline();
        return new RollbackOutcome.RolledBack(
            inverse.id(), target.id(), history.receipts().directory() + "/" + inverse.id(), 0);
      }
      if (!target.server().equals(serverName)) {
        return declined(target.id(), RollbackOutcome.Reason.OTHER_SERVER);
      }
      return shared(lock, selection.sent(), serversFile);
    } catch (EngineIoException failure) {
      // A mixed live selection can fail the support proof before any receipt is allocated.
      if (failure.getCause() instanceof Refusal refusal) throw refusal;
      throw failure;
    }
  }

  /// Keep the shared causes distinct, including refresh boundaries and whole-unit dependencies.
  private static RollbackOutcome.SharedBlocked sharedBlocked(SharedRollback.Blocked blocked) {
    var evidence = new ArrayList<RollbackOutcome.SharedBlocker>();
    for (var blocker : blocked.blockers()) {
      var at = blocker.at();
      evidence.add(
          new RollbackOutcome.SharedBlocker(
              blocker.receiptId(),
              blocker.assembly(),
              blocker.dimension(),
              at.x(),
              at.y(),
              at.z(),
              blocker.cause().name().toLowerCase(Locale.ROOT),
              blocker.retained()));
    }
    return new RollbackOutcome.SharedBlocked(blocked.message(), evidence, blocked.firstToUndo());
  }

  /// The caller checked the whole world under this lock. Use the same live gate, selection, water
  /// proof, retries and submission as an ordinary rollback.
  RollbackOutcome shared(
      IndexFiles.SharedLock lock, SharedRollback.Sent checked, String serversFile)
      throws IOException {
    var store = history.receipts();
    var applied = checked.target();
    var undo = new Undo(applied, cells(store, applied), checked.index(), store.directory());
    var run = new Run(applied.id(), serversFile, applied.server(), false, _ -> {});
    var held = new Held(new Journal.Shared(lock, checked.ready()), store, List.of());
    return execute(run, held, undo, List.of());
  }

  /// Rolls back the apply receipt with the id on the server `serverName` of the `servers.json` at
  /// the path `serversFile`, which is relative to the site. The index lock is taken before the
  /// store is read and held until the rollback ends.
  public RollbackOutcome rollBack(String receiptId, String serversFile, String serverName)
      throws EngineIoException {
    return start(new Run(receiptId, serversFile, serverName, false, _ -> {}));
  }

  /// Rolls back every `done` stage receipt of the plan of the apply receipt with the id, last stage
  /// first, one rollback receipt for each, on the server `serverName` of the `servers.json` at the
  /// path `serversFile`. `finished` is handed each stage as soon as its rollback is done and
  /// unmerged, so that a caller whose run ends in an I/O failure at a later stage still has the
  /// stages that were rolled back.
  public RollbackOutcome rollBackStages(
      String receiptId,
      String serversFile,
      String serverName,
      Consumer<RollbackOutcome.StageRolledBack> finished)
      throws EngineIoException {
    return start(new Run(receiptId, serversFile, serverName, true, finished));
  }

  /// Under the index lock, finish any pending index change and reconcile outstanding receipts
  /// before evaluating the requested rollback.
  private RollbackOutcome start(Run run) throws EngineIoException {
    try (IndexFiles.Lock lock = history.lock()) {
      var pending = history.unsettled();
      if (pending.isPresent()) return new RollbackOutcome.Refused(List.of(pending.orElseThrow()));
      var store = history.receipts();
      Outcome<List<StoredReceipt>> read = IndexFiles.settled(lock, site, store);
      if (!(read instanceof Outcome.Done<List<StoredReceipt>>(var receipts))) {
        return new RollbackOutcome.Refused(Refusals.findings(read));
      }

      Outcome<Reconciler.Settled> reconciled =
          new Reconciler(history, lock, store, run.serversFile()).run(receipts);
      if (!(reconciled instanceof Outcome.Done<Reconciler.Settled>(var settled))) {
        return new RollbackOutcome.Refused(Refusals.findings(reconciled));
      }
      // Cells of an earlier transaction are still in the world, so the user sees to them before
      // anything is decided about the named receipt. Its receipt is settled, so the next run goes
      // on.
      if (!settled.notPutBack().isEmpty()) {
        return new RollbackOutcome.Refused(settled.notPutBack());
      }

      return decide(run, new Held(new Journal.Ordinary(lock), store, settled.receipts()));
    }
  }

  /// Selects the receipt or latest done stage, then checks local eligibility before looking up the
  /// requested server.
  private RollbackOutcome decide(Run run, Held held) throws EngineIoException {
    Optional<StoredReceipt> named =
        held.receipts().stream()
            .filter(receipt -> receipt.id().equals(run.receiptId()))
            .findFirst();
    if (named.isEmpty()) {
      return declined(run.receiptId(), RollbackOutcome.Reason.UNKNOWN_RECEIPT);
    }

    StoredReceipt applied = named.get();
    List<StoredReceipt> rest = List.of();
    if (run.stages()) {
      Optional<RollbackOutcome.Reason> unstaged = unstaged(applied);
      if (unstaged.isPresent()) {
        return refusal(applied, unstaged.get());
      }
      List<StoredReceipt> stages = doneStages(held.receipts(), applied);
      if (stages.isEmpty()) {
        // No stage is left to undo, so the named receipt is refused for what it is, as a rollback
        // without `--stage` would. It is not `done`, so a cause holds.
        return refusal(applied, declined(held.receipts(), applied).orElseThrow());
      }
      applied = stages.getFirst();
      rest = stages.subList(1, stages.size());
    }

    Undo undo;
    switch (check(held, applied)) {
      case Check.Stop stop -> {
        return stop.outcome();
      }
      case Check.Clear clear ->
          undo = new Undo(applied, clear.cells(), clear.view(), held.store().directory());
    }

    return execute(run, held, undo, rest);
  }

  /// Why the receipt that `--stage` names is not one of a staged plan: it is a rollback receipt, or
  /// an apply receipt with no `stage`.
  private static Optional<RollbackOutcome.Reason> unstaged(StoredReceipt named) {
    if (!(named.kind() instanceof StoredReceipt.Kind.Apply apply)) {
      return Optional.of(RollbackOutcome.Reason.NOT_AN_APPLY);
    }
    return apply.stage().isPresent()
        ? Optional.empty()
        : Optional.of(RollbackOutcome.Reason.NOT_STAGED);
  }

  /// An indexed inverse retires its target even when the original still says done.
  static List<StoredReceipt> sharedDoneStages(List<StoredReceipt> receipts, StoredReceipt target) {
    return doneStages(StageProgress.surviving(receipts), target);
  }

  /// The `done` stage receipts of the named receipt's plan that were sent to the named receipt's
  /// server, last stage first. A stage has at most one there: a stage is sent again to a server
  /// only once its latest receipt to that server is not `done`. A plan applied to two servers holds
  /// a `done` receipt of the same stage on each, and each server's stages are undone alone.
  private static List<StoredReceipt> doneStages(List<StoredReceipt> receipts, StoredReceipt named) {
    return receipts.stream()
        .filter(receipt ->
            receipt.planId().equals(named.planId())
                && receipt.server().equals(named.server())
                && receipt.status() instanceof StoredReceipt.Status.Done
                && stage(receipt).isPresent())
        .sorted(
            Comparator.comparingInt((StoredReceipt receipt) -> stage(receipt).getAsInt())
                .reversed())
        .toList();
  }

  /// The stage of an apply receipt, empty for a receipt of a plan with no stages and for a rollback
  /// receipt.
  private static OptionalInt stage(StoredReceipt receipt) {
    return receipt.kind() instanceof StoredReceipt.Kind.Apply apply
        ? apply.stage()
        : OptionalInt.empty();
  }

  /// What the decisions about a receipt come to: the outcome that stops the rollback, or the cells
  /// of the receipt's request when it can be rolled back.
  private sealed interface Check {
    /// The receipt cannot be rolled back, for the reason the outcome gives.
    record Stop(RollbackOutcome.Stopped outcome) implements Check {}

    /// No decision holds the receipt back on every server.
    ///
    /// @param view the accepted index covering the undo
    record Clear(Cells cells, IndexView view) implements Check {}
  }

  /// Checks receipt kind, status and stage first. A successful index read can establish `claimed`
  /// before the store is checked for later writes (`touched`) or supports (`dependent`). Either of
  /// those store findings takes precedence over an index refusal. Finally, a valid index can
  /// establish `touched` through later ownership changes or later writes where this receipt
  /// released ownership.
  private Check check(Held held, StoredReceipt applied) throws EngineIoException {
    String id = applied.id();
    Optional<RollbackOutcome.Reason> declined = declined(held.receipts(), applied);
    if (declined.isPresent()
        && (history.layout() == null || declined.get() != RollbackOutcome.Reason.LATER_STAGE)) {
      return new Check.Stop(refusal(applied, declined.get()));
    }

    Cells cells = cells(held.store(), applied);
    Reading<IndexView> reading = history.part(held.receipts(), cells.chunks());
    if (history.layout() != null)
      return worldCheck(held, applied, cells, reading, history.layout());
    if (reading instanceof Reading.Accepted<IndexView> index
        && RollbackDependents.claimedInIndex(index.value(), applied, cells)) {
      return new Check.Stop(new RollbackOutcome.Declined(id, RollbackOutcome.Reason.CLAIMED));
    }
    if (RollbackDependents.touchedByStore(held.store(), held.receipts(), applied, cells)) {
      return new Check.Stop(new RollbackOutcome.Declined(id, RollbackOutcome.Reason.TOUCHED));
    }
    Optional<String> dependent =
        RollbackDependents.dependentByStore(held.store(), held.receipts(), applied, cells);
    if (dependent.isPresent()) {
      return new Check.Stop(
          new RollbackOutcome.Declined(id, RollbackOutcome.Reason.DEPENDENT, dependent.get()));
    }

    return switch (reading) {
      case Reading.Refused<IndexView> refused ->
          new Check.Stop(
              new RollbackOutcome.Refused(List.of(refused.refusal().finding(Code.INDEX))));
      case Reading.Accepted<IndexView> index
          when RollbackDependents.touchedInIndex(index.value(), applied, cells)
              || RollbackDependents.releasedCellsTouchedByStore(
                  index.value(), held.store(), held.receipts(), applied, cells) ->
          new Check.Stop(new RollbackOutcome.Declined(id, RollbackOutcome.Reason.TOUCHED));
      case Reading.Accepted<IndexView> index -> new Check.Clear(cells, index.value());
    };
  }

  /// Keep the original refusal precedence while exposing the complete checked evidence.
  private Check worldCheck(
      Held held, StoredReceipt applied, Cells cells, Reading<IndexView> reading, WorldView layout)
      throws EngineIoException {
    var index = reading instanceof Reading.Accepted<IndexView>(var view) ? view : null;
    var evidence =
        WorldDependents.find(layout, held.store(), held.receipts(), applied, cells, index);
    var extra = evidence.blockerChunks();
    if (index != null && !extra.isEmpty()) {
      var extended = IndexReader.extend(layout, held.receipts(), index, extra);
      if (extended instanceof Reading.Refused<IndexView>(var refusal)) {
        return new Check.Stop(new RollbackOutcome.Refused(List.of(refusal.finding(Code.INDEX))));
      }
      evidence.includeOwners(
          ((Reading.Accepted<IndexView>) extended).value(), held.receipts(), extra);
    }
    var blockers = evidence.blockers();
    if (!blockers.isEmpty()) {
      var reason = evidence.reason();
      String placedAt =
          reason == RollbackOutcome.Reason.DEPENDENT
              ? blockers.stream()
                  .filter(blocker -> blocker.reason() == reason)
                  .findFirst()
                  .orElseThrow()
                  .receiptId()
              : applied.id();
      return new Check.Stop(
          new RollbackOutcome.Declined(
              applied.id(),
              reason,
              placedAt,
              Optional.empty(),
              held.store().directory(),
              blockers));
    }
    if (reading instanceof Reading.Refused<IndexView>(var refusal)) {
      return new Check.Stop(new RollbackOutcome.Refused(List.of(refusal.finding(Code.INDEX))));
    }
    return new Check.Clear(cells, ((Reading.Accepted<IndexView>) reading).value());
  }

  /// Declines the named receipt for what it is. It can be a failed apply or rollback that left
  /// cells, which the refusal then names, so that they can be asked about after the run that
  /// learned of them.
  private RollbackOutcome.Declined refusal(StoredReceipt receipt, RollbackOutcome.Reason reason) {
    String directory = history.receipts().directory();
    return new RollbackOutcome.Declined(
        receipt.id(),
        reason,
        receipt.id(),
        NotPutBack.finding(directory, receipt.id(), receipt.status()),
        directory,
        List.of());
  }

  private RollbackOutcome.Declined declined(String id, RollbackOutcome.Reason reason) {
    return new RollbackOutcome.Declined(
        id, reason, id, Optional.empty(), history.receipts().directory(), List.of());
  }

  /// A done rollback blocks a second undo even if the original still says `done`. The reader
  /// accepts that combination and reconciliation skips a rollback that already has `index`. Failed
  /// rollback receipts permit another attempt.
  private static Optional<RollbackOutcome.Reason> declined(
      List<StoredReceipt> receipts, StoredReceipt named) {
    if (!(named.kind() instanceof StoredReceipt.Kind.Apply)) {
      return Optional.of(RollbackOutcome.Reason.NOT_AN_APPLY);
    }
    if (named.status() instanceof StoredReceipt.Status.RolledBack) {
      return Optional.of(RollbackOutcome.Reason.ALREADY_ROLLED_BACK);
    }
    for (StoredReceipt receipt : receipts) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback
          && rollback.rollsBack().equals(named.id())
          && receipt.status() instanceof StoredReceipt.Status.Done) {
        return Optional.of(RollbackOutcome.Reason.ALREADY_ROLLED_BACK);
      }
    }
    if (!(named.status() instanceof StoredReceipt.Status.Done)) {
      return Optional.of(RollbackOutcome.Reason.NOT_DONE);
    }
    return laterStageDone(receipts, named)
        ? Optional.of(RollbackOutcome.Reason.LATER_STAGE)
        : Optional.empty();
  }

  /// Whether an apply receipt of the same plan sent to the same server with a greater `stage` is
  /// `done`. A receipt of a plan with no stages has none, and a stage another server holds says
  /// nothing about the stages this server's world holds.
  private static boolean laterStageDone(List<StoredReceipt> receipts, StoredReceipt named) {
    OptionalInt stage = stage(named);
    return stage.isPresent()
        && receipts.stream()
            .anyMatch(receipt ->
                receipt.planId().equals(named.planId())
                    && receipt.server().equals(named.server())
                    && receipt.status() instanceof StoredReceipt.Status.Done
                    && stage(receipt).isPresent()
                    && stage(receipt).getAsInt() > stage.getAsInt());
  }

  /// The dimension and the positions of the receipt's request, read from its `request.json`, and
  /// the rollback's chunks, which add the chunks of the cells its plan adopted and the chunks that
  /// held the records its releases retired. Reconciliation unmerges by the same chunks.
  static Cells cells(ReceiptStore store, StoredReceipt applied) throws EngineIoException {
    var positions = new LinkedHashSet<Position>();
    var eligible = new LinkedHashSet<Position>();
    var hasWater =
        new boolean[] {!applied.indexOnly() && !applied.sentRequest().runningWater().isEmpty()};
    var soil = new RollbackOutcome.Soil[] {RollbackOutcome.Soil.ABSENT};
    ReceiptStore.Walked outline =
        store.walk(
            applied,
            cell -> {
              positions.add(cell.at());
              if (Cell.airOrRunningWater(cell.write())) eligible.add(cell.at());
              if (cell.write().block().equals("minecraft:water")) hasWater[0] = true;
              if (ContentEquality.isTurningSoil(cell.expect())
                  || ContentEquality.isTurningSoil(cell.write())) {
                soil[0] = RollbackOutcome.Soil.PRESENT;
              }
            });

    var chunks = new TreeMap<String, Chunk>(CodePointOrder.INSTANCE);
    for (Position at : positions) {
      Chunk chunk = Chunk.of(outline.dimension(), at);
      chunks.putIfAbsent(chunk.path(), chunk);
    }

    var released = new TreeSet<String>(CodePointOrder.INSTANCE);
    if (applied.kind() instanceof StoredReceipt.Kind.Apply apply) {
      for (StoredReceipt.ConfirmChunk adopted : apply.confirmChunks()) {
        var chunk = new Chunk(outline.dimension(), adopted.cx(), adopted.cz());
        chunks.putIfAbsent(chunk.path(), chunk);
      }
      for (StoredReceipt.ConfirmChunk held : apply.releaseChunks()) {
        var chunk = new Chunk(outline.dimension(), held.cx(), held.cz());
        chunks.putIfAbsent(chunk.path(), chunk);
        released.add(chunk.path());
      }
    }

    return new Cells(
        outline.dimension(),
        positions,
        List.copyOf(chunks.values()),
        released,
        eligible,
        hasWater[0],
        soil[0]);
  }

  /// Checks the selected server and its gate before preparing a receipt. Index-only rollback
  /// completes locally after the gate. A sent rollback reads the block packs once and reuses their
  /// post properties across stages.
  private RollbackOutcome execute(Run run, Held held, Undo undo, List<StoredReceipt> rest)
      throws EngineIoException {
    Outcome<ServersFile.Selected> found =
        ServersFile.find(site, run.serversFile(), run.serverName());
    if (!(found instanceof Outcome.Done<ServersFile.Selected>(var selected))) {
      return new RollbackOutcome.Refused(Refusals.findings(found));
    }

    Servers.Server server = selected.server();
    Optional<RollbackOutcome.Stopped> declined = onServer(held, undo, run.serverName(), server);
    if (declined.isPresent()) {
      return declined.get();
    }

    Outcome<Optional<byte[]>> gate = gate(run, undo, selected);
    if (!(gate instanceof Outcome.Done<Optional<byte[]>>(var review))) {
      return new RollbackOutcome.Refused(Refusals.findings(gate));
    }

    if (undo.applied().indexOnly()) {
      var unposted = new Target(run.serverName(), server, EMPTY, EMPTY, review);
      return unsent(held, undo, unposted, List.of()).outcome();
    }

    Outcome<Families> packs =
        history.layout() == null
            ? ComponentRegistry.read(site)
            : ComponentRegistry.read(history.layout());
    if (!(packs instanceof Outcome.Done<Families>(var blockPacks))) {
      return new RollbackOutcome.Refused(Refusals.findings(packs));
    }

    var target =
        new Target(
            run.serverName(),
            server,
            Fidelity.posts(blockPacks.families()),
            Fidelity.corners(blockPacks.families()),
            review);
    Step first = send(held, undo, target);
    if (!(first instanceof Step.Done done) || !run.stages()) {
      return first.outcome();
    }

    return stages(held, undo.applied(), done, rest, run, target);
  }

  /// On a sandbox, refuses a server that is another server under another name by sharing the port
  /// of one that is not a sandbox, and gives no record. On a live server, runs the live gate and
  /// gives the record it read.
  private Outcome<Optional<byte[]>> gate(Run run, Undo undo, ServersFile.Selected selected)
      throws EngineIoException {
    Servers.Server server = selected.server();
    if (!server.sandbox()) {
      return (history.layout() == null
              ? LiveGate.rollback(site, undo.applied().planId())
              : LiveGate.rollback(history.layout(), undo.applied().planId()))
          .map(Optional::of);
    }

    return ServerRules.sharesPortWithLiveServer(server, selected.servers())
        ? new Outcome.Refused<>(
            List.of(ServerRules.serverFinding(run.serverName(), Cause.SAME_SERVER)))
        : new Outcome.Done<>(Optional.empty());
  }

  /// On a live target, require the original server name. On a sandbox, check for a live review
  /// before checking accepted drift. Undoing a live apply in a sandbox could mark its receipt
  /// rolled back while the live build remains.
  private Optional<RollbackOutcome.Stopped> onServer(
      Held held, Undo undo, String name, Servers.Server server) throws EngineIoException {
    StoredReceipt applied = undo.applied();
    String id = applied.id();

    if (!server.sandbox()) {
      return applied.server().equals(name)
          ? Optional.empty()
          : Optional.of(declined(id, RollbackOutcome.Reason.OTHER_SERVER));
    }
    if (held.store().holdsReview(applied)) {
      return Optional.of(declined(id, RollbackOutcome.Reason.LIVE_APPLY));
    }

    return undo.view().accepted(id)
        ? Optional.of(declined(id, RollbackOutcome.Reason.ACCEPTED))
        : Optional.empty();
  }

  /// Sends the rollback of the receipt: as it is on a sandbox, and on a live server without the
  /// cells that changed since the apply.
  private Step send(Held held, Undo undo, Target target) throws EngineIoException {
    // Resolve local ownership once, before reading the server or starting the expiry window.
    var restored =
        held.journal() instanceof Journal.Shared shared
            ? shared.ready().restoredWater()
            : RestoredWater.positions(
                site,
                held.store(),
                held.receipts(),
                undo.view(),
                undo.applied(),
                undo.cells().dimension(),
                undo.cells().positions());
    return target.review().isPresent()
        ? sendLive(held, undo, target, restored)
        : sendSandbox(held, undo, target, restored);
  }

  /// Uses the server's info tick to set the request's 600-tick expiry. Once the receipt is
  /// prepared, an unknown outcome leaves it `prepared` for reconciliation by key. Only a known
  /// `done` result allows the original apply to be marked rolled back and unmerged.
  private Step sendSandbox(Held held, Undo undo, Target target, Set<Position> restored)
      throws EngineIoException {
    ReceiptStore store = held.store();
    var result =
        LiveRollback.sandbox(
            target.server(), undo.applied(), store.request(undo.applied()), undo.directory());
    if (result instanceof Outcome.Refused<LiveRollback.Readback> refused) {
      return new Step.Stopped(new RollbackOutcome.Refused(refused.findings()));
    }
    var readback = ((Outcome.Done<LiveRollback.Readback>) result).value();
    return switch (Answers.info(target.server())) {
      case Outcome.Refused<Info> refused ->
          new Step.Stopped(new RollbackOutcome.Refused(refused.findings()));
      case Outcome.Done<Info> read -> {
        var checked = RollbackWater.check(target.server(), read.value(), undo, readback);
        if (checked instanceof Outcome.Refused<RollbackWater> refused) {
          yield new Step.Stopped(new RollbackOutcome.Refused(refused.findings()));
        }
        RollbackWater water = ((Outcome.Done<RollbackWater>) checked).value();
        var candidate = prepare(held, undo, target, read.value(), readback, restored, water);
        if (candidate.isEmpty() && water == RollbackWater.AVAILABLE) {
          water = RollbackWater.TOO_LARGE;
          candidate = prepare(held, undo, target, read.value(), readback, restored, water);
        }
        if (candidate.isEmpty()) {
          yield new Step.Stopped(new RollbackOutcome.Refused(tooLarge(undo)));
        }
        water.warn(undo, warned);
        StoredReceipt prepared = candidate.orElseThrow().publish();

        yield switch (Submission.run(
            target.server(),
            prepared,
            store.requestBytes(prepared),
            water.profile(),
            store.directory())) {
          case Submission.Result.Open open ->
              new Step.Stopped(new RollbackOutcome.Refused(open.findings()));
          case Submission.Result.Ended ended -> {
            StoredReceipt completed = store.complete(prepared, ended.status());
            if (!(completed.status() instanceof StoredReceipt.Status.Done)) {
              yield new Step.Stopped(
                  new RollbackOutcome.Refused(water.findings(undo, completed, ended.findings())));
            }
            yield finish(held, undo, completed);
          }
        };
      }
    };
  }

  /// The bound is checked on the exact bytes before a receipt is published or a key sent.
  private Optional<ReceiptStore.PendingRollback> prepare(
      Held held,
      Undo undo,
      Target target,
      Info info,
      LiveRollback.Readback readback,
      Set<Position> restored,
      RollbackWater water)
      throws EngineIoException {
    var extras = extras(target, readback, restored, water);
    var claims = held.journal() instanceof Journal.Shared shared ? shared.evidence(extras) : null;
    return held.store()
        .rollbackWithin(
            undo.applied(),
            target.name(),
            info.tick() + ServerRules.EXPIRY_TICKS,
            target.posts(),
            target.corners(),
            RequestMasks.Form.of(info),
            extras,
            maxBodyBytes,
            claims);
  }

  /// Neither the relaxed nor the exact request fits, so the apply receipt remains available.
  private List<Finding> tooLarge(Undo undo) {
    var place =
        new org.assemblyengine.engine.core.Place.WholeFile(
            history.receipts().directory() + "/" + undo.applied().id());
    return List.of(new Finding.Plain(Code.APPLY_REFUSED, Cause.BODY_TOO_LARGE, place));
  }

  /// How one attempt of a live rollback ended: with the step that ends the rollback, or with a
  /// failed receipt and the cells to leave standing in the next attempt.
  private sealed interface Attempt {
    /// The rollback ended.
    record Ended(Step step) implements Attempt {}

    /// The mod named blocks that would lose their support, so another receipt goes without the
    /// cells beside them.
    ///
    /// @param places the cells the mod named in every failure of this run so far
    /// @param failed the attempt that named them, empty before the first attempt
    record Again(Held held, Set<Position> places, Optional<Failed> failed) implements Attempt {}

    /// An attempt whose transaction the mod failed for a block that would lose its support.
    ///
    /// @param sent which of the two selections the attempt sent
    /// @param left how many cells that selection left
    /// @param findings the failure as the run reports it, if the same selection leaves no more
    record Failed(RollbackWater sent, int left, List<Finding> findings) {
      boolean leavesNoMore(LiveRollback.Readback read) {
        return read.select(sent).left().size() <= left;
      }
    }
  }

  /// What every attempt of one live rollback shares.
  ///
  /// @param request the request of the apply receipt being undone
  /// @param masks the masks the changed cells are found by ([ReceiptStore#judgingMasks])
  /// @param restored the earlier ownership proven before the first read
  private record LiveRun(
      Undo undo,
      Target target,
      TransactionRequest request,
      Map<String, Mask> masks,
      Set<Position> restored) {}

  /// Sends the rollback of the receipt to a live server, one attempt after another. An attempt
  /// follows a failure only when the mod named a place beside a cell it sent. Every later selection
  /// leaves the units beside the named places, so the units of the request bound the attempts.
  private Step sendLive(Held held, Undo undo, Target target, Set<Position> restored)
      throws EngineIoException {
    TransactionRequest request = held.store().request(undo.applied());
    var run =
        new LiveRun(
            undo, target, request, ReceiptStore.judgingMasks(request, target.posts()), restored);

    Attempt attempt = attempt(new Attempt.Again(held, Set.of(), Optional.empty()), run);
    while (attempt instanceof Attempt.Again again) {
      attempt = attempt(again, run);
    }

    return ((Attempt.Ended) attempt).step();
  }

  /// Reads the live cells afresh and accounts for support places from earlier failures. A retry
  /// stops with the previous failure when the selection that attempt sent now leaves no more cells,
  /// which takes cells that match again: an unchanged world always leaves more. The other selection
  /// says nothing about this, since it can leave fewer all along. If every cell stays in both
  /// selections, complete an unsent receipt.
  private Attempt attempt(Attempt.Again from, LiveRun run) throws EngineIoException {
    Target target = run.target();
    long cells = run.request().cellCount();
    return switch (LiveRollback.left(
        target.server(),
        run.undo().applied(),
        run.request(),
        run.masks(),
        from.places(),
        run.undo().directory())) {
      case Outcome.Refused<LiveRollback.Readback> refused -> stopped(refused.findings());
      case Outcome.Done<LiveRollback.Readback> read
          when from.failed().filter(failed -> failed.leavesNoMore(read.value())).isPresent() ->
          stopped(from.failed().orElseThrow().findings());
      case Outcome.Done<LiveRollback.Readback> read
          when read.value().left().size() == cells && read.value().withWater().size() == cells ->
          new Attempt.Ended(unsent(from.held(), run.undo(), target, read.value().left()));
      case Outcome.Done<LiveRollback.Readback> read -> expiring(from, run, read.value());
    };
  }

  /// Takes the server's info after the reads, since a request expires 600 ticks after the tick it
  /// answers and the reads of a large rollback can take longer than that.
  private Attempt expiring(Attempt.Again from, LiveRun run, LiveRollback.Readback readback)
      throws EngineIoException {
    return switch (Answers.info(run.target().server())) {
      case Outcome.Refused<Info> refused -> stopped(refused.findings());
      case Outcome.Done<Info> read -> {
        var checked =
            RollbackWater.check(run.target().server(), read.value(), run.undo(), readback);
        if (checked instanceof Outcome.Refused<RollbackWater> refused) {
          yield stopped(refused.findings());
        }
        RollbackWater water = ((Outcome.Done<RollbackWater>) checked).value();
        yield submit(from, run, read.value(), readback, water);
      }
    };
  }

  /// Prepares the rollback receipt of an attempt, for the server that answered `info`, and follows
  /// its transaction.
  private Attempt submit(
      Attempt.Again from,
      LiveRun run,
      Info info,
      LiveRollback.Readback readback,
      RollbackWater water)
      throws EngineIoException {
    Target target = run.target();
    ReceiptStore store = from.held().store();
    var selected = readback.select(water);
    boolean allLeft = selected.left().size() == run.request().cellCount();
    Optional<ReceiptStore.PendingRollback> candidate = Optional.empty();
    if (!allLeft) {
      candidate = prepare(from.held(), run.undo(), target, info, selected, run.restored(), water);
      if (candidate.isEmpty() && water == RollbackWater.AVAILABLE) {
        return submit(from, run, info, readback, RollbackWater.TOO_LARGE);
      }
    }
    if (allLeft) {
      water.warn(run.undo(), warned);
      return new Attempt.Ended(unsent(from.held(), run.undo(), target, selected.left()));
    }
    if (candidate.isEmpty()) {
      return stopped(tooLarge(run.undo()));
    }
    water.warn(run.undo(), warned);
    StoredReceipt prepared = candidate.orElseThrow().publish();
    return switch (Submission.run(
        target.server(),
        prepared,
        store.requestBytes(prepared),
        water.profile(),
        store.directory())) {
      case Submission.Result.Open open -> stopped(open.findings());
      case Submission.Result.Ended ended -> {
        var completed = store.complete(prepared, ended.status());
        var findings = water.findings(run.undo(), completed, ended.findings());
        yield ended(
            from,
            run,
            new Attempt.Failed(water, selected.left().size(), findings),
            selected.left(),
            completed);
      }
    };
  }

  /// Keep the observations of this attempt and the earlier ownership evidence separate. Only the
  /// latter can authorize running water in a later comparison of the restored writes.
  private static ReceiptStore.RollbackExtras extras(
      Target target, LiveRollback.Readback readback, Set<Position> restored, RollbackWater water) {
    return new ReceiptStore.RollbackExtras(
        readback.left(),
        new ReceiptStore.Review(target.review()),
        readback.expectations(),
        restored,
        water == RollbackWater.AVAILABLE);
  }

  /// Retries a support failure only if a reported position borders a cell sent in this attempt.
  /// Retain the failed receipt and accumulate the reported positions for the next read.
  private Attempt ended(
      Attempt.Again from,
      LiveRun run,
      Attempt.Failed attempted,
      List<RollbackOutcome.LeftCell> left,
      StoredReceipt completed)
      throws EngineIoException {
    if (completed.status() instanceof StoredReceipt.Status.Done) {
      return new Attempt.Ended(finish(from.held(), run.undo(), completed));
    }

    Set<Position> places = supportPlaces(completed.status());
    if (!LiveRollback.nameSentCell(run.request(), left, places)) {
      return stopped(attempted.findings());
    }

    var receipts = new ArrayList<>(from.held().receipts());
    receipts.add(completed);
    var together = new LinkedHashSet<>(from.places());
    together.addAll(places);

    return new Attempt.Again(from.held().withReceipts(receipts), together, Optional.of(attempted));
  }

  /// The cells a failure of a transaction names when its cause is that a block would lose its
  /// support, and otherwise none.
  private static Set<Position> supportPlaces(StoredReceipt.Status status) {
    var places = new LinkedHashSet<Position>();
    if (status instanceof StoredReceipt.Status.Failed(var result)
        && result.progress() instanceof Progress.Failed failed
        && failed.failure().code() == FailureCode.SUPPORT_REMOVED) {
      for (Place place : failed.failure().places()) {
        if (place instanceof Place.AtCell(var cell)) {
          places.add(cell);
        }
      }
    }

    return places;
  }

  /// An attempt that ends the rollback with the findings.
  private static Attempt stopped(List<Finding> findings) {
    return new Attempt.Ended(new Step.Stopped(new RollbackOutcome.Refused(findings)));
  }

  /// Completes a rollback locally when there are no cells to restore or live reads leave them all
  /// in place. The receipt still records the change before the ownership unmerge.
  private Step unsent(Held held, Undo undo, Target target, List<RollbackOutcome.LeftCell> left)
      throws EngineIoException {
    ReceiptStore store = held.store();
    if (held.journal() instanceof Journal.Shared shared) {
      var extras = target.extras(left);
      var prepared = store.prepareSharedUnsent(undo.applied(), extras, shared.evidence(extras));
      return publishShared(held, undo, shared, prepared);
    }
    StoredReceipt prepared =
        store.prepareUnsentRollback(undo.applied(), target.name(), target.extras(left));
    StoredReceipt completed =
        store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));

    return finish(held, undo, completed);
  }

  /// Marks the apply receipt `rolled_back` after the rollback receipt is durably `done`. The
  /// ownership change follows. If it stops short, reconciliation can finish the unmerge without
  /// submitting the transaction again.
  private Step finish(Held held, Undo undo, StoredReceipt completed) throws EngineIoException {
    if (held.journal() instanceof Journal.Shared shared)
      return publishShared(held, undo, shared, completed);
    StoredReceipt applied = undo.applied();
    StoredReceipt rolledBack = held.store().markRolledBack(applied, completed);

    var current = new ArrayList<StoredReceipt>(held.receipts().size() + 1);
    for (StoredReceipt receipt : held.receipts()) {
      current.add(receipt.id().equals(applied.id()) ? rolledBack : receipt);
    }
    current.add(completed);

    return finished(
        held,
        undo,
        completed,
        unmerge(held.withReceipts(current), rolledBack, completed, undo.cells()));
  }

  /// A shared target changes status inside the pending decision, after both chunk types verify.
  private Step publishShared(Held held, Undo undo, Journal.Shared shared, StoredReceipt receipt)
      throws EngineIoException {
    try {
      var committed = Planner.publishSharedWrite(shared.lock(), receipt);
      return finished(held, undo, committed, held.store().checked());
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(held.store().directory(), "publishing shared inverse", e);
    }
  }

  /// Report the selection only after the index and target have been updated.
  private static Step finished(
      Held held, Undo undo, StoredReceipt completed, Outcome<List<StoredReceipt>> recorded) {
    var applied = undo.applied();
    return switch (recorded) {
      case Outcome.Refused<List<StoredReceipt>> refused ->
          new Step.Stopped(new RollbackOutcome.Refused(refused.findings()));
      case Outcome.Done<List<StoredReceipt>> made ->
          new Step.Done(
              new RollbackOutcome.RolledBack(
                  completed.id(),
                  applied.id(),
                  held.store().directory() + "/" + completed.id(),
                  completed.request().cellCount(),
                  completed.kind() instanceof StoredReceipt.Kind.Rollback kind
                      ? kind.left()
                      : List.of(),
                  undo.cells().soil()),
              made.value());
    };
  }

  /// Unmerges the apply receipt by its done rollback receipt under the index lock the rollback took
  /// first. Refuses with the `AE5003` finding when the partial read refuses, which leaves the
  /// rollback receipt done without `index` for reconciliation to settle.
  private Outcome<List<StoredReceipt>> unmerge(
      Held current, StoredReceipt applied, StoredReceipt rollback, Cells cells)
      throws EngineIoException {
    return switch (history.part(current.receipts(), cells.chunks())) {
      case Reading.Refused<IndexView> refused ->
          new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
      case Reading.Accepted<IndexView> index ->
          new Outcome.Done<>(
              List.copyOf(
                  IndexFiles.commit(
                      ((Journal.Ordinary) current.journal()).lock(),
                      site,
                      current.store(),
                      current.receipts(),
                      IndexChange.unmerge(index.value(), applied, rollback, cells.chunks()))));
    };
  }

  /// Goes on from the stage rolled back to the `done` stages before it, one at a time, each decided
  /// from the receipts and the index as the stage after it left them, and stops at the first that
  /// does not end `done`.
  private RollbackOutcome stages(
      Held held,
      StoredReceipt first,
      Step.Done firstDone,
      List<StoredReceipt> rest,
      Run run,
      Target target)
      throws EngineIoException {
    var rolledBack = new ArrayList<RollbackOutcome.StageRolledBack>();
    rolledBack.add(stageRolledBack(first, firstDone.outcome()));
    run.finished().accept(rolledBack.getFirst());

    Held current = held.withReceipts(firstDone.receipts());
    for (StoredReceipt next : rest) {
      Step step = nextStage(current, next, target);
      switch (step) {
        case Step.Stopped stopped -> {
          return stoppedStages(rolledBack, stopped.outcome());
        }
        case Step.Done done -> {
          rolledBack.add(stageRolledBack(next, done.outcome()));
          run.finished().accept(rolledBack.getLast());
          current = current.withReceipts(done.receipts());
        }
      }
    }

    return new RollbackOutcome.StagesRolledBack(rolledBack, List.of());
  }

  /// Retain the blocker evidence and all stages committed before the refusal.
  private static RollbackOutcome stoppedStages(
      List<RollbackOutcome.StageRolledBack> rolledBack, RollbackOutcome.Stopped stopped) {
    var declined =
        stopped instanceof RollbackOutcome.Declined refusal
            ? Optional.of(refusal)
            : Optional.<RollbackOutcome.Declined>empty();
    return new RollbackOutcome.StagesRolledBack(rolledBack, stopped.findings(), declined);
  }

  /// The decisions about one more stage on the server already chosen, and its rollback.
  private Step nextStage(Held current, StoredReceipt next, Target target) throws EngineIoException {
    return switch (check(current, next)) {
      case Check.Stop stop -> new Step.Stopped(stop.outcome());
      case Check.Clear clear -> {
        var undo = new Undo(next, clear.cells(), clear.view(), current.store().directory());
        Optional<RollbackOutcome.Stopped> refused =
            onServer(current, undo, target.name(), target.server());

        yield refused.isPresent() ? new Step.Stopped(refused.get()) : send(current, undo, target);
      }
    };
  }

  /// The stage receipt's rollback as the stream reports it.
  private static RollbackOutcome.StageRolledBack stageRolledBack(
      StoredReceipt stage, RollbackOutcome.RolledBack done) {
    return new RollbackOutcome.StageRolledBack(
        stage(stage).getAsInt(),
        done.receiptId(),
        done.rolledBack(),
        done.path(),
        done.cells(),
        done.left(),
        done.soil());
  }
}
