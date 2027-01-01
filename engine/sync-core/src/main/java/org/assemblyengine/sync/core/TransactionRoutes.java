package org.assemblyengine.sync.core;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Cleanup;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The transaction routes of the sync protocol: `POST /v1/transactions`, `GET
/// /v1/transactions/{id}` and `POST /v1/transactions/{id}/restore`.
///
/// A request is refused before anything changes: first for its body, then for what the server
/// already holds, then for what its cells say about the world. Only then is it accepted, made
/// durable and answered 202; a refusal reserves no key. A restore is refused before its cleanup
/// begins, and [CleanupRun] puts the run back.
final class TransactionRoutes {
  /// The largest body the mod reads, 64 MiB.
  static final int MAX_BODY_BYTES = TransactionRequest.MAX_BODY_BYTES;

  private static final Logger LOG = LoggerFactory.getLogger("assembly-sync");
  private static final Place ID_PARAMETER = new Place.Parameter("id");

  private final GameAccess game;
  private final Transactions transactions;
  private final Validation validation;

  /// Serves the transactions of a game whose scratch box only fidelity runs write.
  TransactionRoutes(GameAccess game, ScratchBox scratchBox, Transactions transactions) {
    this.game = game;
    this.transactions = transactions;
    this.validation = new Validation(game, transactions.protections, scratchBox);
  }

  /// Answers a request to run a transaction.
  Reply create(Request request, Query query) {
    Optional<Reply> mismatch = query.mismatch(Map.of());
    if (mismatch.isPresent()) {
      return mismatch.get();
    }
    if (request.body().remaining() > MAX_BODY_BYTES) {
      return Refusals.of(RefusalCode.BODY_TOO_LARGE, "The body is larger than 64 MiB.");
    }

    byte[] body = request.bodyBytes();
    Parsed<TransactionRequest> parsed = TransactionRequest.readSubmission(body, request.profile());
    if (parsed instanceof Parsed.Invalid<TransactionRequest> invalid) {
      Refusal refusal = invalid.refusal();
      return Refusals.of(refusal.code(), refusal.message(), refusal.places());
    }

    TransactionRequest transaction = ((Parsed.Accepted<TransactionRequest>) parsed).value();
    Optional<Reply> refusal =
        Validation.tooManyCells(transaction)
            .or(() -> Validation.tooManyChunks(transaction))
            .or(() -> transactions.busyRefusal(transaction))
            .or(() -> validation.refusal(transaction))
            .or(() -> InverseProof.refusal(transactions, transaction));
    if (refusal.isPresent()) {
      return refusal.get();
    }

    // Hashed here rather than in the tick: a body can be 64 MiB.
    String fingerprint = Fingerprint.of(body).text();
    // Built here for the same reason: a request can name 2,000,000 cells.
    Set<Position> cells = Execution.cellsOf(transaction);
    Transactions.Acceptance acceptance =
        game.onServerThread(() -> transactions.accept(transaction, fingerprint, cells));
    if (acceptance instanceof Transactions.Refused refused) {
      return refused.reply();
    }

    return persist((Transactions.Accepted) acceptance, body);
  }

  /// Makes an accepted request durable before it is answered, because the 202 is the promise that a
  /// crash restores the transaction. The run starts in the next tick.
  private Reply persist(Transactions.Accepted accepted, byte[] body) {
    String id = accepted.queued().id();
    try {
      transactions.confirm(transactions.journal.start(JournalLines.fileOf(id), body));
      transactions.confirm(
          transactions.journal.append(Journal.REGISTRY, accepted.queued().toBytes()));
    } catch (IOException e) {
      LOG.error("A transaction could not be made durable", e);
      game.onServerThread(() -> {
        transactions.abandon(accepted.queued());
        return Boolean.TRUE;
      });
      // A journal that stalled or lost track of its file's end cannot be trusted with the next
      // request; a restart restores from the registry as it stands.
      if (e.getCause() instanceof TimeoutException || e.getCause() instanceof Journal.Broken) {
        game.shutDown();
      }
      return Refusals.fault("the transaction journal could not be written");
    }

    game.afterTick(accepted.execution()::start);
    return Reply.accepted(accepted.queued().toBytes());
  }

  /// Answers a lookup of a transaction's state.
  Reply read(String id, Query query, Info.Profile profile) {
    boolean inverse = profile == Info.Profile.CURRENT && query.has("inverse");
    Optional<Reply> mismatch =
        query.mismatch(inverse ? Map.of("inverse", "true"::equals) : Map.of());
    if (mismatch.isPresent()) {
      return mismatch.get();
    }
    if (!TransactionState.isId(id)) {
      return invalidId();
    }

    return transactions
        .lookup(id)
        .map(
            state -> inverse ? InverseProof.lookup(transactions, state) : Reply.ok(state.toBytes()))
        .orElseGet(TransactionRoutes::unknown);
  }

  /// Answers a request to restore a fidelity run: the refusals of a mismatched parameter, an
  /// unknown transaction, a plan transaction and a run that does not await its cleanup in that
  /// order, then 202 with the run's cleanup `restoring`. The cells go back from the next tick on.
  /// The run's journal file is read before the cleanup begins, so a file that is missing or does
  /// not read is a fault that leaves the run `awaiting`: a broken file throws, and [SyncRoutes]
  /// answers it.
  Reply restore(String id, Query query) {
    Optional<Reply> mismatch = query.mismatch(Map.of());
    if (mismatch.isPresent()) {
      return mismatch.get();
    }
    if (!TransactionState.isId(id)) {
      return invalidId();
    }

    Optional<TransactionState> found = transactions.lookup(id);
    if (found.isEmpty()) {
      return unknown();
    }
    TransactionState state = found.get();
    if (state.purpose() == Purpose.PLAN) {
      return Refusals.of(
          RefusalCode.NOT_FIDELITY,
          "The transaction is not a fidelity run.",
          List.of(ID_PARAMETER));
    }
    if (!(state.cleanup() instanceof Cleanup.Awaiting)) {
      return notAwaiting();
    }

    CleanupRun run;
    try {
      run = CleanupRun.load(transactions, state);
    } catch (IOException e) {
      LOG.error("The journal of a fidelity run could not be read", e);
      return Refusals.fault("the journal of the fidelity run could not be read");
    }

    Optional<TransactionState> restoring = game.onServerThread(() -> transactions.beginCleanup(id));
    if (restoring.isEmpty()) {
      // Another restore of the run began after the lookup above.
      return notAwaiting();
    }
    run.start();
    return Reply.accepted(restoring.get().toBytes());
  }

  /// The refusal of an id that is not `tx-` and 64 hexadecimal digits.
  private static Reply invalidId() {
    return Refusals.of(
        RefusalCode.INVALID_MEMBERS,
        "A parameter does not match its schema: an id is tx- and 64 hexadecimal digits.",
        List.of(ID_PARAMETER));
  }

  /// The refusal of an id the mod never accepted.
  private static Reply unknown() {
    return Refusals.of(
        RefusalCode.TRANSACTION_UNKNOWN,
        "The mod has no transaction with this id.",
        List.of(ID_PARAMETER));
  }

  /// The refusal of a fidelity run whose cleanup is not `awaiting`.
  private static Reply notAwaiting() {
    return Refusals.of(
        RefusalCode.NOT_AWAITING_CLEANUP,
        "The fidelity run does not await its cleanup.",
        List.of(ID_PARAMETER));
  }
}
