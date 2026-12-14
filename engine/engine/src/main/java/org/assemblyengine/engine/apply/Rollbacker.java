package org.assemblyengine.engine.apply;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.apply.server.Submission;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.RollbackOutcome;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Families;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.engine.store.ServersFile;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Rolls back a done apply receipt on a server: the rollback pipeline. The transaction is built
/// from the receipt store and one read of the site's block pack data, which names the post property
/// of each block that has one in the masks. It works after the mod has dropped its journal and
/// after the plan has been removed: no plan file is read and no extension is loaded. It is sent
/// through the same submission as an apply, and it writes a new receipt. Once that receipt is done,
/// the apply receipt is unmerged from the ownership index.
///
/// The steps run in this order, and the first refusal ends the run:
///
/// 1. `start` takes the index lock before it reads the receipt store and holds it until the
///    rollback ends.
/// 2. `start` then settles every receipt the store holds without `index`, as an apply does at its
///    third step, so a receipt that is `prepared` or has no `index` is never what the rollback
///    refuses.
/// 3. `decide` and `check` decide from the settled receipts and the index alone whether the receipt
///    can be rolled back, before `servers.json` is read and before any request.
///    [RollbackDependents] answers the questions about later applies.
/// 4. `execute` makes the decisions that depend on the server, with `onServer` and `gate`. On a
///    sandbox it refuses a live apply's receipt, which the rollback would mark rolled back while
///    the live world keeps the build, a receipt with accepted drift, and a sandbox that shares the
///    port of a server that is not one. On a live server it refuses a receipt sent to another
///    server, and runs the live gate.
/// 5. `execute` then reads the site's block pack data once.
/// 6. `send` prepares the rollback receipt, sends its transaction and completes the receipt, and
///    `finish` moves the apply receipt to `rolled_back` and unmerges it from the index.
///
/// On a sandbox a cell that changed since the apply fails the transaction. On a live server,
/// [LiveRollback] reads the cells first and the rollback leaves those that changed as they are, so
/// that what players built never stops a rollback and is never overwritten. When the mod says a
/// block no cell names would lose its support, the rollback writes a new receipt that also leaves
/// the cells holding it up.
///
/// A stage receipt is refused while a later stage of its plan is `done`. A rollback with `--stage`
/// rolls back every `done` stage of the receipt's plan, last first, each as a rollback of that
/// receipt alone, and stops at the first that does not end `done`.
public final class Rollbacker {
  // The posts of the target of an index-only receipt, which sends no request and so reads no block
  // pack data.
  private static final SortedMap<String, String> EMPTY = new TreeMap<>();

  private final Path site;

  /// A rollback client for the site directory.
  public Rollbacker(Path site) {
    this.site = site;
  }

  /// What the steps after the store is read need: the receipt to roll back, where the server is,
  /// and whether the run rolls back every `done` stage of the receipt's plan.
  private record Run(
      String receiptId,
      String serversFile,
      String serverName,
      boolean stages,
      Consumer<RollbackOutcome.StageRolledBack> finished) {}

  /// What the rollback holds once reconciliation is done: the index lock, the store, and its
  /// receipts as reconciliation, or the rollback of the stage before, left them.
  private record Held(IndexFiles.Lock lock, ReceiptStore store, List<StoredReceipt> receipts) {
    /// The same lock and store with later receipts.
    Held withReceipts(List<StoredReceipt> later) {
      return new Held(lock, store, later);
    }
  }

  /// The apply receipt being undone and its cells, and whether an acceptance of drift holds a
  /// record it merged, which only a rollback on a sandbox refuses.
  private record Undo(StoredReceipt applied, Cells cells, boolean accepted) {}

  /// The server a rollback is sent to, the post property of each block that has one, by block id,
  /// which the rollback's masks add, and the bytes of the record the gate read when the server is
  /// live.
  private record Target(
      String name,
      Servers.Server server,
      SortedMap<String, String> posts,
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

    /// The rollback transaction ended `done` and the receipt is unmerged from the index; `receipts`
    /// are the receipts of the store as that left them.
    record Done(RollbackOutcome.RolledBack outcome, List<StoredReceipt> receipts) implements Step {}

    /// The rollback did not go on, for the reason the outcome gives.
    record Stopped(RollbackOutcome.Stopped outcome) implements Step {}
  }

  /// The cells of the apply receipt's request, its dimension and its positions, and the rollback's
  /// chunks: those of the positions and those of the receipt's `confirm_chunks` and
  /// `release_chunks`.
  ///
  /// @param released the paths of the chunk files of the receipt's `release_chunks`
  record Cells(
      String dimension, Set<Position> positions, List<Chunk> chunks, Set<String> released) {}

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

  /// Step 1: takes the index lock, reads the receipt store, and settles each receipt the store
  /// holds without `index` before any decision of the rollback, by the same code as apply's third
  /// step.
  private RollbackOutcome start(Run run) throws EngineIoException {
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      var store = new ReceiptStore(site);
      Outcome<List<StoredReceipt>> read = IndexFiles.settled(lock, site, store);
      if (!(read instanceof Outcome.Done<List<StoredReceipt>>(var receipts))) {
        return new RollbackOutcome.Refused(Refusals.findings(read));
      }

      Outcome<Reconciler.Settled> reconciled =
          new Reconciler(site, lock, store, run.serversFile()).run(receipts);
      if (!(reconciled instanceof Outcome.Done<Reconciler.Settled>(var settled))) {
        return new RollbackOutcome.Refused(Refusals.findings(reconciled));
      }

      return decide(run, new Held(lock, store, settled.receipts()));
    }
  }

  /// Step 3: decides from the settled receipts and the index alone whether the receipt can be
  /// rolled back, before `servers.json` is read for the sandbox and before any request of the
  /// rollback's own.
  private RollbackOutcome decide(Run run, Held held) throws EngineIoException {
    Optional<StoredReceipt> named =
        held.receipts().stream()
            .filter(receipt -> receipt.id().equals(run.receiptId()))
            .findFirst();
    if (named.isEmpty()) {
      return new RollbackOutcome.Declined(run.receiptId(), RollbackOutcome.Reason.UNKNOWN_RECEIPT);
    }

    StoredReceipt applied = named.get();
    List<StoredReceipt> rest = List.of();
    if (run.stages()) {
      Optional<RollbackOutcome.Reason> unstaged = unstaged(applied);
      if (unstaged.isPresent()) {
        return new RollbackOutcome.Declined(run.receiptId(), unstaged.get());
      }
      List<StoredReceipt> stages = doneStages(held.receipts(), applied);
      if (stages.isEmpty()) {
        // No stage is left to undo, so the named receipt is refused for what it is, as a rollback
        // without `--stage` would. It is not `done`, so a cause holds.
        return new RollbackOutcome.Declined(run.receiptId(), declined(held, applied).orElseThrow());
      }
      applied = stages.getFirst();
      rest = stages.subList(1, stages.size());
    }

    Undo undo;
    switch (check(held, applied)) {
      case Check.Stop stop -> {
        return stop.outcome();
      }
      case Check.Clear clear -> undo = new Undo(applied, clear.cells(), clear.accepted());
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
    /// @param accepted whether an acceptance of drift retired a record the receipt merged
    record Clear(Cells cells, boolean accepted) implements Check {}
  }

  /// The decisions about the receipt from the receipts as they stand and the index, in this order:
  ///
  /// 1. the reasons the receipts alone give;
  /// 2. a later scoped claim the index holds on a cell of the request;
  /// 3. a later apply in the store that wrote a cell of the request;
  /// 4. a later apply in the store whose supports stand on a cell of the request;
  /// 5. a refusal of the index read;
  /// 6. later changes to ownership the receipt merged, or a later apply that wrote a cell where
  ///    this receipt's release retired ownership.
  ///
  /// The reason `claimed` reads the index, so it is decided before the reasons the store decides; a
  /// read that refuses leaves it unheld, and the refusal comes after them.
  private Check check(Held held, StoredReceipt applied) throws EngineIoException {
    String id = applied.id();
    Optional<RollbackOutcome.Reason> declined = declined(held, applied);
    if (declined.isPresent()) {
      return new Check.Stop(new RollbackOutcome.Declined(id, declined.get()));
    }

    Cells cells = cells(held.store(), applied);
    Reading<IndexView> reading = IndexReader.part(site, held.receipts(), cells.chunks());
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
      case Reading.Accepted<IndexView> index -> new Check.Clear(cells, index.value().accepted(id));
    };
  }

  /// Why the receipt cannot be rolled back, given the receipts as reconciliation left them.
  /// Reconciliation leaves every apply receipt `done` and merged, `failed` or `rolled_back`, and no
  /// rollback receipt `prepared`. It leaves a done rollback receipt that has `index` and names a
  /// receipt still `done`: the reader accepts that store and the engine never writes it, so a
  /// second rollback is declined as `rolled_back` rather than undoing the cells twice. A rollback
  /// that failed does not count: it is what a retry follows.
  private static Optional<RollbackOutcome.Reason> declined(Held held, StoredReceipt named) {
    if (!(named.kind() instanceof StoredReceipt.Kind.Apply)) {
      return Optional.of(RollbackOutcome.Reason.NOT_AN_APPLY);
    }
    if (named.status() instanceof StoredReceipt.Status.RolledBack) {
      return Optional.of(RollbackOutcome.Reason.ALREADY_ROLLED_BACK);
    }
    for (StoredReceipt receipt : held.receipts()) {
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback rollback
          && rollback.rollsBack().equals(named.id())
          && receipt.status() instanceof StoredReceipt.Status.Done) {
        return Optional.of(RollbackOutcome.Reason.ALREADY_ROLLED_BACK);
      }
    }
    if (!(named.status() instanceof StoredReceipt.Status.Done)) {
      return Optional.of(RollbackOutcome.Reason.NOT_DONE);
    }
    return laterStageDone(held.receipts(), named)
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
    ReceiptStore.Walked outline = store.walk(applied, cell -> positions.add(cell.at()));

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

    return new Cells(outline.dimension(), positions, List.copyOf(chunks.values()), released);
  }

  /// Steps 4 to 6 for the receipt decided on, and for the stages after it when `rest` has any. The
  /// first refusal ends the run.
  ///
  /// Step 4 reads the server from `servers.json`, makes the decisions that depend on it, on a
  /// sandbox whether it is another server under another name, and runs the live gate on a server
  /// not marked as a sandbox. An index-only receipt sends nothing, so the block pack data that
  /// masks a request is not read for it. Step 5 is one read of the site's block pack data once the
  /// server is chosen and before any request to it, whose findings refuse the rollback and whose
  /// families give the post property of each block that has one; a run with `--stage` makes the
  /// read once, for every stage it rolls back.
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
      var unposted = new Target(run.serverName(), server, EMPTY, review);
      return unsent(held, undo, unposted, List.of()).outcome();
    }

    Outcome<Families> packs = ComponentRegistry.read(site);
    if (!(packs instanceof Outcome.Done<Families>(var blockPacks))) {
      return new RollbackOutcome.Refused(Refusals.findings(packs));
    }

    var target = new Target(run.serverName(), server, posts(blockPacks), review);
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
      return LiveGate.rollback(site, undo.applied().planId()).map(Optional::of);
    }

    return ServerRules.sharesPortWithLiveServer(server, selected.servers())
        ? new Outcome.Refused<>(
            List.of(ServerRules.serverFinding(run.serverName(), Cause.SAME_SERVER)))
        : new Outcome.Done<>(Optional.empty());
  }

  /// The post property of each block of the families that has one, by block id.
  private static SortedMap<String, String> posts(Families families) {
    var posts = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (Family family : families.families()) {
      family.post().ifPresent(post -> posts.put(family.block(), post.property()));
    }

    return posts;
  }

  /// The decisions about one receipt that depend on the server: on a sandbox, a live apply's
  /// receipt and a receipt with accepted drift, and on a live server, a receipt sent to another
  /// server.
  private Optional<RollbackOutcome.Stopped> onServer(
      Held held, Undo undo, String name, Servers.Server server) throws EngineIoException {
    StoredReceipt applied = undo.applied();
    String id = applied.id();

    if (!server.sandbox()) {
      return applied.server().equals(name)
          ? Optional.empty()
          : Optional.of(new RollbackOutcome.Declined(id, RollbackOutcome.Reason.OTHER_SERVER));
    }
    if (held.store().holdsReview(applied)) {
      return Optional.of(new RollbackOutcome.Declined(id, RollbackOutcome.Reason.LIVE_APPLY));
    }

    return undo.accepted()
        ? Optional.of(new RollbackOutcome.Declined(id, RollbackOutcome.Reason.ACCEPTED))
        : Optional.empty();
  }

  /// Sends the rollback of the receipt: as it is on a sandbox, and on a live server without the
  /// cells that changed since the apply.
  private Step send(Held held, Undo undo, Target target) throws EngineIoException {
    return target.review().isPresent()
        ? sendLive(held, undo, target)
        : sendSandbox(held, undo, target);
  }

  /// Prepares the rollback receipt, sends its transaction, waits for it to end and completes the
  /// receipt, then moves the apply receipt when the rollback is done and unmerges it from the
  /// index. The request expires 600 ticks after the server's info answer, and the receipt records
  /// the server's name. A failure to reach the server after the receipt is prepared leaves it
  /// `prepared`, since the key's fate is then unknown, for the next apply or rollback to reconcile.
  private Step sendSandbox(Held held, Undo undo, Target target) throws EngineIoException {
    ReceiptStore store = held.store();
    return switch (Answers.info(target.server())) {
      case Outcome.Refused<Info> refused ->
          new Step.Stopped(new RollbackOutcome.Refused(refused.findings()));
      case Outcome.Done<Info> read -> {
        StoredReceipt prepared =
            store.prepareRollback(
                undo.applied(),
                target.name(),
                read.value().tick() + ServerRules.EXPIRY_TICKS,
                target.posts());

        yield switch (Submission.run(target.server(), prepared, store.requestBytes(prepared))) {
          case Submission.Result.Open open ->
              new Step.Stopped(new RollbackOutcome.Refused(open.findings()));
          case Submission.Result.Ended ended -> {
            StoredReceipt completed = store.complete(prepared, ended.status());
            if (!(completed.status() instanceof StoredReceipt.Status.Done)) {
              yield new Step.Stopped(new RollbackOutcome.Refused(ended.findings()));
            }
            yield finish(held, undo, completed);
          }
        };
      }
    };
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
    /// @param left how many cells the attempt left
    /// @param findings the failure as the run reports it, if the next attempt leaves no more
    record Failed(int left, List<Finding> findings) {}
  }

  /// What every attempt of one live rollback shares.
  ///
  /// @param request the request of the apply receipt being undone
  /// @param masks the masks the rollback's request sends
  private record LiveRun(
      Undo undo, Target target, TransactionRequest request, Map<String, Mask> masks) {}

  /// Sends the rollback of the receipt to a live server, one attempt after another. An attempt is
  /// sent after a failure only when it leaves more cells than the failed attempt before it, so the
  /// units of the request bound the attempts.
  private Step sendLive(Held held, Undo undo, Target target) throws EngineIoException {
    TransactionRequest request = held.store().request(undo.applied());
    var run =
        new LiveRun(undo, target, request, ReceiptStore.rollbackMasks(request, target.posts()));

    Attempt attempt = attempt(new Attempt.Again(held, Set.of(), Optional.empty()), run);
    while (attempt instanceof Attempt.Again again) {
      attempt = attempt(again, run);
    }

    return ((Attempt.Ended) attempt).step();
  }

  /// One attempt: the reads that decide which cells to leave, which end the attempt with a receipt
  /// that sends nothing when every cell stays, and otherwise the submission of the rest. An attempt
  /// after a failure that leaves no more cells than the failed attempt before it ends the run with
  /// that failure. In a world that did not change between the two reads that cannot happen, since
  /// the next attempt leaves the unit of a cell beside the place the failure named; it happens when
  /// cells changed between the reads, and the stop bounds the attempts while they keep changing.
  /// The next rollback command reads afresh and can go on.
  private Attempt attempt(Attempt.Again from, LiveRun run) throws EngineIoException {
    Target target = run.target();
    return switch (LiveRollback.left(
        target.server(), run.undo().applied(), run.request(), run.masks(), from.places())) {
      case Outcome.Refused<List<RollbackOutcome.LeftCell>> refused -> stopped(refused.findings());
      case Outcome.Done<List<RollbackOutcome.LeftCell>> left
          when from.failed().filter(failed -> left.value().size() <= failed.left()).isPresent() ->
          stopped(from.failed().orElseThrow().findings());
      case Outcome.Done<List<RollbackOutcome.LeftCell>> left
          when left.value().size() == run.request().cellCount() ->
          new Attempt.Ended(unsent(from.held(), run.undo(), target, left.value()));
      case Outcome.Done<List<RollbackOutcome.LeftCell>> left -> expiring(from, run, left.value());
    };
  }

  /// Takes the server's info after the reads, since a request expires 600 ticks after the tick it
  /// answers and the reads of a large rollback can take longer than that.
  private Attempt expiring(Attempt.Again from, LiveRun run, List<RollbackOutcome.LeftCell> left)
      throws EngineIoException {
    return switch (Answers.info(run.target().server())) {
      case Outcome.Refused<Info> refused -> stopped(refused.findings());
      case Outcome.Done<Info> read ->
          submit(from, run, read.value().tick() + ServerRules.EXPIRY_TICKS, left);
    };
  }

  /// Prepares the rollback receipt of an attempt and follows its transaction.
  private Attempt submit(
      Attempt.Again from, LiveRun run, long notAfterTick, List<RollbackOutcome.LeftCell> left)
      throws EngineIoException {
    Target target = run.target();
    ReceiptStore store = from.held().store();
    StoredReceipt prepared =
        store.prepareRollback(
            run.undo().applied(), target.name(), notAfterTick, target.posts(), target.extras(left));

    return switch (Submission.run(target.server(), prepared, store.requestBytes(prepared))) {
      case Submission.Result.Open open -> stopped(open.findings());
      case Submission.Result.Ended ended ->
          ended(from, run, left, store.complete(prepared, ended.status()), ended.findings());
    };
  }

  /// What the end of an attempt's transaction comes to: the unmerge when it is done, another
  /// attempt when the mod names a block beside a cell the request sent, and otherwise the findings.
  private Attempt ended(
      Attempt.Again from,
      LiveRun run,
      List<RollbackOutcome.LeftCell> left,
      StoredReceipt completed,
      List<Finding> findings)
      throws EngineIoException {
    if (completed.status() instanceof StoredReceipt.Status.Done) {
      return new Attempt.Ended(finish(from.held(), run.undo(), completed));
    }

    Set<Position> places = supportPlaces(completed.status());
    if (!LiveRollback.nameSentCell(run.request(), left, places)) {
      return stopped(findings);
    }

    var receipts = new ArrayList<>(from.held().receipts());
    receipts.add(completed);
    var together = new LinkedHashSet<>(from.places());
    together.addAll(places);

    return new Attempt.Again(
        from.held().withReceipts(receipts),
        together,
        Optional.of(new Attempt.Failed(left.size(), findings)));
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

  /// A rollback with no cell to write back, which so sends no transaction: that of an index-only
  /// receipt, which also sends no request at all, not even the info a transaction's expiry is taken
  /// from, and that of a receipt whose every cell stays. The rollback receipt is prepared and then
  /// done at once, and the apply receipt is unmerged as for any rollback.
  private Step unsent(Held held, Undo undo, Target target, List<RollbackOutcome.LeftCell> left)
      throws EngineIoException {
    ReceiptStore store = held.store();
    StoredReceipt prepared =
        store.prepareUnsentRollback(undo.applied(), target.name(), target.extras(left));
    StoredReceipt completed =
        store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));

    return finish(held, undo, completed);
  }

  /// Moves the apply receipt to `rolled_back` once the rollback receipt is done and unmerges it
  /// from the index.
  private Step finish(Held held, Undo undo, StoredReceipt completed) throws EngineIoException {
    StoredReceipt applied = undo.applied();
    StoredReceipt rolledBack = held.store().markRolledBack(applied, completed);

    var current = new ArrayList<StoredReceipt>(held.receipts().size() + 1);
    for (StoredReceipt receipt : held.receipts()) {
      current.add(receipt.id().equals(applied.id()) ? rolledBack : receipt);
    }
    current.add(completed);

    return switch (unmerge(held.withReceipts(current), rolledBack, completed, undo.cells())) {
      case Outcome.Refused<List<StoredReceipt>> refused ->
          new Step.Stopped(new RollbackOutcome.Refused(refused.findings()));
      case Outcome.Done<List<StoredReceipt>> made ->
          new Step.Done(
              new RollbackOutcome.RolledBack(
                  completed.id(),
                  applied.id(),
                  ReceiptStore.RECEIPTS + "/" + completed.id(),
                  completed.request().cellCount(),
                  completed.kind() instanceof StoredReceipt.Kind.Rollback kind
                      ? kind.left()
                      : List.of()),
              made.value());
    };
  }

  /// Unmerges the apply receipt by its done rollback receipt under the index lock the rollback took
  /// first. Refuses with the `AE5003` finding when the partial read refuses, which leaves the
  /// rollback receipt done without `index` for reconciliation to settle.
  private Outcome<List<StoredReceipt>> unmerge(
      Held current, StoredReceipt applied, StoredReceipt rollback, Cells cells)
      throws EngineIoException {
    return switch (IndexReader.part(site, current.receipts(), cells.chunks())) {
      case Reading.Refused<IndexView> refused ->
          new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
      case Reading.Accepted<IndexView> index ->
          new Outcome.Done<>(
              List.copyOf(
                  IndexFiles.commit(
                      current.lock(),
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
          return new RollbackOutcome.StagesRolledBack(rolledBack, stopped.outcome().findings());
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

  /// The decisions about one more stage on the server already chosen, and its rollback.
  private Step nextStage(Held current, StoredReceipt next, Target target) throws EngineIoException {
    return switch (check(current, next)) {
      case Check.Stop stop -> new Step.Stopped(stop.outcome());
      case Check.Clear clear -> {
        var undo = new Undo(next, clear.cells(), clear.accepted());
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
        done.left());
  }
}
