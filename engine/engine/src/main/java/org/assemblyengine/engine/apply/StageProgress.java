package org.assemblyengine.engine.apply;

import java.util.ArrayList;
import java.util.List;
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
  /// of their ids, so the last receipt of a stage is its latest.
  static StageProgress of(String planId, String server, int stages, List<StoredReceipt> receipts) {
    var latest = new StoredReceipt[stages];
    for (StoredReceipt receipt : receipts) {
      if (receipt.planId().equals(planId)
          && receipt.server().equals(server)
          && receipt.kind() instanceof StoredReceipt.Kind.Apply apply
          && apply.stage().isPresent()
          && apply.stage().getAsInt() < stages) {
        latest[apply.stage().getAsInt()] = receipt;
      }
    }

    var applied = new ArrayList<Boolean>(stages);
    for (StoredReceipt receipt : latest) {
      applied.add(receipt != null && receipt.status() instanceof StoredReceipt.Status.Done);
    }

    return new StageProgress(applied);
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
