package org.assemblyengine.sync.protocol;

import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// Why an accepted transaction failed, with its places as a refusal gives them.
///
/// @param code the cause kind
/// @param message a sentence for a person, not empty, holding no coordinate
/// @param places the first 64 places the failure names
/// @param unlisted the count of places beyond those listed
public record Failure(FailureCode code, String message, List<Place> places, long unlisted) {
  private static final List<String> MEMBERS = List.of("code", "message", "places", "unlisted");

  /// Refuses an empty message, more than 64 places or an `unlisted` that is negative or non-zero
  /// before 64 places are listed.
  public Failure {
    places = List.copyOf(places);
    Rules.report(message, places, unlisted);
  }

  /// The failure as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("code", Out.wire(code))
        .put("message", Out.string(message))
        .put("places", Out.array(places, Writers::place))
        .put("unlisted", Out.integer(unlisted))
        .build();
  }

  /// Reads a failure from its object.
  static Failure read(Node node) {
    node.object(MEMBERS, List.of());

    FailureCode code = node.member("code").choice(FailureCode.values());
    String message = node.member("message").string();
    List<Place> places = Readers.places(node.member("places"));
    long unlisted = node.member("unlisted").integer();

    return node.build(() -> new Failure(code, message, places, unlisted));
  }
}
