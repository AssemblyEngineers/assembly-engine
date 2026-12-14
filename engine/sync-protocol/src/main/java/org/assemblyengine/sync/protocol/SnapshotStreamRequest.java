package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// The body of `POST /v1/snapshot/stream`: boxes of chunks to read in one dimension, answered by
/// one snapshot for each, in the order they are listed.
///
/// @param dimension the dimension's resource location
/// @param boxes the boxes to read, at least one; they may overlap, repeat or touch, and each has
///   the ranges of the parameters of a snapshot request
public record SnapshotStreamRequest(String dimension, List<Snapshot.Area> boxes) {
  private static final List<String> MEMBERS = List.of("boxes", "dimension");

  /// Refuses a dimension that is not a resource location and a list with no box.
  public SnapshotStreamRequest {
    Rules.resourceId(dimension, "/dimension");
    boxes = List.copyOf(boxes);
    Rules.sizeBetween(boxes, 1, Integer.MAX_VALUE, "/boxes");
  }

  /// The request as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("dimension", Out.string(dimension))
        .put("boxes", Out.array(boxes, Snapshot.Area::toJson))
        .build();
  }

  /// The request as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Reads the bytes of a request body, which must be canonical JSON.
  public static Parsed<SnapshotStreamRequest> read(byte[] body) {
    return Node.parse(body, SnapshotStreamRequest::read);
  }

  /// Reads a request from its object.
  private static SnapshotStreamRequest read(Node node) {
    node.object(MEMBERS, List.of());

    String dimension = node.member("dimension").string();
    var boxes = new ArrayList<Snapshot.Area>();
    for (Node box : node.member("boxes").array()) {
      boxes.add(Snapshot.Area.read(box));
    }

    return node.build(() -> new SnapshotStreamRequest(dimension, boxes));
  }
}
