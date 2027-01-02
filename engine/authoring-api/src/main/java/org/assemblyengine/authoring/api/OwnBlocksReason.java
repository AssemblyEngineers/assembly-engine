package org.assemblyengine.authoring.api;

/// Why the target's writes could not be enumerated.
///
/// @since 0.2.21
public enum OwnBlocksReason {
  /// The solve has no snapshot.
  NO_SNAPSHOT,
  /// The store is unreadable, refused or has an unmerged receipt.
  STORE,
  /// The snapshot does not cover a candidate.
  OUTSIDE_CAPTURE,
  /// A candidate's write or adoption cannot be established.
  EVIDENCE
}
