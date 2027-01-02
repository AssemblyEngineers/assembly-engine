package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;

/// A disjoint union without expanding a protection into cells. The order of the input shares and
/// their protections determines which box keeps an intersection intact.
final class ProtectionBoxes {
  private static final Comparator<org.assemblyengine.sync.protocol.Box> ORDER =
      Comparator.comparing(
              (org.assemblyengine.sync.protocol.Box box) -> Coordinates.fromSync(box.min()),
              Coordinates.BOTTOM_UP)
          .thenComparing(org.assemblyengine.sync.protocol.Box::dimension, CodePointOrder.INSTANCE);

  private final Map<String, List<Box>> dimensions = new TreeMap<>(CodePointOrder.INSTANCE);

  void add(org.assemblyengine.sync.protocol.Box box) {
    add(box.dimension(), new Box(Coordinates.fromSync(box.min()), Coordinates.fromSync(box.max())));
  }

  /// Use the old server box's own dimension when reporting a removed share.
  void addUncovered(org.assemblyengine.sync.protocol.Box box, ProtectionBoxes remaining) {
    addUncovered(
        box.dimension(),
        new Box(Coordinates.fromSync(box.min()), Coordinates.fromSync(box.max())),
        remaining);
  }

  void add(String dimension, Box box) {
    var covered = dimensions.computeIfAbsent(dimension, _ -> new ArrayList<>());
    covered.addAll(uncovered(box, covered));
  }

  /// Return the exact cells of a removed share that no remaining share protects.
  void addUncovered(String dimension, Box box, ProtectionBoxes remaining) {
    for (Box piece : uncovered(box, remaining.dimensions.getOrDefault(dimension, List.of()))) {
      add(dimension, piece);
    }
  }

  /// Order disjoint pieces by minimum corner, using dimension only to break ties.
  List<org.assemblyengine.sync.protocol.Box> ordered() {
    var result = new ArrayList<org.assemblyengine.sync.protocol.Box>();
    dimensions.forEach((dimension, boxes) -> {
      for (Box box : boxes) {
        result.add(
            new org.assemblyengine.sync.protocol.Box(
                dimension, Coordinates.toSync(box.min()), Coordinates.toSync(box.max())));
      }
    });
    result.sort(ORDER);
    return List.copyOf(result);
  }

  /// Each subtraction leaves only pieces outside all the boxes visited so far.
  private static List<Box> uncovered(Box box, List<Box> covered) {
    List<Box> pieces = List.of(box);
    for (Box existing : covered) {
      if (pieces.isEmpty()) break;
      var next = new ArrayList<Box>();
      for (Box piece : pieces) {
        if (Boxes.overlaps(piece, existing)) {
          subtract(piece, existing, next);
        } else {
          next.add(piece);
        }
      }
      pieces = next;
    }
    return pieces;
  }

  /// Clip the middle on one axis at a time. A strict comparison ensures that moving one cell past a
  /// cut remains representable even at the ends of the long range.
  private static void subtract(Box piece, Box existing, List<Box> result) {
    Position min = piece.min();
    Position max = piece.max();
    Position low = existing.min();
    Position high = existing.max();
    if (min.x() < low.x()) {
      result.add(new Box(min, new Position(low.x() - 1, max.y(), max.z())));
      min = new Position(low.x(), min.y(), min.z());
    }
    if (high.x() < max.x()) {
      result.add(new Box(new Position(high.x() + 1, min.y(), min.z()), max));
      max = new Position(high.x(), max.y(), max.z());
    }
    if (min.y() < low.y()) {
      result.add(new Box(min, new Position(max.x(), low.y() - 1, max.z())));
      min = new Position(min.x(), low.y(), min.z());
    }
    if (high.y() < max.y()) {
      result.add(new Box(new Position(min.x(), high.y() + 1, min.z()), max));
      max = new Position(max.x(), high.y(), max.z());
    }
    if (min.z() < low.z()) {
      result.add(new Box(min, new Position(max.x(), max.y(), low.z() - 1)));
    }
    if (high.z() < max.z()) {
      result.add(new Box(new Position(min.x(), min.y(), high.z() + 1), max));
    }
  }
}
