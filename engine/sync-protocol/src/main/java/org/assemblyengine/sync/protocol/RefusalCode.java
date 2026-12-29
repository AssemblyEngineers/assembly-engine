package org.assemblyengine.sync.protocol;

/// The cause kind of a refusal, with the HTTP status the protocol answers it with. A code's name on
/// the wire is its name in lowercase.
public enum RefusalCode {
  /// The request does not carry the configured key.
  UNAUTHORIZED(401),
  /// The body is not canonical JSON.
  INVALID_JSON(400),
  /// The body or the parameters break a rule of the wire format.
  INVALID_MEMBERS(400),
  /// The mod never accepted a transaction with this id.
  TRANSACTION_UNKNOWN(404),
  /// The known transaction cannot authorize a rollback with running water.
  INVERSE_UNAVAILABLE(409),
  /// Another transaction is queued, running or restoring, or a fidelity run is pending cleanup.
  TRANSACTION_ACTIVE(409),
  /// The key is reserved.
  KEY_USED(409),
  /// The body is over 64 MiB.
  BODY_TOO_LARGE(413),
  /// The request has more than 2,000,000 cells.
  TOO_MANY_CELLS(422),
  /// The box has more than 2,112 chunks, or a unit's reach holds more than 1,024 chunks.
  TOO_MANY_CHUNKS(422),
  /// The server has no such dimension.
  UNKNOWN_DIMENSION(422),
  /// The game time is past `not_after_tick`.
  REQUEST_EXPIRED(422),
  /// A cell is outside the dimension, repeated or invalid for the registry.
  INVALID_CELLS(422),
  /// A cell lies in a protection.
  PROTECTED(422),
  /// A cell of a plan transaction lies in the scratch box.
  SCRATCH_REGION(422),
  /// A cell's chunk would not be `ok`.
  CHUNK_UNAVAILABLE(422),
  /// A protection list's version is not greater than the one the server holds.
  STALE_VERSION(409),
  /// A fidelity run was sent to a server with no scratch box.
  NO_SCRATCH_BOX(422),
  /// A cell of a fidelity run lies outside the scratch box.
  OUTSIDE_SCRATCH_BOX(422),
  /// The transaction to clean up is a plan transaction.
  NOT_FIDELITY(422),
  /// The fidelity run to clean up does not await its cleanup.
  NOT_AWAITING_CLEANUP(409),
  /// The mod broke an invariant of its own.
  FAULT(500);

  private final int status;

  RefusalCode(int status) {
    this.status = status;
  }

  /// The HTTP status of an answer with this code. Each code has one.
  public int status() {
    return status;
  }
}
