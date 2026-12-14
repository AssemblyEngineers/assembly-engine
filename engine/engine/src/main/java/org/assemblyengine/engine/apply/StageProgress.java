package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.core.EngineIoException;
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
    List<Integer> sizes = plan.staging().orElseThrow().stages();
    int[] offsets = new int[sizes.size() + 1];
    for (int i = 0; i < sizes.size(); i++) {
      offsets[i + 1] = offsets[i] + sizes.get(i);
    }

    for (StoredReceipt receipt : receipts) {
      OptionalInt stage = stageOf(receipt, plan.planId(), server, sizes.size());
      if (stage.isEmpty()) {
        continue;
      }
      int i = stage.getAsInt();
      var units = plan.cells().units().subList(offsets[i], offsets[i + 1]);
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
