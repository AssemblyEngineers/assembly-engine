package org.assemblyengine.engine.apply;

import java.net.HttpURLConnection;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.apply.server.NotPutBack;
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
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.ServersFile;
import org.assemblyengine.engine.sync.SyncAnswer;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionState;

/// Resolves unfinished receipts in receipt order under the index lock, after pending index changes
/// have been replayed. A `prepared` transaction is resolved by lookup on its original target. A
/// `done` receipt without `index` still needs a merge or unmerge. A refusal stops recovery at that
/// receipt and keeps any progress already recorded.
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
  /// @param notPutBack the AE6019 findings of the receipts this reconciliation made failed, which
  ///   no one has seen, since the run that sent each transaction did not learn how it ended
  record Settled(List<StoredReceipt> receipts, Map<String, Info> infos, List<Finding> notPutBack) {}

  /// The resolved receipt status and the server info read before the lookup.
  record Ended(StoredReceipt.Status status, Info info) {}

  /// The refusal that stops recovery, followed by the findings of the receipts already made failed.
  /// Those receipts are settled, so no later run would give their findings.
  private static Outcome<Settled> stopped(List<Finding> refusal, List<Finding> notPutBack) {
    return new Outcome.Refused<>(Stream.concat(refusal.stream(), notPutBack.stream()).toList());
  }

  /// Settles the receipts to reconcile, one at a time in ascending order of id, given the receipts
  /// as the reader accepted them and a pending change completed.
  Outcome<Settled> run(List<StoredReceipt> accepted) throws EngineIoException {
    var current = new ArrayList<>(accepted);
    var infos = new LinkedHashMap<String, Info>();
    var notPutBack = new ArrayList<Finding>();
    for (int i = 0; i < current.size(); i++) {
      StoredReceipt receipt = current.get(i);
      if (receipt.indexAfter().isPresent()) {
        continue;
      }
      if (receipt.status() instanceof StoredReceipt.Status.Prepared && receipt.indexOnly()) {
        // An unsent apply or rollback can complete locally. Its index change follows below.
        receipt = store.complete(receipt, new StoredReceipt.Status.Done(Optional.empty()));
        current.set(i, receipt);
      } else if (receipt.status() instanceof StoredReceipt.Status.Prepared) {
        switch (lookUp(receipt)) {
          case Outcome.Refused<Ended> refused -> {
            return stopped(refused.findings(), notPutBack);
          }
          case Outcome.Done<Ended> done -> {
            Ended ended = done.value();
            receipt = store.complete(receipt, ended.status());
            current.set(i, receipt);
            infos.put(receipt.server(), ended.info());
            NotPutBack.finding(receipt.id(), ended.status()).ifPresent(notPutBack::add);
          }
        }
      }

      if (receipt.status() instanceof StoredReceipt.Status.Done) {
        Optional<Finding> refused =
            switch (receipt.kind()) {
              case StoredReceipt.Kind.Apply recorded -> merge(current, receipt, recorded);
              case StoredReceipt.Kind.Rollback rollback ->
                  unmerge(current, receipt, rollback.rollsBack());
            };
        if (refused.isPresent()) {
          return stopped(List.of(refused.get()), notPutBack);
        }
      }
    }

    return new Outcome.Done<>(new Settled(current, infos, notPutBack));
  }

  /// An unknown transaction is final only if the server tick read before lookup is strictly past
  /// the stored expiry. Otherwise the server could still accept the original request.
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

  /// Recovery needs a request fingerprint because different sites can use the same key. A checked
  /// store can read legacy results without fingerprints. Such a lookup leaves the receipt prepared
  /// because the key and cell count alone cannot identify the request.
  private static Outcome<Ended> state(StoredReceipt receipt, byte[] body, Info info, Place place) {
    if (!(TransactionState.read(body) instanceof Parsed.Accepted<TransactionState>(var state))
        || !state.key().equals(receipt.sentRequest().key())
        || !(state.request() instanceof TransactionState.Request.Recorded recorded)) {
      return refused(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, place));
    }
    // A same-key lookup may describe a different request, whose cell count is independent.
    if (!recorded.records(receipt.requestFingerprint())) {
      return new Outcome.Done<>(new Ended(new StoredReceipt.Status.FailedUnanswered(), info));
    }
    if (state.cells() != receipt.sentRequest().cellCount()) {
      return refused(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, place));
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

  /// Whether the answer is the 404 refusal `transaction_unknown` of the lookup.
  private static boolean unknown(SyncAnswer answer) {
    return answer.statusCode() == HttpURLConnection.HTTP_NOT_FOUND
        && Refusal.read(answer.body(), Route.GET_TRANSACTION)
            instanceof Parsed.Accepted<Refusal> accepted
        && accepted.value().code() == RefusalCode.TRANSACTION_UNKNOWN;
  }

  /// Apply recovery needs the plan directory for the selected request's ownership and releases.
  private Optional<Finding> merge(
      List<StoredReceipt> current, StoredReceipt applied, StoredReceipt.Kind.Apply recorded)
      throws EngineIoException {
    return switch (PlanReader.read(site, applied.planId())) {
      case Reading.Refused(var refused) ->
          Optional.of(PlanReader.unreadable(applied.planId(), refused.cause()));
      case Reading.Accepted(var whole) -> mergeWith(current, applied, recorded, whole);
    };
  }

  /// A stopped apply must still match the pre-merge index. Read the selected dimension when the
  /// request releases ownership because an omitted release can be outside all recorded chunks.
  private Optional<Finding> mergeWith(
      List<StoredReceipt> current,
      StoredReceipt applied,
      StoredReceipt.Kind.Apply recorded,
      PlanReading.Accepted whole)
      throws EngineIoException {
    Optional<ReceiptPlan> own = ReceiptPlan.match(store, applied, whole);
    if (own.isEmpty()) {
      return Optional.of(reconcileFinding(applied, Cause.WRONG_PLAN));
    }

    ReceiptPlan matched = own.get();
    PlanReading.Request request = matched.request();
    var chunks = IndexChange.chunks(request, applied);
    var read =
        request.releases().names().isEmpty()
            ? IndexReader.part(site, current, chunks)
            : IndexReader.partWithDimension(site, current, chunks, request.dimension());
    return switch (read) {
      case Reading.Refused<IndexView> refused -> Optional.of(refused.refusal().finding(Code.INDEX));
      case Reading.Accepted<IndexView> index when !matched.matchesIndex(recorded, index.value()) ->
          Optional.of(reconcileFinding(applied, Cause.WRONG_PLAN));
      case Reading.Accepted<IndexView> index -> {
        replaceAll(
            current,
            IndexFiles.commit(
                lock, site, store, current, IndexChange.merge(index.value(), applied, request)));
        yield Optional.empty();
      }
    };
  }

  /// Rollback recovery finds the affected chunks in the apply receipt. Once the index read
  /// succeeds, mark the apply receipt `rolled_back` if needed, then commit the unmerge.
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
  static Finding reconcileFinding(StoredReceipt receipt, Cause cause) {
    var place = new Place.WholeFile(ReceiptStore.RECEIPTS + "/" + receipt.id());
    return new Finding.Named(Code.APPLY_RECONCILE, cause, place, receipt.id());
  }
}
