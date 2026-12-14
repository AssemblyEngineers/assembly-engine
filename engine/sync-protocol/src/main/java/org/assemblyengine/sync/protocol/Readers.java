package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Readers of the wire models that are sealed interfaces. They live here because a method of a
/// public interface is public, and a reader takes a [Node], which is not.
final class Readers {
  private static final List<String> CONTENT_REQUIRED = List.of("block", "properties");
  private static final List<String> CONTENT_OPTIONAL = List.of("payload");
  private static final List<String> PLACE_KINDS = List.of("cell", "chunk", "member", "parameter");
  private static final List<String> END_REQUIRED = List.of("frames", "outcome");
  private static final List<String> END_OPTIONAL = List.of("failure");
  private static final List<String> FAILURE_REQUIRED =
      List.of("code", "message", "places", "unlisted");

  private Readers() {}

  /// Reads a content from its object, with a payload when it has one.
  static Content content(Node node) {
    node.object(CONTENT_REQUIRED, CONTENT_OPTIONAL);

    String block = node.member("block").string();
    Map<String, String> properties = new LinkedHashMap<>();
    for (Map.Entry<String, Node> property : node.member("properties").entries().entrySet()) {
      properties.put(property.getKey(), property.getValue().string());
    }

    if (!node.has("payload")) {
      return node.build(() -> new Content.Plain(block, properties));
    }

    String payload = node.member("payload").string();
    return node.build(() -> new Content.WithPayload(block, properties, payload));
  }

  /// Reads a place from its object, which names exactly one kind of place.
  static Place place(Node node) {
    node.object(List.of(), PLACE_KINDS);
    if (node.entries().size() != 1) {
      throw node.violation("must name exactly one of a cell, a chunk, a member and a parameter");
    }

    if (node.has("cell")) {
      return new Place.AtCell(Position.read(node.member("cell")));
    }
    if (node.has("chunk")) {
      return new Place.InChunk(ChunkPos.read(node.member("chunk")));
    }
    if (node.has("member")) {
      return new Place.Member(node.member("member").string());
    }
    String parameter = node.member("parameter").string();
    return node.build(() -> new Place.Parameter(parameter));
  }

  /// Reads the places of a refusal or a failure, in order.
  static List<Place> places(Node node) {
    var places = new ArrayList<Place>();
    for (Node element : node.array()) {
      places.add(place(element));
    }
    return places;
  }

  /// Reads an end frame from its object: complete, or failed with its failure.
  static StreamEnd streamEnd(Node frame) {
    frame.object(List.of("end"), List.of());
    Node node = frame.member("end");
    node.object(END_REQUIRED, END_OPTIONAL);

    long frames = node.member("frames").integer();
    String outcome = node.member("outcome").string();
    boolean failed = outcome.equals("failed");
    if (!failed && !outcome.equals("complete")) {
      throw node.member("outcome").violation("must be one of the values the schema lists");
    }
    if (failed != node.has("failure")) {
      throw node.violation("must hold a failure exactly when the outcome is failed");
    }

    if (!failed) {
      return frame.build(() -> new StreamEnd.Complete(frames));
    }

    StreamEnd.Failure failure = streamFailure(node.member("failure"));
    return frame.build(() -> new StreamEnd.Failed(frames, failure));
  }

  /// Reads the failure of an end frame from its object.
  private static StreamEnd.Failure streamFailure(Node node) {
    node.object(FAILURE_REQUIRED, List.of());

    StreamEnd.Code code = node.member("code").choice(StreamEnd.Code.values());
    String message = node.member("message").string();
    List<Place> places = places(node.member("places"));
    long unlisted = node.member("unlisted").integer();

    return node.build(() -> new StreamEnd.Failure(code, message, places, unlisted));
  }
}
