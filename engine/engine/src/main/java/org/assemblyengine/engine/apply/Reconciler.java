package org.assemblyengine.engine.apply;

import java.net.HttpURLConnection;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.Servers;
import org.assemblyengine.engine.store.ServersFile;
import org.assemblyengine.engine.store.SyncAnswer;
import org.assemblyengine.engine.store.SyncClient;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionState;

/// Settles each receipt that the store holds without `index`, in order of id, while the operation
/// holds the index lock: step 3 of the apply pipeline, and the first decision of a rollback. A
/// `prepared` receipt's transaction is looked up on the server the receipt names, never sent again,
/// and a receipt that is `done` is merged into the index, or for a rollback the receipt it names is
/// unmerged. The first refusal ends it, leaving the receipt it was on as it was.
final class Reconciler {
  private static final String TRANSACTIONS = "/v1/transactions/";

  private final Path site;
  private final IndexFiles.Lock lock;
  private final ReceiptStore store;
  private final String serversFile;

  /// A reconciler of the site's store, under the lock the operation holds, that finds each
  /// receipt's server in the `servers.json` at the path `serversFile`.
  Reconciler(Path site, IndexFiles.Lock lock, ReceiptStore store, String serversFile) {
    this.site = site;
    this.lock = lock;
    this.store = store;
    this.serversFile = serversFile;
  }

  /// Every receipt to reconcile is settled.
  ///
  /// @param receipts the store's receipts as reconciliation left them
  /// @param infos the last info reconciliation received from each server it looked a receipt up on,
  ///   by the server's name, which a later request to that server takes its tick and protection
  ///   version from
  record Settled(List<StoredReceipt> receipts, Map<String, Info> infos) {}

  /// The transaction's end is known, after the expiry info `info`.
  record Ended(StoredReceipt.Status status, Info info) {}

  /// Settles the receipts to reconcile, one at a time in ascending order of id, given the receipts
  /// as the reader accepted them and a pending change completed.
  Outcome<Settled> run(List<StoredReceipt> accepted) throws EngineIoException {
    var current = new ArrayList<>(accepted);
    var infos = new LinkedHashMap<String, Info>();
    for (int i = 0; i < current.size(); i++) {
      StoredReceipt receipt = current.get(i);
      if (receipt.indexAfter().isPresent()) {
        continue;
      }
      if (receipt.status() instanceof StoredReceipt.Status.Prepared && receipt.indexOnly()) {
        // It sent no transaction, so there is none to look up: what was left to do is the change
        // to the index, and that is made from the receipt and the plan alone.
        receipt = store.complete(receipt, new StoredReceipt.Status.Done(Optional.empty()));
        current.set(i, receipt);
      } else if (receipt.status() instanceof StoredReceipt.Status.Prepared) {
        switch (lookUp(receipt)) {
          case Outcome.Refused<Ended> refused -> {
            return refused.refusedAs();
          }
          case Outcome.Done<Ended> done -> {
            Ended ended = done.value();
            receipt = store.complete(receipt, ended.status());
            current.set(i, receipt);
            infos.put(receipt.server(), ended.info());
          }
        }
      }

      if (receipt.status() instanceof StoredReceipt.Status.Done) {
        Optional<Finding> refused =
            switch (receipt.kind()) {
              case StoredReceipt.Kind.Apply _ -> merge(current, receipt);
              case StoredReceipt.Kind.Rollback rollback ->
                  unmerge(current, receipt, rollback.rollsBack());
            };
        if (refused.isPresent()) {
          return new Outcome.Refused<>(List.of(refused.get()));
        }
      }
    }

    return new Outcome.Done<>(new Settled(current, infos));
  }

  /// Asks the receipt's server for its info and then for the receipt's transaction, each once, and
  /// says what the receipt becomes.
  private Outcome<Ended> lookUp(StoredReceipt receipt) throws EngineIoException {
    var place = new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receipt.id());
    Servers.Server server;
    switch (ServersFile.find(site, serversFile, receipt.server())) {
      case Outcome.Refused<ServersFile.Selected> refused -> {
        return refused.refusedAs();
      }
      case Outcome.Done<ServersFile.Selected> selected -> server = selected.value().server();
    }

    Info info;
    switch (Answers.info(server, place)) {
      case Outcome.Refused<Info> refused -> {
        return refused.refusedAs();
      }
      case Outcome.Done<Info> read -> info = read.value();
    }

    String id = TransactionState.idOf(receipt.sentRequest().key());
    SyncAnswer answer = SyncClient.get(server, TRANSACTIONS + id, "");
    if (answer.statusCode() == HttpURLConnection.HTTP_OK) {
      return state(receipt, answer.body(), info, place);
    }
    if (unknown(answer)) {
      return info.tick() > receipt.sentRequest().notAfterTick()
          ? new Outcome.Done<>(new Ended(new StoredReceipt.Status.FailedUnanswered(), info))
          : refused(reconcileFinding(receipt, Cause.NOT_EXPIRED));
    }
    return refused(Answers.readRefusal(Route.GET_TRANSACTION, answer, place));
  }

  /// What a 200 answer to the lookup makes of the receipt: the receipt's state ends it as its
  /// `state` says or refuses while it is on its way, another request's state fails it with no
  /// result, and any other body is refused.
  private static Outcome<Ended> state(StoredReceipt receipt, byte[] body, Info info, Place place) {
    if (TransactionState.read(body) instanceof Parsed.Accepted<TransactionState> accepted
        && accepted.value().key().equals(receipt.sentRequest().key())
        && accepted.value().cells() == receipt.sentRequest().cellCount()
        && accepted.value().request() instanceof TransactionState.Request.Recorded recorded) {
      TransactionState state = accepted.value();
      if (!recorded.records(receipt.requestFingerprint())) {
        return new Outcome.Done<>(new Ended(new StoredReceipt.Status.FailedUnanswered(), info));
      }

      return switch (state.progress()) {
        case Progress.Done _ ->
            new Outcome.Done<>(new Ended(new StoredReceipt.Status.Done(state), info));
        case Progress.Failed _ ->
            new Outcome.Done<>(new Ended(new StoredReceipt.Status.Failed(state), info));
        case Progress.Queued _, Progress.Running _, Progress.Restoring _ ->
            refused(reconcileFinding(receipt, Cause.NOT_ENDED));
      };
    }
    return refused(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, place));
  }

  /// Whether the answer is the 404 refusal `transaction_unknown` of the lookup.
  private static boolean unknown(SyncAnswer answer) {
    return answer.statusCode() == HttpURLConnection.HTTP_NOT_FOUND
        && Refusal.read(answer.body(), Route.GET_TRANSACTION)
            instanceof Parsed.Accepted<Refusal> accepted
        && accepted.value().code() == RefusalCode.TRANSACTION_UNKNOWN;
  }

  /// Merges a done apply receipt with the plan its `plan_id` names, and puts the receipt with its
  /// `index` in the list.
  private Optional<Finding> merge(List<StoredReceipt> current, StoredReceipt applied)
      throws EngineIoException {
    return switch (PlanReader.read(site, applied.planId())) {
      case Reading.Refused(var refused) ->
          Optional.of(PlanReader.unreadable(applied.planId(), refused.cause()));
      case Reading.Accepted(var whole) -> mergeWith(current, applied, whole);
    };
  }

  /// Merges the cells of the receipt's own stage of the plan the reader accepted.
  private Optional<Finding> mergeWith(
      List<StoredReceipt> current, StoredReceipt applied, PlanReading.Accepted whole)
      throws EngineIoException {
    // A stage receipt merges the cells of its stage alone, and a plan that has no such stage is not
    // the plan the receipt applied.
    var stage = ((StoredReceipt.Kind.Apply) applied.kind()).stage();
    Optional<PlanReading.Accepted> own =
        stage.isPresent() ? whole.forReceipt(stage.getAsInt()) : whole.forReceipt();
    if (own.isEmpty()) {
      return Optional.of(reconcileFinding(applied, Cause.WRONG_PLAN));
    }

    PlanReading.Accepted plan = own.get();
    return switch (IndexReader.part(site, current, IndexChange.chunks(plan, applied))) {
      case Reading.Refused<IndexView> refused -> Optional.of(refused.refusal().finding(Code.INDEX));
      case Reading.Accepted<IndexView> index -> {
        replaceAll(
            current,
            IndexFiles.commit(
                lock, site, store, current, IndexChange.merge(index.value(), applied, plan)));
        yield Optional.empty();
      }
    };
  }

  /// Unmerges the apply receipt that a done rollback receipt names, from the receipt store alone. A
  /// named receipt still `done` is a rollback that a stop cut off before the receipt it names
  /// moved, and it moves to `rolled_back` before the unmerge, once the partial read has accepted
  /// the index, so a refusal changes no receipt.
  private Optional<Finding> unmerge(
      List<StoredReceipt> current, StoredReceipt rollback, String rollsBack)
      throws EngineIoException {
    int at = indexOf(current, rollsBack);
    StoredReceipt named = current.get(at);
    Rollbacker.Cells cells = Rollbacker.cells(store, named);
    return switch (IndexReader.part(site, current, cells.chunks())) {
      case Reading.Refused<IndexView> refused -> Optional.of(refused.refusal().finding(Code.INDEX));
      case Reading.Accepted<IndexView> index -> {
        StoredReceipt applied =
            named.status() instanceof StoredReceipt.Status.Done
                ? store.markRolledBack(named, rollback)
                : named;
        current.set(at, applied);
        replaceAll(
            current,
            IndexFiles.commit(
                lock,
                site,
                store,
                current,
                IndexChange.unmerge(index.value(), applied, rollback, cells.chunks())));
        yield Optional.empty();
      }
    };
  }

  /// The position in the list of the receipt with the id, which the reader found in the store.
  private static int indexOf(List<StoredReceipt> receipts, String id) {
    for (int i = 0; i < receipts.size(); i++) {
      if (receipts.get(i).id().equals(id)) {
        return i;
      }
    }
    throw new EngineFault(
        "rollback-names-a-receipt-of-the-store", id + " is not a receipt the reader accepted");
  }

  private static void replaceAll(List<StoredReceipt> current, List<StoredReceipt> committed) {
    current.clear();
    current.addAll(committed);
  }

  private static Outcome<Ended> refused(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }

  /// An `AE6014` finding, named by the receipt's id and placed at its directory.
  private static Finding reconcileFinding(StoredReceipt receipt, Cause cause) {
    var place = new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receipt.id());
    return new Finding.Named(Code.APPLY_RECONCILE, cause, place, receipt.id());
  }
}
