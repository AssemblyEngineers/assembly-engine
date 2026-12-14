package org.assemblyengine.sync.protocol;

import java.util.List;
import org.assemblyengine.canonical.json.JsonValue;

/// A box of cells in one dimension, from `min` to `max` inclusive.
///
/// @param dimension the dimension's resource location
/// @param min the lowest corner
/// @param max the highest corner
public record Box(String dimension, Position min, Position max) implements ScratchBox {
  private static final List<String> MEMBERS = List.of("dimension", "max", "min");

  /// Refuses a dimension that is not a resource location.
  public Box {
    Rules.resourceId(dimension, "/dimension");
  }

  /// Whether `min` exceeds `max` on an axis. A body may give such a box, which the mod refuses, so
  /// no box the mod holds is inverted.
  public boolean inverted() {
    return min.x() > max.x() || min.y() > max.y() || min.z() > max.z();
  }

  /// Whether a cell of a dimension lies in the box, the corners included.
  public boolean contains(String cellDimension, Position at) {
    return dimension.equals(cellDimension)
        && between(min.x(), at.x(), max.x())
        && between(min.y(), at.y(), max.y())
        && between(min.z(), at.z(), max.z());
  }

  private static boolean between(long least, long value, long most) {
    return value >= least && value <= most;
  }

  /// The box as the object the wire holds.
  JsonValue toJson() {
    return Out.members()
        .put("dimension", Out.string(dimension))
        .put("min", min.toJson())
        .put("max", max.toJson())
        .build();
  }

  /// Reads a box from its object.
  static Box read(Node node) {
    node.object(MEMBERS, List.of());

    String dimension = node.member("dimension").string();
    Position min = Position.read(node.member("min"));
    Position max = Position.read(node.member("max"));

    return node.build(() -> new Box(dimension, min, max));
  }
}
