package org.assemblyengine.engine.apply.server;

import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.directory.BlockFamily;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.SyncAnswer;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;

/// Reads the answers the apply client gets from a sync mod and turns the ones it cannot go on with
/// into findings: the info, the registry and a snapshot of a server, and the refusals of a route.
/// It keeps the read side of the sync protocol in one place for apply, rollback, reconciliation and
/// fidelity sampling.
public final class Answers {
  private static final String INFO_PATH = "/v1/info";
  private static final String REGISTRY_PATH = "/v1/registry";
  private static final String SNAPSHOT_PATH = "/v1/snapshot";

  private Answers() {}

  /// Asks a server for its info (`GET /v1/info`).
  public static Outcome<Info> info(Servers.Server server) throws EngineIoException {
    return info(server, Place.NONE);
  }

  /// Asks a server for its info, placing a finding at `place`: reconciliation places one at the
  /// receipt it asks for, and a fidelity sample at the family's record path.
  public static Outcome<Info> info(Servers.Server server, Place place) throws EngineIoException {
    return infoOf(SyncClient.get(server, INFO_PATH, ""), place);
  }

  /// Asks a server for its info and fails when it has not answered in full within `timeout`.
  static Outcome<Info> info(Servers.Server server, Duration timeout) throws EngineIoException {
    return infoOf(SyncClient.get(server, INFO_PATH, "", timeout), Place.NONE);
  }

  /// The info a server's answer holds, or the finding for a status or a body that is not one,
  /// placed at `place`.
  private static Outcome<Info> infoOf(SyncAnswer answer, Place place) {
    if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
      return new Outcome.Refused<>(List.of(readRefusal(Route.INFO, answer, place)));
    }

    return switch (Info.read(answer.body())) {
      case Parsed.Accepted<Info> accepted -> new Outcome.Done<>(accepted.value());
      case Parsed.Invalid<Info> _ ->
          new Outcome.Refused<>(
              List.of(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, place)));
    };
  }

  /// The identities of the requested blocks and the full registry used for fidelity sampling.
  public record RegistryPayload(SortedMap<String, BlockFamily> families, Registry registry) {
    public RegistryPayload {
      families = Collections.unmodifiableSortedMap(new TreeMap<>(families));
    }
  }

  /// Asks a server for its registry (`GET /v1/registry`) and reads the identity it gives each of
  /// the blocks.
  public static Outcome<RegistryPayload> registry(Servers.Server server, Collection<String> blocks)
      throws EngineIoException {
    SyncAnswer answer = SyncClient.get(server, REGISTRY_PATH, "");
    if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
      return new Outcome.Refused<>(List.of(readRefusal(Route.REGISTRY, answer, Place.NONE)));
    }

    return switch (Registry.read(answer.body())) {
      // An accepted answer is canonical JSON and a registry, as the families need.
      case Parsed.Accepted<Registry> accepted ->
          new Outcome.Done<>(
              new RegistryPayload(BlockFamily.of(answer.body(), blocks), accepted.value()));
      case Parsed.Invalid<Registry> _ ->
          new Outcome.Refused<>(
              List.of(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, Place.NONE)));
    };
  }

  /// Asks a server for a snapshot of a box of chunks in a dimension (`GET /v1/snapshot`), and
  /// refuses a 200 whose body is not a snapshot of that dimension and box.
  public static Outcome<Snapshot> snapshot(
      Servers.Server server, String dimension, Snapshot.Area box) throws EngineIoException {
    String query =
        "?dimension="
            + URLEncoder.encode(dimension, StandardCharsets.UTF_8)
            + "&cx="
            + box.cx()
            + "&cz="
            + box.cz()
            + "&count_x="
            + box.countX()
            + "&count_z="
            + box.countZ();
    SyncAnswer answer = SyncClient.get(server, SNAPSHOT_PATH, query);
    if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
      return new Outcome.Refused<>(List.of(readRefusal(Route.SNAPSHOT, answer, Place.NONE)));
    }

    return switch (Snapshot.read(answer.body())) {
      case Parsed.Accepted<Snapshot> accepted
          when accepted.value().dimension().equals(dimension)
              && accepted.value().box().equals(box) ->
          new Outcome.Done<>(accepted.value());
      case Parsed.Accepted<Snapshot> _, Parsed.Invalid<Snapshot> _ ->
          new Outcome.Refused<>(
              List.of(new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, Place.NONE)));
    };
  }

  /// The finding for a refused answer to a read of a route that is not the submission: a refusal of
  /// the route whose code `AE6001` takes, and otherwise an answer the route does not give.
  public static Finding readRefusal(Route route, SyncAnswer answer, Place place) {
    if (Refusal.read(answer.body(), route) instanceof Parsed.Accepted<Refusal> accepted
        && accepted.value().code().status() == answer.statusCode()) {
      return refusalCause(accepted.value().code())
          .filter(Code.SYNC_REFUSED.causes()::contains)
          .map(cause -> new Finding.Plain(Code.SYNC_REFUSED, cause, place))
          .orElseGet(() -> new Finding.Plain(Code.APPLY_ANSWER, Cause.UNEXPECTED_STATUS, place));
    }

    return new Finding.Plain(Code.APPLY_ANSWER, Cause.UNEXPECTED_STATUS, place);
  }

  /// The cause kind of a refusal code, which has the code's name. A lookup that finds no
  /// transaction has none: reconciliation reads that answer itself, and within a submission the mod
  /// has just answered for the key. Neither do the two refusals of a restore, which no catalog code
  /// takes, so fidelity sampling reads them as answers the route does not give.
  public static Optional<Cause> refusalCause(RefusalCode code) {
    return switch (code) {
      case UNAUTHORIZED -> Optional.of(Cause.UNAUTHORIZED);
      case INVALID_JSON -> Optional.of(Cause.INVALID_JSON);
      case INVALID_MEMBERS -> Optional.of(Cause.INVALID_MEMBERS);
      case TRANSACTION_ACTIVE -> Optional.of(Cause.TRANSACTION_ACTIVE);
      case KEY_USED -> Optional.of(Cause.KEY_USED);
      case BODY_TOO_LARGE -> Optional.of(Cause.BODY_TOO_LARGE);
      case TOO_MANY_CELLS -> Optional.of(Cause.TOO_MANY_CELLS);
      case TOO_MANY_CHUNKS -> Optional.of(Cause.TOO_MANY_CHUNKS);
      case UNKNOWN_DIMENSION -> Optional.of(Cause.UNKNOWN_DIMENSION);
      case REQUEST_EXPIRED -> Optional.of(Cause.REQUEST_EXPIRED);
      case INVALID_CELLS -> Optional.of(Cause.INVALID_CELLS);
      case PROTECTED -> Optional.of(Cause.PROTECTED);
      case SCRATCH_REGION -> Optional.of(Cause.SCRATCH_REGION);
      case CHUNK_UNAVAILABLE -> Optional.of(Cause.CHUNK_UNAVAILABLE);
      case STALE_VERSION -> Optional.of(Cause.STALE_VERSION);
      case FAULT -> Optional.of(Cause.FAULT);
      case NO_SCRATCH_BOX -> Optional.of(Cause.NO_SCRATCH_BOX);
      case OUTSIDE_SCRATCH_BOX -> Optional.of(Cause.OUTSIDE_SCRATCH_BOX);
      case TRANSACTION_UNKNOWN, INVERSE_UNAVAILABLE, NOT_FIDELITY, NOT_AWAITING_CLEANUP ->
          Optional.empty();
    };
  }

  /// The cause kind of the failure of a transaction.
  static Cause failureCause(FailureCode code) {
    return switch (code) {
      case EXPECTATION_FAILED -> Cause.EXPECTATION_FAILED;
      case NO_SAFE_POSITION -> Cause.NO_SAFE_POSITION;
      case CHUNK_UNAVAILABLE -> Cause.CHUNK_UNAVAILABLE;
      case NEIGHBOR_UNAVAILABLE -> Cause.NEIGHBOR_UNAVAILABLE;
      case SUPPORT_REMOVED -> Cause.SUPPORT_REMOVED;
      case DURABILITY_STALLED -> Cause.DURABILITY_STALLED;
      case STOPPED -> Cause.STOPPED;
      case FAULT -> Cause.FAULT;
    };
  }
}
