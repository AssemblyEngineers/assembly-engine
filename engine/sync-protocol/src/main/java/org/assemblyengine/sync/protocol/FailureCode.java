package org.assemblyengine.sync.protocol;

/// Why an accepted transaction failed. A code's name on the wire is its name in lowercase.
public enum FailureCode {
  /// A cell did not hold its `expect`.
  EXPECTATION_FAILED,
  /// An entity had nowhere to go.
  NO_SAFE_POSITION,
  /// A chunk the transaction writes stopped being safe to write.
  CHUNK_UNAVAILABLE,
  /// A neighbor chunk an entity could reach a written cell from, or that holds a block beside a
  /// changed cell, is not safe to load.
  NEIGHBOR_UNAVAILABLE,
  /// A block beside a changed cell that no cell of the request names would lose its support.
  SUPPORT_REMOVED,
  /// A durable update stalled for 30 seconds.
  DURABILITY_STALLED,
  /// The server stopped during the transaction.
  STOPPED,
  /// The mod broke an invariant of its own.
  FAULT
}
