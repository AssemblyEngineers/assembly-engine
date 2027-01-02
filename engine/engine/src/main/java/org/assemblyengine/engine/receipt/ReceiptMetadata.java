package org.assemblyengine.engine.receipt;

import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;

/// A checked record and file declarations for shared planning. A sent request supplies its own
/// dimension only when read. Its declared fingerprint cannot establish the contents of the file.
public record ReceiptMetadata(
    String id,
    StoredReceipt.Kind kind,
    String planId,
    String server,
    StoredReceipt.Status status,
    Optional<String> indexAfter,
    Optional<StoredReceipt.ClaimEntry> claimEntry,
    Optional<Fingerprint> request,
    Optional<String> offlineDimension,
    Fingerprint body)
    implements ReceiptIdentity {
  /// The number of this receipt in the checked sequence.
  @Override
  public long number() {
    return Long.parseLong(id.substring(2));
  }
}
