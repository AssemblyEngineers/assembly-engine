package org.assemblyengine.engine.sync;

import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;

/// What a fetch makes of an answer to a read route that is not a 200: a refusal the route lists,
/// that carries the status of its code, is the server's refusal under its own code, and any other
/// answer, a refusal the route does not list, another status or a body that is no refusal, is an
/// answer the engine does not accept.
public final class SyncRefusals {
  private SyncRefusals() {}

  /// The finding for an answer to the route that is not a 200.
  public static Finding of(SyncAnswer answer, Route route) {
    if (Refusal.read(answer.body(), route) instanceof Parsed.Accepted<Refusal> accepted
        && accepted.value().code().status() == answer.statusCode()) {
      return new Finding.Plain(Code.SYNC_REFUSED, cause(accepted.value().code()), Place.NONE);
    }

    return new Finding.Plain(Code.APPLY_ANSWER, Cause.UNEXPECTED_STATUS, Place.NONE);
  }

  /// The cause kind of a refusal a read route answers with.
  private static Cause cause(RefusalCode code) {
    return switch (code) {
      case UNAUTHORIZED -> Cause.UNAUTHORIZED;
      case INVALID_JSON -> Cause.INVALID_JSON;
      case INVALID_MEMBERS -> Cause.INVALID_MEMBERS;
      case TOO_MANY_CHUNKS -> Cause.TOO_MANY_CHUNKS;
      case UNKNOWN_DIMENSION -> Cause.UNKNOWN_DIMENSION;
      case BODY_TOO_LARGE -> Cause.BODY_TOO_LARGE;
      case FAULT -> Cause.FAULT;
      case TRANSACTION_UNKNOWN,
          INVERSE_UNAVAILABLE,
          TRANSACTION_ACTIVE,
          KEY_USED,
          TOO_MANY_CELLS,
          REQUEST_EXPIRED,
          INVALID_CELLS,
          PROTECTED,
          SCRATCH_REGION,
          CHUNK_UNAVAILABLE,
          STALE_VERSION,
          NO_SCRATCH_BOX,
          OUTSIDE_SCRATCH_BOX,
          NOT_FIDELITY,
          NOT_AWAITING_CLEANUP ->
          throw new EngineFault(
              "read-route-answers-its-refusals", code + " is not a refusal of a read route");
    };
  }
}
