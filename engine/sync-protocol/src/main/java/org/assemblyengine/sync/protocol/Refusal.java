package org.assemblyengine.sync.protocol;

import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// The body of every answer other than a 2xx.
///
/// A refusal's message holds no coordinate; that is a rule for whoever writes the message, since no
/// check can tell a coordinate from another number.
///
/// @param code the cause kind
/// @param message a sentence for a person, not empty
/// @param places the first 64 places the refusal names, in the order the request names them
/// @param unlisted the count of places beyond those listed
public record Refusal(RefusalCode code, String message, List<Place> places, long unlisted) {
  private static final List<String> MEMBERS = List.of("code", "message", "places", "unlisted");

  /// Refuses an empty message, more than 64 places or an `unlisted` that is negative or non-zero
  /// before 64 places are listed.
  public Refusal {
    places = List.copyOf(places);
    Rules.report(message, places, unlisted);
  }

  /// The refusal as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("code", Out.wire(code))
        .put("message", Out.string(message))
        .put("places", Out.array(places, Writers::place))
        .put("unlisted", Out.integer(unlisted))
        .build();
  }

  /// The refusal as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Reads the bytes of a refusal a route answered with, which are canonical JSON.
  public static Parsed<Refusal> read(byte[] body, Route route) {
    return Node.parse(body, node -> read(node, route));
  }

  /// Reads the value of a refusal a route answered with, refusing a code the route does not answer
  /// with.
  static Parsed<Refusal> fromJson(JsonValue body, Route route) {
    return Node.parse(body, node -> read(node, route));
  }

  /// Reads a refusal from its object, and its code against the route's.
  private static Refusal read(Node node, Route route) {
    node.object(MEMBERS, List.of());

    RefusalCode code = node.member("code").choice(RefusalCode.values());
    String message = node.member("message").string();
    List<Place> places = Readers.places(node.member("places"));
    long unlisted = node.member("unlisted").integer();

    Refusal refusal = node.build(() -> new Refusal(code, message, places, unlisted));
    if (!route.allows(code)) {
      throw node.member("code").violation("must be a code this route answers with");
    }
    return refusal;
  }
}
