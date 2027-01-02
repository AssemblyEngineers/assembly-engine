package org.assemblyengine.engine.receipt;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// A receipt of the site's receipt store: the request one transaction sent, and where the receipt
/// is in its life.
///
/// A receipt keeps neither the cells of its request nor an apply receipt's `supports`: a request
/// has up to one support for each of its cells, so a store of large receipts would not fit in
/// memory with them. [ReceiptStore] reads them for the one receipt that needs them.
///
/// @param id the receipt id, `r-` and a 12-digit sequence number, which names the receipt's
///   directory
/// @param kind whether the receipt applies a plan or rolls back another receipt
/// @param planId the plan the receipt applies, or the plan of the receipt it rolls back
/// @param server the name in `servers.json` of the server the receipt's request is sent to, which
///   reconciliation looks its transaction up on
/// @param request what the receipt keeps of the transaction request in `request.json`, or the
///   dimension of a receipt that sends no transaction; the request itself is loaded with
///   `ReceiptStore.request` where its cells are needed
/// @param status where the receipt is in its life
/// @param indexAfter the fingerprint of the bytes of the `index/manifest.json` the receipt wrote
///   (`index.after` in `receipt.json`), and empty while its change to the ownership index is not
///   made
/// @param claimEntry the recorded assembly and companion fingerprint in a shared world
public record StoredReceipt(
    String id,
    Kind kind,
    String planId,
    String server,
    Request request,
    Status status,
    Optional<String> indexAfter,
    Optional<ClaimEntry> claimEntry)
    implements ReceiptIdentity {
  /// A shared world keeps the recorded assembly even when its header has disappeared. Only the
  /// earlier prefix can lack a claim fingerprint.
  public record ClaimEntry(String assembly, Optional<String> fingerprint) {}

  /// Existing stores have no claim companions.
  public StoredReceipt(
      String id,
      Kind kind,
      String planId,
      String server,
      Request request,
      Status status,
      Optional<String> indexAfter) {
    this(id, kind, planId, server, request, status, indexAfter, Optional.empty());
  }

  /// The same receipt in another status.
  public StoredReceipt withStatus(Status next) {
    return new StoredReceipt(id, kind, planId, server, request, next, indexAfter, claimEntry);
  }

  /// The same receipt with its change to the index made.
  public StoredReceipt withIndexAfter(String after) {
    return new StoredReceipt(
        id, kind, planId, server, request, status, Optional.of(after), claimEntry);
  }

  /// What the receipt keeps of the request it sends. An index-only receipt sends none, so asking
  /// for it is a fault: the callers that send a request or look its transaction up never hold one.
  public Request.Sent sentRequest() {
    return switch (request) {
      case Request.Sent sent -> sent;
      case Request.Unsent _ ->
          throw new EngineFault(
              "index-only-receipt-has-no-request",
              id + " sends no transaction, so it has no request.json");
    };
  }

  /// The fingerprint of the bytes of `request.json`.
  public String requestFingerprint() {
    return sentRequest().fingerprint();
  }

  /// Whether the receipt sends no transaction: an index-only receipt.
  public boolean indexOnly() {
    return request instanceof Request.Unsent;
  }

  /// The receipt's number, the 12 digits of its id as an integer, which the ownership index records
  /// as the receipt that merged or retired a record.
  @Override
  public long number() {
    return Long.parseLong(id.substring(2));
  }

  /// What a receipt keeps of its request, which is all that most uses of a receipt need, or the
  /// dimension of a receipt that sends none. A request holds up to 2,000,000 cells, about 5.8 GB to
  /// parse into a model, so a receipt does not hold one: a store of large receipts would not fit in
  /// memory.
  public sealed interface Request permits Request.Sent, Request.Unsent {
    /// The count of cells in the receipt's request, 0 for a receipt that sends none.
    long cellCount();

    /// The receipt sends a transaction, whose request is in its `request.json`.
    ///
    /// @param key the request's key, the plan id, a colon and the receipt id
    /// @param cellCount the count of cells in the request's units
    /// @param notAfterTick the last game time at which the mod may accept the request, which
    ///   reconciliation compares with the tick of the expiry info
    /// @param fingerprint the fingerprint of the bytes of `request.json`
    /// @param runningWater the marked air writes in request order
    record Sent(
        String key, long cellCount, long notAfterTick, String fingerprint, WaterWrites runningWater)
        implements Request {
      /// A request without marked writes.
      public Sent(String key, long cellCount, long notAfterTick, String fingerprint) {
        this(key, cellCount, notAfterTick, fingerprint, WaterWrites.NONE);
      }

      /// What the receipt keeps of the request.
      static Sent of(TransactionRequest request, String fingerprint, WaterWrites runningWater) {
        return new Sent(
            request.key(), request.cellCount(), request.notAfterTick(), fingerprint, runningWater);
      }
    }

    /// The receipt sends no transaction and has no `request.json`: an index-only receipt, which
    /// changes the ownership index alone.
    ///
    /// @param dimension the dimension of the receipt's chunks, which a request would have named
    record Unsent(String dimension) implements Request {
      @Override
      public long cellCount() {
        return 0;
      }
    }
  }

  /// What the receipt does (`kind` in `receipt.json`).
  public sealed interface Kind permits Kind.Apply, Kind.Rollback {
    /// The receipt applies a plan.
    ///
    /// @param confirmChunks the chunks of the plan's `confirm` cells, once each, ascending by `cx`
    ///   and then `cz`, and empty when the plan has none (`confirm_chunks`)
    /// @param stage which stage of its plan's `stages.json` the receipt applies, an index from 0,
    ///   and empty for a plan made without `--stage` (`stage`)
    /// @param releaseChunks the chunks that held the live records the plan's releases retire, once
    ///   each, ascending by `cx` and then `cz`, and empty when none held one (`release_chunks`)
    record Apply(
        List<ConfirmChunk> confirmChunks, OptionalInt stage, List<ConfirmChunk> releaseChunks)
        implements Kind {
      /// The receipt of a plan that releases nothing.
      public Apply(List<ConfirmChunk> confirmChunks, OptionalInt stage) {
        this(confirmChunks, stage, List.of());
      }

      /// The receipt of a plan with no stages that releases nothing.
      public Apply(List<ConfirmChunk> confirmChunks) {
        this(confirmChunks, OptionalInt.empty());
      }
    }

    /// The receipt rolls back another receipt of the store.
    ///
    /// @param rollsBack the id of that receipt, which has a lower id
    /// @param left the cells of that receipt's request this receipt does not write back, ascending
    ///   by y, then z, then x, and empty when it writes back every cell (`left`)
    record Rollback(String rollsBack, List<RollbackOutcome.LeftCell> left) implements Kind {
      /// Copies the cells left.
      public Rollback {
        left = List.copyOf(left);
      }
    }
  }

  /// A chunk of the receipt's dimension, `[cx, cz]` in `confirm_chunks` and in `release_chunks`:
  /// the floors of a cell's x and z divided by 16.
  ///
  /// @param cx the chunk's x
  /// @param cz the chunk's z
  public record ConfirmChunk(long cx, long cz) {}

  /// Where a receipt is in its life (`state` in `receipt.json`, and `result` where there is one).
  public sealed interface Status
      permits Status.Prepared,
          Status.Done,
          Status.Failed,
          Status.FailedUnanswered,
          Status.RolledBack {
    /// The request is written and may have been sent, and its end is not known.
    record Prepared() implements Status {}

    /// The mod answered that the transaction is `done`, or the change of an index-only receipt,
    /// which sends no transaction, is ready to make.
    ///
    /// @param result that answer, and none for an index-only receipt
    record Done(Optional<TransactionState> result) implements Status {
      /// The transaction is `done` by this answer.
      public Done(TransactionState result) {
        this(Optional.of(result));
      }
    }

    /// The mod answered that the transaction `failed`.
    ///
    /// @param result that answer
    record Failed(TransactionState result) implements Status {}

    /// The transaction failed without an answer that says so: the mod refused the request with a
    /// refusal that reserves no key, or the client treats it as failed.
    record FailedUnanswered() implements Status {}

    /// The transaction was `done` and a later rollback that is `done` undid it.
    ///
    /// @param result the answer that gave the transaction's end, and none for an index-only receipt
    record RolledBack(Optional<TransactionState> result) implements Status {
      /// The transaction was `done` by this answer.
      public RolledBack(TransactionState result) {
        this(Optional.of(result));
      }
    }

    /// The value of `state` in `receipt.json`.
    default String text() {
      return switch (this) {
        case Prepared _ -> "prepared";
        case Done _ -> "done";
        case Failed _, FailedUnanswered _ -> "failed";
        case RolledBack _ -> "rolled_back";
      };
    }
  }
}
