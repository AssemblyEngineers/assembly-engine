package org.assemblyengine.sync.core;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;

/// Builds the refusal answers of the routes. A refusal's message holds no coordinate and its places
/// are the first 64 the request names.
final class Refusals {
  private static final int MAX_PLACES = 64;

  private Refusals() {}

  /// An answer with the code's status and a refusal body that names no place.
  static Reply of(RefusalCode code, String message) {
    return of(code, message, List.of());
  }

  /// An answer with the code's status and a refusal body that lists the first 64 places and counts
  /// the rest.
  static Reply of(RefusalCode code, String message, List<Place> places) {
    List<Place> listed = places.subList(0, Math.min(places.size(), MAX_PLACES));
    var refusal = new Refusal(code, message, listed, places.size() - listed.size());
    return new Reply(code.status(), new String(refusal.toBytes(), StandardCharsets.UTF_8));
  }

  /// The `unauthorized` answer, for a request that does not carry the configured key.
  static Reply unauthorized() {
    return of(RefusalCode.UNAUTHORIZED, "The request does not carry the configured key.");
  }

  /// The `fault` answer, whose message names the broken invariant.
  static Reply fault(String invariant) {
    return of(RefusalCode.FAULT, faultMessage(invariant));
  }

  /// The message of a fault, which names the broken invariant.
  static String faultMessage(String invariant) {
    return "An invariant of the mod broke: " + invariant;
  }
}
