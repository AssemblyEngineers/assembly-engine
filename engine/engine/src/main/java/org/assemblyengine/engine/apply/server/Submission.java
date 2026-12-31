package org.assemblyengine.engine.apply.server;

import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.SyncAnswer;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionState;

/// Step 10 of the apply pipeline: sends the transaction of a prepared receipt, waits for it to end,
/// and says what the receipt becomes. There are no retries: a submission whose answer is lost
/// leaves the receipt `prepared`, and the next apply reconciles it by its key, never sending it
/// again.
public final class Submission {
  private static final String TRANSACTIONS = "/v1/transactions";
  // The pause between lookups of a transaction that has not ended. It decides how soon the
  // command notices the end and has no bearing on any output.
  private static final Duration POLL = Duration.ofMillis(100);
  // The refusals that reserve no key, after which the receipt is failed. An apply sends only plan
  // transactions, so the two of a fidelity run are left out: a mod never answers a plan
  // transaction with them.
  private static final Set<RefusalCode> RESERVES_NO_KEY =
      Set.of(
          RefusalCode.REQUEST_EXPIRED,
          RefusalCode.INVALID_CELLS,
          RefusalCode.PROTECTED,
          RefusalCode.SCRATCH_REGION,
          RefusalCode.CHUNK_UNAVAILABLE,
          RefusalCode.TRANSACTION_ACTIVE,
          RefusalCode.INVALID_MEMBERS);

  private Submission() {}

  /// How the submission ended.
  public sealed interface Result permits Result.Ended, Result.Open {
    /// The transaction's end is known: the receipt takes this status. The findings say why the
    /// apply did not succeed, and are empty for a transaction that is done.
    ///
    /// @param status `done`, or one of the two ways to be failed
    /// @param findings what the apply reports
    record Ended(StoredReceipt.Status status, List<Finding> findings) implements Result {}

    /// The key's fate is unknown, so the receipt stays prepared.
    ///
    /// @param findings what the apply reports
    record Open(List<Finding> findings) implements Result {}
  }

  /// Sends the bytes stored in the receipt's `request.json`, as they are, and follows the
  /// transaction to its end.
  public static Result run(Servers.Server server, StoredReceipt receipt, byte[] requestBytes)
      throws EngineIoException {
    return run(server, receipt, requestBytes, Info.Profile.LEGACY);
  }

  /// A verified inverse needs the same profile on its submission as on its lookup.
  public static Result run(
      Servers.Server server, StoredReceipt receipt, byte[] requestBytes, Info.Profile profile)
      throws EngineIoException {
    return run(server, receipt, requestBytes, profile, ReceiptStore.RECEIPTS);
  }

  /// Report all submission findings at the durable receipt in the selected store.
  public static Result run(
      Servers.Server server,
      StoredReceipt receipt,
      byte[] requestBytes,
      Info.Profile profile,
      String directory)
      throws EngineIoException {
    Place place = new Place.WholeFile(directory + "/" + receipt.id());
    SyncAnswer answer =
        profile == Info.Profile.CURRENT
            ? SyncClient.postInverse(server, requestBytes)
            : SyncClient.post(server, TRANSACTIONS, requestBytes);
    if (answer.statusCode() == HttpURLConnection.HTTP_ACCEPTED) {
      return accepted(server, receipt, answer.body(), place, directory);
    }
    return refused(answer, place);
  }

  /// The 202 answer holds the transaction's state for the key that was sent.
  private static Result accepted(
      Servers.Server server, StoredReceipt receipt, byte[] body, Place place, String directory)
      throws EngineIoException {
    Optional<TransactionState> state = stateOf(receipt, body);
    if (state.isEmpty()) {
      return open(Cause.INVALID_MEMBERS, place);
    }
    TransactionState current = state.get();
    Optional<Result> ended = ended(receipt, current, place, directory);
    while (ended.isEmpty()) {
      pause(place);
      SyncAnswer lookup = SyncClient.get(server, TRANSACTIONS + "/" + current.id(), "");
      if (lookup.statusCode() != HttpURLConnection.HTTP_OK) {
        return new Result.Open(List.of(Answers.readRefusal(Route.GET_TRANSACTION, lookup, place)));
      }
      state = stateOf(receipt, lookup.body());
      if (state.isEmpty()) {
        return open(Cause.INVALID_MEMBERS, place);
      }
      current = state.get();
      ended = ended(receipt, current, place, directory);
    }

    return ended.get();
  }

  private static Result open(Cause cause, Place place) {
    return new Result.Open(List.of(new Finding.Plain(Code.APPLY_ANSWER, cause, place)));
  }

  /// The state in a body, if the body is a transaction state for the key the receipt sent, counts
  /// the cells the request holds and names the receipt's request. A state with another count would
  /// be stored as the receipt's result and then refused by the store's reader. A state with another
  /// fingerprint is another site's transaction under the same key, and one with none names no body,
  /// so neither answers this request.
  private static Optional<TransactionState> stateOf(StoredReceipt receipt, byte[] body) {
    return switch (TransactionState.read(body)) {
      case Parsed.Accepted<TransactionState> accepted
          when accepted.value().key().equals(receipt.sentRequest().key())
              && accepted.value().cells() == receipt.sentRequest().cellCount()
              && accepted.value().request().records(receipt.requestFingerprint()) ->
          Optional.of(accepted.value());
      case Parsed.Accepted<TransactionState> _, Parsed.Invalid<TransactionState> _ ->
          Optional.empty();
    };
  }

  /// What the receipt becomes when the state is `done` or `failed`, and nothing for a state that is
  /// still on its way.
  private static Optional<Result> ended(
      StoredReceipt receipt, TransactionState state, Place place, String directory) {
    return switch (state.progress()) {
      case Progress.Done _ ->
          Optional.of(new Result.Ended(new StoredReceipt.Status.Done(state), List.of()));
      case Progress.Failed failed -> {
        var status = new StoredReceipt.Status.Failed(state);
        Cause cause = Answers.failureCause(failed.failure().code());
        var findings = new ArrayList<Finding>();
        findings.add(new Finding.Plain(Code.APPLY_FAILED, cause, place));
        NotPutBack.finding(directory, receipt.id(), status).ifPresent(findings::add);
        yield Optional.of(new Result.Ended(status, List.copyOf(findings)));
      }
      case Progress.Queued _, Progress.Running _, Progress.Restoring _ -> Optional.empty();
    };
  }

  /// A refusal of the submission. One that reserves no key fails the receipt, and so does
  /// `key_used`: a site never sends a key twice, so the key's transaction is another site's and
  /// this request was never accepted. Any other answer leaves the key's fate unknown.
  private static Result refused(SyncAnswer answer, Place place) {
    if (Refusal.read(answer.body(), Route.CREATE_TRANSACTION)
            instanceof Parsed.Accepted<Refusal> accepted
        && accepted.value().code().status() == answer.statusCode()) {
      RefusalCode code = accepted.value().code();
      return Answers.refusalCause(code)
          .<Result>map(cause -> {
            var finding = new Finding.Plain(Code.APPLY_REFUSED, cause, place);
            if (RESERVES_NO_KEY.contains(code) || code == RefusalCode.KEY_USED) {
              return new Result.Ended(
                  new StoredReceipt.Status.FailedUnanswered(), List.of(finding));
            }
            return new Result.Open(List.of(finding));
          })
          .orElseGet(() -> open(Cause.UNEXPECTED_STATUS, place));
    }
    return open(Cause.UNEXPECTED_STATUS, place);
  }

  /// Waits before the next lookup of the transaction, or of a fidelity run or its readback.
  public static void pause(Place place) throws EngineIoException {
    try {
      Thread.sleep(POLL);
    } catch (InterruptedException _) {
      // The interrupt is the caller's to see, so it is restored before the failure is reported.
      Thread.currentThread().interrupt();
      throw new EngineIoException(
          place instanceof Place.WholeFile file ? file.path() : ".",
          "waiting for the transaction",
          new InterruptedIOException());
    }
  }
}
