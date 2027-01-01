package org.assemblyengine.sync.core;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.Cleanup;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The record of every transaction the mod accepted, the one that is running, the fidelity run that
/// is pending cleanup, and the restoration that runs at startup.
///
/// A transaction's state is kept for as long as the world exists: the registry file of the journal
/// holds every state a client may rely on (`queued` on acceptance, `done` and `failed` at the end,
/// and a fidelity run's cleanup `restored`), and the states are read back when the mod starts. One
/// transaction runs at a time, and none is accepted from the tick a fidelity run reaches `done`
/// until its cleanup is `restored`.
final class Transactions implements AutoCloseable {
  /// How long a durable update may stall before the transaction fails.
  static final Duration STALL = Duration.ofSeconds(30);

  /// The name of the mod's server log.
  static final String LOG_NAME = "assembly-sync";

  private static final long NOTHING_WRITTEN = 0;
  private static final long ONE_CELL = 1;
  private static final long NOT_LISTED = 0;
  // A transaction's file begins with the accepted request.
  private static final int REQUEST_LINE = 0;

  final GameAccess game;
  final Journal journal;
  final SaveFence fence;
  final ItemDrops drops;
  final Duration stall;
  final Protections protections;
  // The server log, where the operator reads what became of held items.
  final Logger log;
  private final Map<String, TransactionState> states = new ConcurrentHashMap<>();
  // The handoff of the running transaction's held items, from its `done` line until it ends, so a
  // stop can report the items it leaves behind.
  private final AtomicReference<Optional<DropHandoff>> handoff =
      new AtomicReference<>(Optional.empty());
  // The ids of the fidelity runs whose cleanup is `awaiting` or `restoring`, of which there is at
  // most one, since none is accepted while another is pending cleanup.
  private final Set<String> awaitingCleanup = ConcurrentHashMap.newKeySet();
  private volatile boolean busy;

  /// Holds the journal, the protections and the fence of one world, with no state read yet.
  private Transactions(
      GameAccess game,
      Journal journal,
      Protections protections,
      SyncConfig config,
      SaveFence fence,
      Duration stall,
      Logger log) {
    this.game = game;
    this.journal = journal;
    this.protections = protections;
    this.log = log;
    this.fence = fence;
    this.drops = config.transactionItemDrops() ? ItemDrops.HOLD : ItemDrops.SUPPRESS;
    this.stall = stall;
  }

  /// The outcome of asking to accept a request: its refusal, or the run that now holds the server.
  sealed interface Acceptance permits Refused, Accepted {}

  /// A request the mod refused.
  ///
  /// @param reply the refusal answer
  record Refused(Reply reply) implements Acceptance {}

  /// A request the mod accepted, whose key is reserved and whose run waits for the journal.
  ///
  /// @param execution the run
  /// @param queued the state to answer with
  record Accepted(Execution execution, TransactionState queued) implements Acceptance {}

  /// Opens the journal of the world and the protection list beside it, reads every transaction
  /// state back, restores every transaction that was `queued`, `running` or `restoring` when the
  /// mod last stopped, failing it with `stopped`, and cleans up every fidelity run whose cleanup
  /// was `awaiting` or `restoring`. The mod accepts no request before this returns.
  ///
  /// @param stall how long a durable update may stall before its transaction fails
  /// @param flush how the journal and the protection list make a write durable, which a test
  ///   replaces
  static Transactions open(GameAccess game, SyncConfig config, Duration stall, Journal.Flush flush)
      throws IOException {
    return open(game, config, stall, flush, LoggerFactory.getLogger(LOG_NAME));
  }

  /// Opens the transactions of a world as [#open(GameAccess, SyncConfig, Duration, Journal.Flush)]
  /// does, writing to a server log a test reads.
  static Transactions open(
      GameAccess game, SyncConfig config, Duration stall, Journal.Flush flush, Logger log)
      throws IOException {
    Journal journal = Journal.open(game.journalDirectory(), flush);
    Protections protections;
    try {
      protections = Protections.open(game.journalDirectory(), flush);
    } catch (IOException e) {
      journal.close();
      throw e;
    }
    var transactions =
        new Transactions(game, journal, protections, config, new SaveFence(), stall, log);
    transactions.recover();
    return transactions;
  }

  /// Whether a transaction is `queued`, `running` or `restoring`.
  boolean active() {
    return busy;
  }

  /// A transaction's state, whether it is running or finished.
  Optional<TransactionState> lookup(String id) {
    return Optional.ofNullable(states.get(id));
  }

  /// The refusal a key earns from what the mod already holds: 409 `key_used` for a reserved key,
  /// and 409 `transaction_active` while another transaction has not ended or a fidelity run is
  /// pending cleanup.
  Optional<Reply> busyRefusal(TransactionRequest request) {
    if (states.containsKey(idOf(request))) {
      return Optional.of(
          Refusals.of(
              RefusalCode.KEY_USED,
              "The key belongs to a transaction the mod accepted.",
              List.of(new Place.Member("/key"))));
    }
    if (busy) {
      return Optional.of(
          Refusals.of(RefusalCode.TRANSACTION_ACTIVE, "Another transaction has not ended."));
    }
    if (!awaitingCleanup.isEmpty()) {
      return Optional.of(
          Refusals.of(RefusalCode.TRANSACTION_ACTIVE, "A fidelity run is pending cleanup."));
    }
    return Optional.empty();
  }

  /// Accepts a request that passed validation, in the tick the server thread is in: the game time
  /// is checked against `not_after_tick` here, and the cells against the protection lists held in
  /// this tick, which no replacement changes before the transaction is active. A replacement that
  /// is still being made durable is not waited for: the request is refused 409 `transaction_active`
  /// instead, so the tick never waits for the disk. From this tick on a lookup of the id answers
  /// the state. The key is reserved from here, and released by [#abandon] if the request cannot be
  /// made durable.
  ///
  /// Must run on the server thread.
  ///
  /// @param fingerprint the fingerprint of the request's body, which every state of the transaction
  ///   holds
  /// @param cells the cells the request names, [Execution#cellsOf] it, built off the server thread
  Acceptance accept(TransactionRequest request, String fingerprint, Set<Position> cells) {
    return protections
        .holding(held -> accept(request, fingerprint, cells, held))
        .orElseGet(() ->
            new Refused(
                Refusals.of(
                    RefusalCode.TRANSACTION_ACTIVE, "A protection list is being replaced.")));
  }

  /// The acceptance of [#accept(TransactionRequest, String, Set)] against the protection lists it
  /// holds: expiry first, then the protected cells, then what the mod already holds.
  private Acceptance accept(
      TransactionRequest request, String fingerprint, Set<Position> cells, Protections.Held held) {
    Optional<Reply> expired = Validation.expired(request, game.gameTime());
    if (expired.isPresent()) {
      return new Refused(expired.get());
    }
    Optional<Reply> protectedCells = Validation.protectedCells(request, held.boxes());
    if (protectedCells.isPresent()) {
      return new Refused(protectedCells.get());
    }
    Optional<Reply> busyRefusal = busyRefusal(request);
    if (busyRefusal.isPresent()) {
      return new Refused(busyRefusal.get());
    }
    var queued =
        new TransactionState(
            request.key(),
            new TransactionState.Request.Recorded(fingerprint),
            request.cellCount(),
            NOTHING_WRITTEN,
            new Progress.Queued(),
            request.purpose(),
            new Cleanup.None());
    states.put(queued.id(), queued);
    busy = true;
    return new Accepted(new Execution(this, request, cells, queued), queued);
  }

  /// Takes back an acceptance whose request could not be made durable, so the key is free again:
  /// the client was never told it was accepted.
  ///
  /// Must run on the server thread.
  void abandon(TransactionState queued) {
    states.remove(queued.id());
    busy = false;
  }

  /// Lets readers see a state. A fidelity run whose cleanup is `awaiting` or `restoring` holds the
  /// server from before readers see it until after they see its cleanup `restored`, so no
  /// transaction is accepted in between.
  void publish(TransactionState state) {
    boolean awaits =
        state.cleanup() instanceof Cleanup.Awaiting || state.cleanup() instanceof Cleanup.Restoring;
    if (awaits) {
      awaitingCleanup.add(state.id());
    }
    states.put(state.id(), state);
    if (!awaits) {
      awaitingCleanup.remove(state.id());
    }
  }

  /// Moves a fidelity run whose cleanup is `awaiting` to `restoring` and lets readers see it or
  /// answers empty when the run's cleanup is not `awaiting`. It checks and moves in one task of the
  /// server thread, so of two restores of one run only one begins. The move is not journaled: a
  /// start reads the run's cleanup `awaiting` and cleans it up.
  ///
  /// Must run on the server thread.
  Optional<TransactionState> beginCleanup(String id) {
    TransactionState state = states.get(id);
    if (state == null || !(state.cleanup() instanceof Cleanup.Awaiting)) {
      return Optional.empty();
    }
    TransactionState restoring = state.withCleanup(new Cleanup.Restoring());
    publish(restoring);
    return Optional.of(restoring);
  }

  /// Marks the running transaction as over, so the next may be accepted.
  void ended() {
    handoff.set(Optional.empty());
    busy = false;
  }

  /// Notes the handoff of the running transaction's held items, which a stop reports on.
  void handingOff(DropHandoff items) {
    handoff.set(Optional.of(items));
  }

  /// The server is stopping under control: the running transaction's handoff, if any, gives the
  /// game nothing more and reports the items it leaves behind. May be called from any thread.
  void stopping() {
    handoff
        .getAndSet(Optional.empty())
        .ifPresent(open -> open.stopped(DropHandoff.Reason.SERVER_STOPPED));
  }

  /// The id a request's transaction has, which depends on the key alone, so any count of cells and
  /// no fingerprint will do.
  private static String idOf(TransactionRequest request) {
    return new TransactionState(
            request.key(),
            new TransactionState.Request.Unrecorded(),
            ONE_CELL,
            NOTHING_WRITTEN,
            new Progress.Queued())
        .id();
  }

  @Override
  public void close() {
    journal.close();
  }

  // Startup: the states of the registry, and the restoration of what was unfinished.

  /// Reads the last state of every transaction from the registry, then restores the ones that never
  /// ended and cleans up the fidelity runs that await their cleanup. The mod journals a cleanup
  /// `awaiting` and `restored` only, so a run that was `restoring` when the mod stopped reads back
  /// `awaiting`. A line that holds `restoring` is a state too, and is cleaned up the same way.
  private void recover() throws IOException {
    var latest = new LinkedHashMap<String, TransactionState>();
    for (Journal.Span span : journal.scan(Journal.REGISTRY)) {
      TransactionState state = stateOf(journal.read(Journal.REGISTRY, span));
      latest.put(state.id(), state);
    }
    for (Map.Entry<String, TransactionState> entry : latest.entrySet()) {
      entry.setValue(recorded(entry.getValue()));
    }
    states.putAll(latest);
    for (TransactionState state : latest.values()) {
      if (state.progress() instanceof Progress.Queued) {
        restoreStopped(state);
      } else if (state.cleanup() instanceof Cleanup.Awaiting
          || state.cleanup() instanceof Cleanup.Restoring) {
        TransactionState restored = CleanupRun.load(this, state).restoreNow();
        states.put(restored.id(), restored);
      }
    }
  }

  /// The state a registry line holds. The mod wrote the line, so one that is not a state is a
  /// broken journal.
  private static TransactionState stateOf(byte[] line) {
    Parsed<TransactionState> parsed = TransactionState.read(line);
    if (parsed instanceof Parsed.Accepted<TransactionState> accepted) {
      return accepted.value();
    }
    String reason = ((Parsed.Invalid<TransactionState>) parsed).refusal().message();
    throw new IllegalStateException(
        "the transaction registry holds a line that is no state: " + reason);
  }

  /// A state with the fingerprint of its request's body. A registry written before states held one
  /// lacks it, and the transaction's file still begins with the body the mod accepted, so the
  /// fingerprint is that line's. Nothing is written back: every start derives it the same way.
  private TransactionState recorded(TransactionState state) throws IOException {
    if (state.request() instanceof TransactionState.Request.Recorded) {
      return state;
    }
    String file = JournalLines.fileOf(state.id());
    List<Journal.Span> spans = journal.firstLine(file);
    if (spans.isEmpty()) {
      throw new IllegalStateException("the journal of an accepted transaction is missing: " + file);
    }
    String fingerprint = Fingerprint.of(journal.read(file, spans.get(REQUEST_LINE))).text();
    return new TransactionState(
        state.key(),
        new TransactionState.Request.Recorded(fingerprint),
        state.cells(),
        state.written(),
        state.progress(),
        state.purpose(),
        state.cleanup());
  }

  /// Restores a transaction the mod stopped during, batch by batch from the newest, and records
  /// that it failed with `stopped`. A fidelity run that failed has no cleanup.
  private void restoreStopped(TransactionState accepted) throws IOException {
    JournalLines.Run run = JournalLines.read(journal, accepted.id());
    TransactionRequest request = run.request();
    var restorer = new Restorer(game, request);
    long written = NOTHING_WRITTEN;
    List<JournalLines.BatchLine> batches = run.batches();
    for (int i = batches.size() - 1; i >= 0; i--) {
      JournalLines.BatchLine batch = batches.get(i);
      game.onServerThread(() -> {
        restorer.restore(batch);
        return Boolean.TRUE;
      });
      // The cells the batch's units changed, never its collateral cells.
      written += batch.changes().size();
    }
    var failure =
        new Failure(
            FailureCode.STOPPED,
            "The server stopped before the transaction finished.",
            List.of(),
            NOT_LISTED);
    long tick = game.onServerThread(game::gameTime);
    var failed = accepted.advanced(written, new Progress.Failed(failure, tick, restorer.skipped()));
    confirm(journal.append(Journal.REGISTRY, failed.toBytes()));
    states.put(failed.id(), failed);
  }

  /// Waits for a flush where a caller cannot go on without it: at startup, where a journal that
  /// does not answer stops the mod from starting, and when a request is accepted, where the 202
  /// promises that the request is durable. The cause of the exception is a stall when the journal
  /// did not answer in time, and otherwise the failure the journal reported.
  void confirm(CompletableFuture<Long> flush) throws IOException {
    try {
      flush.get(stall.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while the journal was written", e);
    } catch (ExecutionException e) {
      throw new IOException("the journal could not be written", e.getCause());
    } catch (TimeoutException e) {
      throw new IOException("the journal did not answer in time", e);
    }
  }
}
