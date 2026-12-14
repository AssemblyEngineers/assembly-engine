package org.assemblyengine.sync.protocol;

import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// A cell, `[x, y, z]`, in block coordinates.
///
/// @param x the x coordinate
/// @param y the y coordinate
/// @param z the z coordinate
public record Position(long x, long y, long z) {
  /// The position as the array the wire holds.
  JsonValue toJson() {
    return Out.integers(x, y, z);
  }

  /// Reads a position from the three integers of an array.
  static Position read(Node node) {
    List<Node> axes = node.array(3);

    return new Position(axes.get(0).integer(), axes.get(1).integer(), axes.get(2).integer());
  }

  /// Orders two positions by y, then z, then x, the order of `skipped`.
  static int compareYzx(Position a, Position b) {
    int order = Long.compare(a.y, b.y);
    if (order == 0) {
      order = Long.compare(a.z, b.z);
    }
    return order != 0 ? order : Long.compare(a.x, b.x);
  }
}
