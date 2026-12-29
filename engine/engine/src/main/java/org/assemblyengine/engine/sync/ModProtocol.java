package org.assemblyengine.engine.sync;

import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Route;

/// Reads the protocol of a mod before a client asks it for anything else. An older mod answers `GET
/// /v1/info` with a valid info of its own version, so the version is read first and on its own:
/// reading the whole info against this engine's version would call an old mod's info invalid, which
/// does not tell its owner to update the mod. The mod's own version is not read, only its protocol.
public final class ModProtocol {
  private static final Pattern VERSION =
      Pattern.compile("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)");

  private ModProtocol() {}

  /// Asks the server for its info and judges its protocol, or gives nothing when the fetch may go
  /// on. An answer that is not a 200 is mapped as the fetch maps the same answer to its other
  /// requests, and a protocol that is no version, or an info that does not match the one this
  /// engine reads, is an answer the engine does not accept.
  public static Optional<Finding> check(Servers.Server server) throws EngineIoException {
    return switch (info(server)) {
      case Outcome.Done<Info> _ -> Optional.empty();
      case Outcome.Refused<Info> refused -> Optional.of(refused.findings().getFirst());
    };
  }

  /// Asks the server for its info as [#check] does, and gives the info it parsed when the fetch may
  /// go on, or the one finding that refuses it. A body that is not canonical JSON has no protocol
  /// to read, so it is not accepted whatever protocol it would have held.
  static Outcome<Info> info(Servers.Server server) throws EngineIoException {
    SyncAnswer answer = SyncClient.info(server);
    if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
      return refusal(SyncRefusals.of(answer, Route.INFO));
    }

    return readInfo(answer.body(), Place.NONE);
  }

  /// Classifies the protocol before checking the full schema. Reconciliation places a refusal at
  /// the receipt whose transaction it was about to look up.
  public static Outcome<Info> readInfo(byte[] body, Place place) {
    Optional<String> protocol = protocol(body);
    if (protocol.isEmpty() || !VERSION.matcher(protocol.get()).matches()) {
      return refusal(notAccepted(place));
    }

    int order = compare(protocol.get(), Info.PROTOCOL_WITHOUT_PREDICTED);
    if (!Info.takes(protocol.get())) {
      Cause cause = order < 0 ? Cause.TOO_OLD : Cause.TOO_NEW;
      return refusal(new Finding.Plain(Code.SYNC_PROTOCOL, cause, place));
    }

    return Info.read(body) instanceof Parsed.Accepted<Info> accepted
        ? new Outcome.Done<>(accepted.value())
        : refusal(notAccepted(place));
  }

  private static <T> Outcome<T> refusal(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }

  private static Finding notAccepted(Place place) {
    return new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, place);
  }

  /// The `protocol` member of an info, read before any other member, or nothing when the body is
  /// not canonical JSON, not an object, or has no text there.
  private static Optional<String> protocol(byte[] body) {
    if (!(CanonicalJson.read(body) instanceof ReadResult.Accepted accepted)) {
      return Optional.empty();
    }

    if (!(accepted.value() instanceof JsonObject object)) {
      return Optional.empty();
    }

    return object.members().get("protocol") instanceof JsonString text
        ? Optional.of(text.value())
        : Optional.empty();
  }

  /// Compares two versions as numbers, the first against the first and so on, so `0.10.0` is later
  /// than `0.2.0`.
  private static int compare(String version, String other) {
    Matcher left = VERSION.matcher(version);
    Matcher right = VERSION.matcher(other);
    if (!left.matches() || !right.matches()) {
      throw new IllegalArgumentException("a protocol version is three whole numbers");
    }

    for (int part = 1; part <= 3; part++) {
      int order = new BigInteger(left.group(part)).compareTo(new BigInteger(right.group(part)));
      if (order != 0) {
        return order;
      }
    }
    return 0;
  }
}
