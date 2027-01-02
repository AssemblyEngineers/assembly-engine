package org.assemblyengine.engine.apply;

import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionState;

/// Choose the expectations before preparing a receipt. A lost submission answer still needs
/// reconciliation, never a second submission using different expectations.
enum RollbackWater {
  NONE,
  OLDER_MOD,
  MISSING,
  TOO_LARGE,
  AVAILABLE,
  /// A proven inverse would have to leave more cells for turned soil, so the inverse goes with the
  /// expectations as read.
  SOIL_TURNED,
  LEAF_DISTANCE;

  /// Only the proven inverse needs the version preference on submission.
  Info.Profile profile() {
    return this == AVAILABLE ? Info.Profile.CURRENT : Info.Profile.LEGACY;
  }

  /// A server with a different journal may know the same key from another site.
  static Outcome<RollbackWater> check(
      Servers.Server server, Info info, Rollbacker.Undo undo, LiveRollback.Readback readback)
      throws EngineIoException {
    if (undo.cells().eligible().isEmpty()) {
      return new Outcome.Done<>(NONE);
    }
    if (readback.exactLeavesFewer()) {
      return new Outcome.Done<>(exactReason(readback));
    }
    if (!info.takesRunningWater()) {
      return new Outcome.Done<>(OLDER_MOD);
    }
    StoredReceipt applied = undo.applied();
    String key = applied.sentRequest().key();
    String id = TransactionState.idOf(key);
    var answer = SyncClient.inverse(server, id);
    var place = new Place.WholeFile(undo.directory() + "/" + applied.id());
    if (Reconciler.unknown(answer)
        || (answer.statusCode() == HttpURLConnection.HTTP_CONFLICT
            && Refusal.read(answer.body(), Route.GET_TRANSACTION)
                instanceof Parsed.Accepted<Refusal>(var refusal)
            && refusal.code() == RefusalCode.INVERSE_UNAVAILABLE)) {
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

  private static RollbackWater exactReason(LiveRollback.Readback readback) {
    return readback.expectations().values().stream().anyMatch(ContentEquality::isTurningSoil)
        ? SOIL_TURNED
        : LEAF_DISTANCE;
  }

  /// Only a 0.4.0 run that had to give up the relaxed inverse reports a fallback.
  void warn(Rollbacker.Undo undo, Consumer<List<Finding>> warned) {
    if (this == MISSING || this == TOO_LARGE) {
      var place = new Place.WholeFile(undo.directory() + "/" + undo.applied().id());
      var cause = this == MISSING ? Cause.NO_RECORD : Cause.TOO_LARGE;
      warned.accept(List.of(new Finding.Plain(Code.ROLLBACK_FALLBACK, cause, place)));
    }
  }

  /// A failed expectation elsewhere in the request says nothing about running water.
  List<Finding> findings(Rollbacker.Undo undo, StoredReceipt completed, List<Finding> original) {
    // A receipt mark or a water write establishes that the apply had water beyond its marked path.
    boolean markedOnly = this != AVAILABLE && this != SOIL_TURNED;
    // A leaf change alone cannot justify the soil finding or a warning about the mod version.
    if (this == LEAF_DISTANCE || this == TOO_LARGE || (markedOnly && !undo.cells().hasWater())) {
      return original;
    }
    if (!(completed.status() instanceof StoredReceipt.Status.Failed failed)
        || !(failed.result().progress() instanceof Progress.Failed progress)
        || progress.failure().code() != FailureCode.EXPECTATION_FAILED
        || progress.failure().places().stream()
            .noneMatch(place ->
                place instanceof org.assemblyengine.sync.protocol.Place.AtCell at
                    && undo.cells().eligible().contains(at.cell()))) {
      return original;
    }
    Code code = this == SOIL_TURNED ? Code.ROLLBACK_SOIL : Code.ROLLBACK_WATER;
    Cause cause =
        switch (this) {
          case AVAILABLE, SOIL_TURNED -> Cause.CHANGED;
          case OLDER_MOD -> Cause.TOO_OLD;
          case MISSING -> Cause.NO_RECORD;
          case NONE, TOO_LARGE, LEAF_DISTANCE ->
              throw new IllegalStateException("a rollback with no eligible cell reported one");
        };
    var findings = new ArrayList<>(original);
    var place = new Place.WholeFile(undo.directory() + "/" + completed.id());
    findings.add(new Finding.Plain(code, cause, place));
    return List.copyOf(findings);
  }
}
