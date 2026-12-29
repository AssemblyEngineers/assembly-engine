package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.core.game.HeldDropRefused;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Runs one accepted transaction, a tick at a time, on the server thread.
///
/// Before writing, check every expectation and look for unsupported neighbors of changed cells
/// ([SupportCheck]). Recheck each unit's expectations in the tick that writes it. Batches keep
/// whole units in request order. The cell limit, chunk limit and 20 ms tick budget are checked
/// between units.
///
/// Only one batch can await confirmation. Its changed chunks remain fenced from saves until its
/// journal flush is confirmed or it is restored. Confirmation advances `written` and lets the next
/// batch start. Failure handling restores the batch in memory first, then reads the confirmed
/// batches from the journal and restores them newest first. With `transaction_item_drops` enabled,
/// the journal's durable `done` record precedes release of held item drops, which precedes
/// publication to lookups. Each held item is given to the game at most once, and [DropHandoff]
/// tells the operator of any the game did not confirm adding.
///
/// Writing retains the unit's reach so entities in neighboring chunks are loaded before they might
/// need to move. Retaining ahead and keeping chunks shared with the next batch gives their entities
/// time to load. Checking and restoration retain only the chunks they access, including support
/// neighbors during checking and collateral cells during restoration.
final class Execution {
  private static final System.Logger LOG = System.getLogger("assembly-sync");
  private static final long TICK_BUDGET_NANOS = 20_000_000L;
  private static final int MAX_BATCH_CELLS = 4096;

  /// The most chunks a transaction retains at once, so the most a unit's reach may hold.
  static final int MAX_RETAINED_CHUNKS = 1024;

  private static final int MAX_PLACES = 64;
  private static final String STALLED = "A journal flush did not complete within 30 seconds.";

  /// What the run is doing, which decides what its next task does.
  ///
  /// A run moves forward from `CHECKING` to `WRITING`, and between `WRITING` and `CONFIRMING` once
  /// per batch. Writing ends in `FINISHING`, then `DROPPING`, and the run is over. A failure in
  /// `CHECKING`, `WRITING`, `CONFIRMING` or `FINISHING` moves to `RESTORING`, then `CLOSING`, and
  /// the run is over. A finished run or one that requested shutdown is inactive.
  private enum Phase {
    /// Every cell is checked against its `expect`, and the neighbors of changed cells against their
    /// support.
    CHECKING,
    /// The units of the next batch are written.
    WRITING,
    /// The batch's journal line is flushing.
    CONFIRMING,
    /// The line that says `done` is flushing.
    FINISHING,
    /// The items the writes made the game drop are being added.
    DROPPING,
    /// The batches are put back, newest first.
    RESTORING,
    /// The line that says `failed` is flushing.
    CLOSING,
    /// No further task may advance this run.
    INACTIVE
  }

  private final Transactions owner;
  private final GameAccess game;
  private final TransactionRequest request;
  private final String file;
  private final Equality equality;
  private final ChunkSurvey survey;
  private final Restorer restorer;
  private final SupportCheck supports;
  private final BatchWriter batch;
  private final DropHandoff handoff;
  // Confirmed batch spans in write order. The writer keeps the unconfirmed batch in memory.
  private final List<Journal.Span> journaled = new ArrayList<>();
  private final Set<ChunkPos> verified = new LinkedHashSet<>();
  // The first cells the check found not to hold their `expect`, and how many it found in all.
  private final List<Place> mismatched = new ArrayList<>();
  private int mismatchCount;
  private Phase phase = Phase.CHECKING;
  private TransactionState state;
  // The chunks retained for the check, the cells' chunks, and then for the writing, the reaches of
  // the batch in flight and of the units after it.
  private final Set<ChunkPos> held = new LinkedHashSet<>();
  private int pendingLineLength;
  private int cursor;
  private long written;

  /// Prepares the run of an accepted request, which has not started.
  ///
  /// @param requested the request's cell positions, collected by [#cellsOf]
  Execution(
      Transactions owner,
      TransactionRequest request,
      Set<Position> requested,
      TransactionState queued) {
    this.owner = owner;
    this.game = owner.game;
    this.request = request;
    this.file = JournalLines.fileOf(queued.id());
    this.equality = new Equality(request.masks());
    this.survey = new ChunkSurvey(game);
    this.restorer = new Restorer(game, request);
    this.supports = new SupportCheck(game, request, equality, requested);
    this.batch = new BatchWriter(owner, request, equality);
    this.handoff = new DropHandoff(owner.log, request.key(), request.dimension());
    this.state = queued;
  }

  /// Collects the request's cell positions so the support check can exclude neighbors covered by
  /// the request. The caller does this work before entering the server thread.
  static Set<Position> cellsOf(TransactionRequest request) {
    var cells = new LinkedHashSet<Position>();
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        cells.add(cell.at());
      }
    }
    return cells;
  }

  /// Begins the run, in the first tick after the transaction was accepted.
  void start() {
    guarded(() -> {
      publish(new Progress.Running());
      advance();
    });
  }

  private void step() {
    guarded(this::advance);
  }

  /// Converts illegal state, illegal argument and unchecked I/O exceptions into `fault` and starts
  /// restoration while the transaction can still fail. During restoration, closing or release of
  /// item drops, those exceptions stop the server instead.
  ///
  /// Exceptions that escape the handler propagate to the game after requesting shutdown. The
  /// transaction slot stays occupied until shutdown.
  private void guarded(Runnable work) {
    if (phase == Phase.INACTIVE) {
      return;
    }
    boolean settled = false;
    try {
      work.run();
      settled = true;
    } catch (IllegalStateException | IllegalArgumentException | UncheckedIOException e) {
      if (phase == Phase.INACTIVE) {
        throw e;
      }
      LOG.log(System.Logger.Level.ERROR, "A transaction broke an invariant", e);
      // A transaction that is done and durable cannot fail any more, so a break while it adds its
      // held items ends like one while it closes.
      boolean ending =
          phase == Phase.RESTORING || phase == Phase.CLOSING || phase == Phase.DROPPING;
      if (ending) {
        stopServing();
      } else {
        fail(FailureCode.FAULT, "An invariant of the mod broke: " + e.getMessage(), List.of());
      }
      settled = true;
    } finally {
      if (!settled) {
        stopServing();
      }
    }
  }

  /// Does the work of one tick, which the phase decides.
  private void advance() {
    switch (phase) {
      case CHECKING -> check();
      case WRITING -> write();
      case DROPPING -> dropping();
      case RESTORING -> restoreNext();
      case CONFIRMING, FINISHING, CLOSING ->
          throw new IllegalStateException("a step ran while the transaction waited for a flush");
      case INACTIVE -> throw new IllegalStateException("a step ran after the run ended");
    }
  }

  private void publish(Progress progress) {
    stage(progress);
    owner.publish(state);
  }

  /// Updates the in-memory state independently of publication and journal confirmation.
  private void stage(Progress progress) {
    state = state.advanced(written, progress);
  }

  private boolean spent(long begun) {
    return game.monotonicNanos() - begun >= TICK_BUDGET_NANOS;
  }

  // Checking: every cell against its expectation, before the first write.

  /// Checks units across ticks before any write. Unavailable chunks fail the run at the first
  /// affected unit, with its own chunks checked before its support neighbors. Otherwise gather
  /// failures across all units. Report support loss only if every expectation matched.
  private void check() {
    long begun = game.monotonicNanos();
    var records = new LinkedHashMap<ChunkPos, ChunkRecord>();
    int checked = 0;
    try {
      while (cursor < request.units().size() && (checked == 0 || !spent(begun))) {
        if (!checkUnit(request.units().get(cursor), records)) {
          return;
        }
        cursor++;
        checked++;
      }
    } finally {
      releaseAll();
    }

    if (cursor == request.units().size()) {
      supports.end();
      if (mismatchCount > 0) {
        fail(
            new Failure(
                FailureCode.EXPECTATION_FAILED,
                "A cell does not hold the content the transaction expects.",
                List.copyOf(mismatched),
                mismatchCount - mismatched.size()));
        return;
      }
      Optional<Failure> unsupported = supports.failure();
      if (unsupported.isPresent()) {
        fail(unsupported.get());
        return;
      }
      phase = Phase.WRITING;
      cursor = 0;
    }
    game.afterTick(this::step);
  }

  /// Checks one unit's cells against their `expect` and notes the ones that do not hold, then the
  /// neighbors of its changed cells. Returns false when the transaction failed instead.
  private boolean checkUnit(List<Cell> unit, Map<ChunkPos, ChunkRecord> records) {
    Set<ChunkPos> chunks = Chunks.ofUnit(unit);
    if (!admit(chunks, chunks, records)) {
      return false;
    }

    if (held.size() + countNew(chunks, held) > MAX_RETAINED_CHUNKS) {
      releaseAll();
    }
    retain(chunks, held);

    List<Content> current = readAll(unit);
    for (Place place : mismatches(unit, current)) {
      mismatchCount++;
      if (mismatched.size() < MAX_PLACES) {
        mismatched.add(place);
      }
    }
    return checkSupports(unit, chunks, current, records);
  }

  /// Notes each neighbor of the unit's changed cells that would lose its support. Reading one
  /// beside a cell in a neighbor chunk retains that chunk, which is checked first, so a chunk that
  /// is not safe to load fails the transaction with `neighbor_unavailable`. The unit's chunks and
  /// these lie in its reach, which holds at most 1,024 chunks, so letting go of the other held
  /// chunks always makes room. Returns false when the transaction failed instead.
  private boolean checkSupports(
      List<Cell> unit,
      Set<ChunkPos> chunks,
      List<Content> current,
      Map<ChunkPos, ChunkRecord> records) {
    List<SupportCheck.Neighbor> found = supports.neighborsOf(unit, current);
    if (found.isEmpty()) {
      return true;
    }

    Set<ChunkPos> neighbors = supports.chunksBeyond(found, chunks);
    List<Place> unavailable = unavailable(neighbors, records);
    if (!unavailable.isEmpty()) {
      fail(
          FailureCode.NEIGHBOR_UNAVAILABLE,
          "A neighbor chunk that holds a block beside a changed cell is not safe to load.",
          unavailable);
      return false;
    }

    if (held.size() + countNew(neighbors, held) > MAX_RETAINED_CHUNKS) {
      var others = new LinkedHashSet<>(held);
      others.removeAll(chunks);
      release(others);
    }
    retain(neighbors, held);

    supports.note(found);
    return true;
  }

  // Writing: units in order, batched by cells, chunks and the tick's time budget.

  /// Writes the units of one batch, in the tick this is called in, and hands the batch to the
  /// journal. A unit whose retained chunks have not finished loading their entities waits: it ends
  /// the batch when units are written already, and otherwise the next tick tries again, with the
  /// chunks still retained.
  private void write() {
    long begun = game.monotonicNanos();
    var records = new LinkedHashMap<ChunkPos, ChunkRecord>();
    retainAhead(begun, records);

    while (cursor < request.units().size()) {
      List<Cell> unit = request.units().get(cursor);
      Set<ChunkPos> reach = Chunks.reachOfUnit(unit);
      if (batch.cells() > 0 && endsBatch(unit, reach, begun)) {
        break;
      }
      Outcome outcome = writeUnit(unit, reach, records);
      if (outcome == Outcome.FAILED) {
        return;
      }
      if (outcome == Outcome.WAITING) {
        if (batch.cells() == 0) {
          game.afterTick(this::step);
          return;
        }
        break;
      }
      cursor++;
    }

    seal();
  }

  /// Whether the unit goes into the next batch rather than this one: the batch would hold more than
  /// 4,096 cells or retain more than 1,024 chunks, or 20 ms of the tick are spent. The unit's whole
  /// reach is counted, which is what it retains when its chunks are safe, and needs no record of
  /// the game.
  private boolean endsBatch(List<Cell> unit, Set<ChunkPos> reach, long begun) {
    return batch.cells() + unit.size() > MAX_BATCH_CELLS
        || held.size() + countNew(reach, held) > MAX_RETAINED_CHUNKS
        || spent(begun);
  }

  /// The reaches of the units from the cursor that fit one batch, in order: as many whole units as
  /// hold 4,096 cells, stopping before a unit that would take the chunks past 1,024. A unit whose
  /// reach alone holds more than that is left for [#admit] to fail.
  private Set<ChunkPos> reach() {
    var chunks = new LinkedHashSet<ChunkPos>();
    long cells = 0;
    for (int at = cursor; at < request.units().size(); at++) {
      List<Cell> unit = request.units().get(at);
      Set<ChunkPos> of = Chunks.reachOfUnit(unit);
      if ((at > cursor && cells + unit.size() > MAX_BATCH_CELLS)
          || chunks.size() + countNew(of, chunks) > MAX_RETAINED_CHUNKS) {
        break;
      }
      chunks.addAll(of);
      cells += unit.size();
    }
    return chunks;
  }

  /// Starts loading entities for later units while the tick budget permits. Leave the first unit's
  /// reach to [#writeUnit] and skip unsafe chunks here so each unit reports its own failures in
  /// request order.
  private void retainAhead(long begun, Map<ChunkPos, ChunkRecord> records) {
    if (cursor == request.units().size()) {
      return;
    }
    Set<ChunkPos> first = Chunks.reachOfUnit(request.units().get(cursor));
    for (ChunkPos chunk : reach()) {
      if (held.contains(chunk) || first.contains(chunk)) {
        continue;
      }
      if (spent(begun)) {
        return;
      }
      if (unavailable(Set.of(chunk), records).isEmpty()) {
        retain(Set.of(chunk), held);
      }
    }
  }

  /// What came of trying to write a unit.
  private enum Outcome {
    /// The unit is written, whole, in this tick.
    WRITTEN,
    /// The transaction failed instead.
    FAILED,
    /// The unit's chunks are retained but their entities are not loaded yet, so nothing is written.
    WAITING
  }

  /// Checks the unit's chunks before its neighbors and waits for their entities to load before
  /// rechecking expectations. A mismatch prevents the write. A relocation failure comes after
  /// writing the whole unit, so restoration must include it.
  private Outcome writeUnit(
      List<Cell> unit, Set<ChunkPos> reach, Map<ChunkPos, ChunkRecord> records) {
    Set<ChunkPos> chunks = Chunks.ofUnit(unit);
    if (!admit(chunks, reach, records)) {
      return Outcome.FAILED;
    }
    Optional<Set<ChunkPos>> neighbors = neighbors(chunks, reach, records);
    if (neighbors.isEmpty()) {
      return Outcome.FAILED;
    }
    retain(chunks, held);
    retain(neighbors.get(), held);
    if (!entitiesLoaded(chunks) || !entitiesLoaded(neighbors.get())) {
      return Outcome.WAITING;
    }

    List<Content> current = readAll(unit);
    List<Place> mismatches = mismatches(unit, current);
    if (!mismatches.isEmpty()) {
      fail(
          FailureCode.EXPECTATION_FAILED,
          "A cell no longer holds the content the transaction expects.",
          mismatches);
      return Outcome.FAILED;
    }

    Optional<Position> stuck = batch.writeUnit(unit, current, reach);
    if (stuck.isPresent()) {
      fail(
          FailureCode.NO_SAFE_POSITION,
          "An entity in a cell that becomes solid has no safe position to move to.",
          List.of(new Place.AtCell(stuck.get())));
      return Outcome.FAILED;
    }
    return Outcome.WRITTEN;
  }

  /// Whether the entities of every one of the retained chunks are loaded.
  private boolean entitiesLoaded(Set<ChunkPos> chunks) {
    for (ChunkPos chunk : chunks) {
      if (!game.entitiesLoaded(request.dimension(), chunk)) {
        return false;
      }
    }
    return true;
  }

  /// Ends the batch: its lines go to the journal, and the run waits for the flush. A batch that
  /// changed nothing has nothing to flush.
  private void seal() {
    if (batch.changeCount() == 0) {
      batch.startNext();
      releaseBehind();
      publish(new Progress.Running());
      continueWriting();
      return;
    }

    phase = Phase.CONFIRMING;
    byte[] line = JournalLines.batch(request.key(), request.dimension(), batch.line());
    pendingLineLength = line.length;
    await(owner.journal.append(file, line));
  }

  /// Goes on with the next batch in the next tick, or finishes when every unit is written.
  private void continueWriting() {
    if (cursor == request.units().size()) {
      finish();
    } else {
      phase = Phase.WRITING;
      game.afterTick(this::step);
    }
  }

  /// Counts the batch's direct changes once its flush is confirmed. Move the batch from the writer
  /// to the list of journal spans before releasing any fences or chunks. If release fails the
  /// transaction, restoration reads the batch from the journal and avoids a second fence release.
  private void batchConfirmed(long offset) {
    journaled.add(new Journal.Span(offset, pendingLineLength));
    written += batch.changeCount();
    Set<ChunkPos> fenced = batch.fenced();
    batch.startNext();

    owner.fence.release(request.dimension(), fenced);
    releaseBehind();
    publish(new Progress.Running());
    continueWriting();
  }

  /// Lets go of the held chunks that the next batch cannot reach.
  private void releaseBehind() {
    var behind = new LinkedHashSet<>(held);
    behind.removeAll(reach());
    release(behind);
  }

  /// Stages `done` after all batches are confirmed. Flush confirmation allows held drops to be
  /// released on the success path before publication. Use a retractable append so a timed-out
  /// `done` record can be removed before recovery. The writes are over, so the items the game holds
  /// now are all the handoff will owe once the line is durable.
  private void finish() {
    phase = Phase.FINISHING;
    stage(new Progress.Done(game.gameTime()));
    handoff.staged(game.heldDropChunks(request.dimension()));
    owner.handingOff(handoff);
    await(owner.journal.appendRetractable(Journal.REGISTRY, state.toBytes()));
  }

  // Flushes: confirmed on the writer thread, handled on the server thread.

  /// Waits for a flush without holding a thread: the writer thread, or the timer that gives up
  /// after the stall time, hands the outcome to the server thread in the next tick.
  private void await(CompletableFuture<Long> flush) {
    // The callback only hands the outcome over, so the future it returns has nothing to check.
    // Error Prone needs it bound, and Java 17 has no `_` to bind it to.
    @SuppressWarnings("unused")
    var unused =
        flush
            .orTimeout(owner.stall.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete((offset, error) -> {
              if (error == null) {
                game.afterTick(() -> guarded(() -> flushed(offset)));
              } else {
                game.afterTick(() -> guarded(() -> flushFailed(flush, error)));
              }
            });
  }

  /// A flush the run waited for is confirmed.
  private void flushed(long offset) {
    switch (phase) {
      case CONFIRMING -> batchConfirmed(offset);
      case FINISHING -> {
        handoff.doneDurable();
        phase = Phase.DROPPING;
        dropping();
      }
      case CLOSING -> end();
      case CHECKING, WRITING, DROPPING, RESTORING, INACTIVE ->
          throw new IllegalStateException("a flush was confirmed that nothing waited for");
    }
  }

  /// A batch or `done` flush error starts restoration with `fault`. A timeout uses
  /// `durability_stalled` and also requests truncation if the `done` flush is in progress. The
  /// writer handles retraction if the timeout arrives before the flush or the flush returns late.
  /// Restoration and shutdown proceed without waiting for the truncation.
  ///
  /// The terminal `failed` record waits behind earlier appends. If that record cannot be confirmed,
  /// stop serving. If a `done` record survives a timeout or a failed truncation with no later
  /// `failed` record, startup can read `done` even though this run restored the transaction.
  private void flushFailed(CompletableFuture<Long> flush, Throwable error) {
    boolean stalled =
        error instanceof TimeoutException || error.getCause() instanceof TimeoutException;
    switch (phase) {
      case CONFIRMING, FINISHING -> {
        if (stalled) {
          if (phase == Phase.FINISHING) {
            cutStalledDoneLine(flush);
          }
          fail(FailureCode.DURABILITY_STALLED, STALLED, List.of());
        } else {
          LOG.log(System.Logger.Level.ERROR, "The journal could not be written", error);
          fail(FailureCode.FAULT, "The journal could not be written.", List.of());
        }
      }
      case CLOSING -> {
        LOG.log(
            System.Logger.Level.ERROR, "The end of a transaction could not be journaled", error);
        stopServing();
      }
      case CHECKING, WRITING, DROPPING, RESTORING, INACTIVE ->
          throw new IllegalStateException("a flush failed that nothing waited for");
    }
  }

  /// Starts the cut of the done line and goes on, without waiting for it.
  private void cutStalledDoneLine(CompletableFuture<Long> doneLine) {
    // The callback only logs, so the future it returns has nothing to check. Error Prone needs it
    // bound, and Java 17 has no `_` to bind it to.
    @SuppressWarnings("unused")
    var unused =
        owner
            .journal
            .cutStalled(doneLine)
            .whenComplete((ignored, cut) -> {
              if (cut != null) {
                LOG.log(
                    System.Logger.Level.ERROR, "The stalled done line could not be cut off", cut);
              }
            });
  }

  /// Adds the items the writes made the game drop, now that the `done` line is durable, so a
  /// restoration can no longer follow them. They are added in groups, each a run of consecutive
  /// drops lying in at most 1,024 chunks, so the order of the game holds and no more than 1,024
  /// chunks are retained at once. A group's chunks are retained and their entities loaded first, in
  /// as many ticks as the game needs, and the next group waits for the tick after.
  private void dropping() {
    List<ChunkPos> order = game.heldDropChunks(request.dimension());
    Set<ChunkPos> chunks = new TreeSet<>(Chunks.BY_Z_THEN_X);
    int count = 0;
    for (ChunkPos chunk : order) {
      if (chunks.size() == MAX_RETAINED_CHUNKS && !chunks.contains(chunk)) {
        break;
      }
      chunks.add(chunk);
      count++;
    }

    retain(chunks, held);
    if (!entitiesLoaded(chunks)) {
      game.afterTick(this::step);
      return;
    }

    if (!handOff(count)) {
      // The server is stopping, and the handoff has reported what it leaves behind.
      releaseAll();
      phase = Phase.INACTIVE;
      return;
    }
    releaseAll();
    if (count < order.size()) {
      game.afterTick(this::step);
      return;
    }
    end();
  }

  /// Gives the game the next `count` held items, once, unless the server is stopping. A throw
  /// reaches the handoff before [#guarded], so it is reported from what the game confirmed and the
  /// group is never given again. Returns false when the group was not given.
  private boolean handOff(int count) {
    if (!handoff.begin(count)) {
      return false;
    }
    boolean returned = false;
    try {
      game.releaseHeldDrops(request.dimension(), count);
      returned = true;
    } catch (HeldDropRefused refused) {
      handoff.groupRefused(refused.added());
      throw refused;
    } finally {
      // Whatever else the game threw confirms nothing of the group.
      if (!returned) {
        handoff.groupUnconfirmed();
      }
    }
    handoff.groupAdded();
    return true;
  }

  /// The transaction is over and durable: readers see its last state, and the next may begin.
  private void end() {
    owner.publish(state);
    phase = Phase.INACTIVE;
    owner.ended();
  }

  /// Requests shutdown without freeing the transaction slot. A staged `failed` may be published
  /// during shutdown. A staged `done` can only be published by [#end], after drop release returns.
  ///
  /// A release that throws may have handed off part of its group. Stop advancing this run before
  /// asking the game to stop, so queued tasks cannot retry the handoff. An actual stop loses the
  /// remaining drops, and startup reads the durable `done` without releasing any of them, so the
  /// handoff reports them now, while the mod still knows which they are.
  private void stopServing() {
    if (phase == Phase.INACTIVE) {
      return;
    }
    phase = Phase.INACTIVE;
    handoff.stopped(DropHandoff.Reason.FAULT);
    if (state.progress() instanceof Progress.Failed) {
      owner.publish(state);
    }
    game.shutDown();
  }

  // Failing: restore what was written, then close.

  /// Fails the transaction with a failure that lists up to 64 places.
  private void fail(FailureCode code, String message, List<Place> places) {
    fail(failureOf(code, message, places));
  }

  /// Fails the transaction: readers see `restoring` at once, what was written is restored, and the
  /// transaction ends `failed`.
  private void fail(Failure failure) {
    // The items the writes made the game drop are the cells' to give back, so none of them is ever
    // added.
    game.discardHeldDrops(request.dimension());
    handoff.abandoned();
    publish(new Progress.Restoring(failure));
    phase = Phase.RESTORING;

    restorePending();
    continueRestoring();
  }

  private static Failure failureOf(FailureCode code, String message, List<Place> places) {
    List<Place> listed = places.subList(0, Math.min(places.size(), MAX_PLACES));
    return new Failure(code, message, listed, places.size() - listed.size());
  }

  /// Restores from memory before releasing the save fences. The journal may lack a complete line
  /// for this batch, and restoration must preserve any intervening changes it detects.
  private void restorePending() {
    if (batch.changeCount() > 0) {
      restorer.restore(batch.line());
    }

    owner.fence.release(request.dimension(), batch.fenced());
    releaseAll();
    batch.startNext();
  }

  /// Restores the newest batch the journal still holds, in this tick.
  private void restoreNext() {
    Journal.Span span = journaled.remove(journaled.size() - 1);
    try {
      restorer.restore(JournalLines.batchOf(owner.journal.read(file, span)));
    } catch (IOException e) {
      throw new UncheckedIOException("a journal line could not be read for the restoration", e);
    }
    continueRestoring();
  }

  /// Restores the next batch in the next tick, or closes the transaction when none is left.
  private void continueRestoring() {
    if (journaled.isEmpty()) {
      close();
    } else {
      game.afterTick(this::step);
    }
  }

  /// Appends `failed` after restoration. Confirmation releases the transaction slot. After a
  /// durability stall, publish `failed` and shut down without waiting for the queued append.
  private void close() {
    phase = Phase.CLOSING;
    Failure failure = ((Progress.Restoring) state.progress()).failure();
    stage(new Progress.Failed(failure, game.gameTime(), restorer.skipped()));
    CompletableFuture<Long> flush = owner.journal.append(Journal.REGISTRY, state.toBytes());
    if (failure.code() == FailureCode.DURABILITY_STALLED) {
      stopServing();
    } else {
      await(flush);
    }
  }

  // Cells and chunks.

  /// What each cell of a unit holds now, in the unit's order.
  private List<Content> readAll(List<Cell> unit) {
    var contents = new ArrayList<Content>();
    for (Cell cell : unit) {
      contents.add(game.readCell(request.dimension(), cell.at()));
    }
    return contents;
  }

  /// The cells of a unit that do not hold their `expect`.
  private List<Place> mismatches(List<Cell> unit, List<Content> current) {
    var places = new ArrayList<Place>();
    for (int i = 0; i < unit.size(); i++) {
      Cell cell = unit.get(i);
      boolean matches =
          cell.runningWaterOf().isPresent()
              ? Cell.airOrRunningWater(current.get(i))
              : equality.matches(current.get(i), cell.expect());
      if (!matches) {
        places.add(new Place.AtCell(cell.at()));
      }
    }
    return places;
  }

  /// Checks the chunks of a unit's cells before they are retained: the unit is to retain at most
  /// 1,024 chunks, which validation made sure of, and each chunk of its cells is still safe to
  /// write. Returns false when the transaction failed instead.
  private boolean admit(
      Set<ChunkPos> chunks, Set<ChunkPos> retaining, Map<ChunkPos, ChunkRecord> records) {
    if (retaining.size() > MAX_RETAINED_CHUNKS) {
      fail(
          FailureCode.FAULT,
          "A unit reaches more chunks than a transaction may retain at once.",
          List.of());
      return false;
    }
    List<Place> unavailable = unavailable(chunks, records);
    if (!unavailable.isEmpty()) {
      fail(
          FailureCode.CHUNK_UNAVAILABLE,
          "A chunk the transaction writes stopped being safe to write.",
          unavailable);
      return false;
    }
    return true;
  }

  /// Checks the chunks in reach outside the unit's own chunks, in cz then cx order. A full record
  /// for the unit's own chunks does not establish that every neighbor is safe to load. Report
  /// unsafe neighbors before retaining the unit's reach.
  private Optional<Set<ChunkPos>> neighbors(
      Set<ChunkPos> chunks, Set<ChunkPos> reach, Map<ChunkPos, ChunkRecord> records) {
    var ordered = new ArrayList<ChunkPos>();
    for (ChunkPos chunk : reach) {
      if (!chunks.contains(chunk)) {
        ordered.add(chunk);
      }
    }
    ordered.sort(Chunks.BY_Z_THEN_X);
    Set<ChunkPos> neighbors = new LinkedHashSet<>(ordered);

    List<Place> unavailable = unavailable(neighbors, records);
    if (!unavailable.isEmpty()) {
      fail(
          FailureCode.NEIGHBOR_UNAVAILABLE,
          "A neighbor chunk an entity could reach a written cell from is not safe to load.",
          unavailable);
      return Optional.empty();
    }
    return Optional.of(neighbors);
  }

  /// The chunks that are no longer safe. A chunk seen before is known to decode, so only its record
  /// and its neighbors are asked again.
  private List<Place> unavailable(Set<ChunkPos> chunks, Map<ChunkPos, ChunkRecord> records) {
    var places = new ArrayList<Place>();
    for (ChunkPos chunk : chunks) {
      boolean safe =
          verified.contains(chunk)
              ? survey.isStillSafe(request.dimension(), chunk, records)
              : survey.isOk(request.dimension(), chunk, records);
      if (safe) {
        verified.add(chunk);
      } else {
        places.add(new Place.InChunk(chunk));
      }
    }
    return places;
  }

  /// How many of the chunks are not held yet.
  private static int countNew(Set<ChunkPos> chunks, Set<ChunkPos> held) {
    int fresh = 0;
    for (ChunkPos chunk : chunks) {
      if (!held.contains(chunk)) {
        fresh++;
      }
    }
    return fresh;
  }

  /// Keeps the chunks loaded, the ones not held yet, until [#release].
  private void retain(Set<ChunkPos> chunks, Set<ChunkPos> held) {
    for (ChunkPos chunk : chunks) {
      if (!held.contains(chunk)) {
        game.retain(request.dimension(), chunk);
        held.add(chunk);
      }
    }
  }

  /// Lets every held chunk go.
  private void releaseAll() {
    release(new ArrayList<>(held));
  }

  /// Lets the chunks go one at a time. A chunk leaves `held` only once the game released it, so a
  /// release that throws leaves that chunk and the ones after it held, and the restoration of the
  /// failed transaction releases them.
  private void release(Collection<ChunkPos> chunks) {
    for (ChunkPos chunk : chunks) {
      game.release(request.dimension(), chunk);
      held.remove(chunk);
    }
  }
}
