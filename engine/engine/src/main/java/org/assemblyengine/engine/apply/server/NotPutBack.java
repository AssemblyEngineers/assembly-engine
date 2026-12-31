package org.assemblyengine.engine.apply.server;

import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Progress;

/// The finding about the cells a failed transaction could not put back. The receipt keeps them in
/// its result, so the finding is the same whether the transaction ends in front of the user or its
/// receipt is read later.
public final class NotPutBack {
  private NotPutBack() {}

  /// The finding of a receipt with this status, named by the receipt and placed at its directory,
  /// or nothing for a status that is not a failed transaction that skipped a cell.
  public static Optional<Finding> finding(String receiptId, StoredReceipt.Status status) {
    return finding(ReceiptStore.RECEIPTS, receiptId, status);
  }

  /// Places the failure at the receipt that retains the skipped cells.
  public static Optional<Finding> finding(
      String directory, String receiptId, StoredReceipt.Status status) {
    if (status instanceof StoredReceipt.Status.Failed(var result)
        && result.progress() instanceof Progress.Failed failed
        && !failed.skipped().isEmpty()) {
      var cells =
          failed.skipped().stream()
              .map(at -> new FindingCells.Cell(at.x(), at.y(), at.z()))
              .toList();
      return Optional.of(
          new Finding.Named(
              Code.APPLY_NOT_PUT_BACK,
              Cause.CHANGED,
              new Place.WholeFile(directory + "/" + receiptId),
              receiptId,
              FindingCells.of(cells)));
    }
    return Optional.empty();
  }
}
