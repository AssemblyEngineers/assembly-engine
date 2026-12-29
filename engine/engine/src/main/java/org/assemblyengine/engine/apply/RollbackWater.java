package org.assemblyengine.engine.apply;

import java.net.HttpURLConnection;
import java.util.List;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionState;

/// Choose the expectations before preparing a receipt. A lost submission answer still needs
/// reconciliation, never a second submission using different expectations.
enum RollbackWater {
  NONE,
  OLDER_MOD,
  MISSING,
  AVAILABLE;

  /// A server with a different journal may know the same key from another site.
  static Outcome<RollbackWater> check(
      Servers.Server server, Info info, Rollbacker.Undo undo)
      throws EngineIoException {
    if (!undo.cells().eligible()) {
      return new Outcome.Done<>(NONE);
    }
    if (!info.takesRunningWater()) {
      return new Outcome.Done<>(OLDER_MOD);
    }
    StoredReceipt applied = undo.applied();
    String key = applied.sentRequest().key();
    String id = TransactionState.idOf(key);
    var answer = SyncClient.get(server, "/v1/transactions/" + id, "");
    var place = new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + applied.id());
    if (Reconciler.unknown(answer)) {
      return new Outcome.Done<>(MISSING);
    }
    if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
      return new Outcome.Refused<>(
          List.of(Answers.readRefusal(Route.GET_TRANSACTION, answer, place)));
    }
    if (!(TransactionState.read(answer.body())
            instanceof Parsed.Accepted<TransactionState>(var state))
        || !state.key().equals(key)) {
      return new Outcome.Refused<>(
          List.of(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, place)));
    }
    boolean same =
        state.progress() instanceof Progress.Done
            && state.purpose() == Purpose.PLAN
            && state.cells() == applied.sentRequest().cellCount()
            && state.request().records(applied.requestFingerprint());
    return new Outcome.Done<>(same ? AVAILABLE : MISSING);
  }
}
