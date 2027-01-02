package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// Where the stages of a plan made with `--stage` stand on one server in a receipt store: a stage
/// is applied exactly when its latest apply receipt to that server is `done`, so a stage whose
/// latest receipt there is `failed`, `prepared` or `rolled_back`, or that has none, is not. A
/// receipt that names another server says nothing about this one, since that server's world is
/// where the stage was written.
///
/// @param applied whether each stage is applied, in the order of `stages.json`
record StageProgress(List<Boolean> applied) {
  /// An indexed inverse retires its apply even while the original receipt still says done.
  static List<StoredReceipt> surviving(List<StoredReceipt> receipts) {
    var indexed = new LinkedHashMap<String, StoredReceipt>();
    for (var receipt : receipts) {
      if (!(receipt.status() instanceof StoredReceipt.Status.Done)
          || receipt.indexAfter().isEmpty()) continue;
      if (receipt.kind() instanceof StoredReceipt.Kind.Rollback inverse) {
        indexed.remove(inverse.rollsBack());
      } else {
        indexed.put(receipt.id(), receipt);
      }
    }
    return List.copyOf(indexed.values());
  }

  /// The progress of the plan's `stages` stages on `server` in the receipts, which are in the order
  /// of their ids, so the last receipt of a stage is its latest. The caller checks that the stage
  /// receipts match the plan before using their progress.
  static StageProgress of(String planId, String server, int stages, List<StoredReceipt> receipts) {
    var latest = new StoredReceipt[stages];
    for (StoredReceipt receipt : receipts) {
      OptionalInt stage = stageOf(receipt, planId, server, stages);
      if (stage.isPresent()) {
        latest[stage.getAsInt()] = receipt;
      }
    }

    var applied = new ArrayList<Boolean>(stages);
    for (StoredReceipt receipt : latest) {
      applied.add(receipt != null && receipt.status() instanceof StoredReceipt.Status.Done);
    }

    return new StageProgress(applied);
  }

  /// Validates the stage receipts on this server before their states can decide where to resume. A
  /// receipt with another stage's units can hide an applied stage even when a later receipt
  /// supersedes the receipt at the stage number it names.
  static Optional<StoredReceipt> firstRequestMismatch(
      ReceiptStore store, PlanReading.Accepted plan, String server, List<StoredReceipt> receipts)
      throws EngineIoException {
    int stages = plan.staging().orElseThrow().stages().size();

    for (StoredReceipt receipt : receipts) {
      OptionalInt stage = stageOf(receipt, plan.planId(), server, stages);
      if (stage.isEmpty()) {
        continue;
      }
      var units = plan.stageUnits(stage.getAsInt());
      if (ReceiptPlan.requestMasks(store, receipt, plan.dimension(), units).isEmpty()) {
        return Optional.of(receipt);
      }
    }
    return Optional.empty();
  }

  /// Only an addressable stage of this plan and server can contribute to progress.
  private static OptionalInt stageOf(
      StoredReceipt receipt, String planId, String server, int stages) {
    if (receipt.planId().equals(planId)
        && receipt.server().equals(server)
        && receipt.kind() instanceof StoredReceipt.Kind.Apply apply
        && apply.stage().isPresent()
        && apply.stage().getAsInt() < stages) {
      return apply.stage();
    }
    return OptionalInt.empty();
  }

  /// The first stage that is not applied, or the count of stages when every one is.
  int firstUnapplied() {
    int first = applied.indexOf(false);
    return first < 0 ? applied.size() : first;
  }

  /// Whether a stage after the first one that is not applied is applied.
  boolean appliedPastUnapplied() {
    return applied
        .subList(Math.min(firstUnapplied() + 1, applied.size()), applied.size())
        .contains(true);
  }
}
