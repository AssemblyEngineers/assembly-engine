package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.server.NotPutBack;
import org.assemblyengine.engine.apply.server.Submission;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.ApplyPreparation;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.SharedRefresh;
import org.assemblyengine.engine.plan.cells.SharedRollback;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.ServersFile;
import org.assemblyengine.sync.protocol.Info;

/// Submit one checked stage under the shared world lock. Recovery uses only the original key.
public final class SharedWriter {
  private SharedWriter() {}

  /// A world command resolved this prefix to an exact ID before choosing the assembly.
  public record Selection(DigestPrefix prefix, Optional<String> expected) {}

  /// Select a plan in the named assembly and run the normal apply checks under one world lock.
  public static ApplyOutcome apply(
      OpenedWorld opened,
      DigestPrefix prefix,
      String serversFile,
      String targetName,
      ApplyMode mode,
      Consumer<List<Finding>> warned,
      BiConsumer<String, ApplyOutcome.Sent> finished)
      throws IOException {
    return apply(
        opened,
        new Selection(prefix, Optional.empty()),
        serversFile,
        targetName,
        mode,
        warned,
        finished);
  }

  /// A prefix must still select the same plan after acquiring the lock.
  public static ApplyOutcome apply(
      OpenedWorld opened,
      Selection selection,
      String serversFile,
      String targetName,
      ApplyMode mode,
      Consumer<List<Finding>> warned,
      BiConsumer<String, ApplyOutcome.Sent> finished)
      throws IOException {
    try (var lock =
        mode == ApplyMode.DRY_RUN
            ? IndexFiles.sharedReadLock(opened)
            : IndexFiles.sharedLock(opened, FileDurability.SYSTEM)) {
      return new Applier(opened)
          .applyShared(lock, selection, serversFile, targetName, mode, warned, finished);
    }
  }

  /// Keep the lock from the last comparison through the durable outcome and index publication.
  public static Outcome<StoredReceipt> send(
      OpenedWorld opened,
      String id,
      OptionalInt stage,
      ApplyPreparation preparation,
      String serversFile,
      FileDurability durability)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(opened, durability)) {
      var target = ServersFile.find(opened.root(), serversFile, preparation.server());
      if (target instanceof Outcome.Refused<ServersFile.Selected> refused)
        return refused.refusedAs();
      var server = ((Outcome.Done<ServersFile.Selected>) target).value().server();
      return send(lock, id, stage, preparation, server);
    }
  }

  /// Use the server that passed inspection and registry checks, even if the file changed since.
  static Outcome<StoredReceipt> send(
      IndexFiles.SharedLock lock,
      String id,
      OptionalInt stage,
      ApplyPreparation preparation,
      Servers.Server server)
      throws IOException {
    var receipt = Planner.prepareSharedWrite(lock, id, stage, preparation);
    var store = new ReceiptStore(lock.world());
    var request = store.requestBytes(receipt);
    if (!Fingerprint.of(request).text().equals(receipt.requestFingerprint())) {
      throw new Refusal(receipt.id(), "Request differs from the prepared receipt.");
    }
    return switch (Submission.run(
        server, receipt, request, Info.Profile.LEGACY, store.directory())) {
      case Submission.Result.Open open -> new Outcome.Refused<>(open.findings());
      case Submission.Result.Ended ended -> {
        var completed = store.complete(receipt, ended.status());
        if (!ended.findings().isEmpty()) {
          yield new Outcome.Refused<>(
              WriteRead.settled(server, lock.world().dimension(), completed, ended.findings()));
        }
        yield new Outcome.Done<>(Planner.publishSharedWrite(lock, completed));
      }
    };
  }

  /// Reverse a sent apply under the shared lock, using the recorded server and claim evidence.
  public static RollbackOutcome rollback(
      OpenedWorld opened, String id, String serversFile, FileDurability durability)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(opened, durability)) {
      var checked = SharedRollback.sent(lock, id);
      return new Rollbacker(opened).shared(lock, checked, serversFile);
    }
  }

  /// A durable result or pending decision needs no server. Only a prepared key needs lookup.
  public static Outcome<List<StoredReceipt>> recover(OpenedWorld opened, String serversFile)
      throws IOException {
    return recoverWithStatus(opened, serversFile).map(Recovery::receipts);
  }

  /// The status describes this attempt, independently of earlier receipts in the same world.
  public record Recovery(boolean changed, List<StoredReceipt> receipts) {}

  /// Keep the same lock across verification, any lookup and the final receipt inventory.
  public static Outcome<Recovery> recoverWithStatus(OpenedWorld opened, String serversFile)
      throws IOException {
    try (var lock = IndexFiles.sharedLock(opened, FileDurability.SYSTEM)) {
      var store = new ReceiptStore(opened);
      var recovery = lock.recoverWithStatus(new SharedRefresh());
      if (recovery.unfinished().isEmpty()) {
        return store.checked().map(rows -> new Recovery(recovery.hadWork(), rows));
      }
      var receipt = recovery.unfinished().orElseThrow();
      if (receipt.status() instanceof StoredReceipt.Status.Prepared) {
        var lookup = Reconciler.lookupShared(opened.root(), serversFile, store, receipt);
        if (lookup instanceof Outcome.Refused<StoredReceipt.Status> refused)
          return refused.refusedAs();
        receipt = store.complete(receipt, ((Outcome.Done<StoredReceipt.Status>) lookup).value());
        var skipped = NotPutBack.finding(store.directory(), receipt.id(), receipt.status());
        if (skipped.isPresent()) return new Outcome.Refused<>(List.of(skipped.orElseThrow()));
      }
      if (receipt.status() instanceof StoredReceipt.Status.Done) {
        Planner.publishSharedWrite(lock, receipt);
      }
      return store.checked().map(rows -> new Recovery(true, rows));
    }
  }
}
