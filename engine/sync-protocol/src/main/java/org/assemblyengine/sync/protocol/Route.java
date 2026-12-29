package org.assemblyengine.sync.protocol;

/// A route of the protocol, which decides the refusal codes it answers with.
public enum Route {
  /// `GET /v1/info`.
  INFO,
  /// `GET /v1/registry`.
  REGISTRY,
  /// `GET /v1/snapshot`.
  SNAPSHOT,
  /// `POST /v1/snapshot/stream`.
  SNAPSHOT_STREAM,
  /// `PUT /v1/protections`.
  PUT_PROTECTIONS,
  /// `POST /v1/transactions`.
  CREATE_TRANSACTION,
  /// `GET /v1/transactions/{id}`.
  GET_TRANSACTION,
  /// `POST /v1/transactions/{id}/restore`.
  RESTORE_TRANSACTION;

  /// Whether the route can answer with a refusal of this code.
  public boolean allows(RefusalCode code) {
    return switch (code) {
      case UNAUTHORIZED, INVALID_JSON, INVALID_MEMBERS, FAULT -> true;
      case TRANSACTION_UNKNOWN -> this == GET_TRANSACTION || this == RESTORE_TRANSACTION;
      case INVERSE_UNAVAILABLE -> this == GET_TRANSACTION;
      case TOO_MANY_CHUNKS ->
          this == SNAPSHOT || this == SNAPSHOT_STREAM || this == CREATE_TRANSACTION;
      case UNKNOWN_DIMENSION ->
          this == SNAPSHOT
              || this == SNAPSHOT_STREAM
              || this == PUT_PROTECTIONS
              || this == CREATE_TRANSACTION;
      case BODY_TOO_LARGE ->
          this == SNAPSHOT_STREAM || this == PUT_PROTECTIONS || this == CREATE_TRANSACTION;
      case TRANSACTION_ACTIVE -> this == PUT_PROTECTIONS || this == CREATE_TRANSACTION;
      case STALE_VERSION -> this == PUT_PROTECTIONS;
      case NOT_FIDELITY, NOT_AWAITING_CLEANUP -> this == RESTORE_TRANSACTION;
      case KEY_USED,
          TOO_MANY_CELLS,
          REQUEST_EXPIRED,
          INVALID_CELLS,
          PROTECTED,
          SCRATCH_REGION,
          NO_SCRATCH_BOX,
          OUTSIDE_SCRATCH_BOX,
          CHUNK_UNAVAILABLE ->
          this == CREATE_TRANSACTION;
    };
  }
}
