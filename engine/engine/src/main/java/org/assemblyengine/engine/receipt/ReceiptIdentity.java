package org.assemblyengine.engine.receipt;

import java.util.Optional;

/// The fields used to check the history sequence and ownership index independently of request
/// cells.
public sealed interface ReceiptIdentity permits StoredReceipt, ReceiptMetadata {
  /// The identifier in the checked directory name.
  String id();

  /// The sequence number encoded in the identifier.
  long number();

  /// The apply or inverse and its recorded metadata.
  StoredReceipt.Kind kind();

  /// The plan that the apply or inverse concerns.
  String planId();

  /// The server recorded for the change.
  String server();

  /// The recorded outcome before any imported status projection.
  StoredReceipt.Status status();

  /// The fingerprint of the resulting index when the change was indexed.
  Optional<String> indexAfter();

  /// The shared assembly and its optional claims file declaration.
  Optional<StoredReceipt.ClaimEntry> claimEntry();
}
