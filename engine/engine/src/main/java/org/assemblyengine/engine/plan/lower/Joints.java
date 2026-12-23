package org.assemblyengine.engine.plan.lower;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.space.Position;

/// The cells that close a straight segment whose cells meet at an edge or a corner: wherever two
/// cells in a row share no face, the cells of a walk between them that moves along the longer of
/// the segment's two horizontal runs, then along the other, then up.
///
/// The segment is followed from its lower end, so a joint is never above the lower of the two cells
/// it closes. Followed from the higher end, the same walk would lay cells on top of the line. The
/// cells of a segment are the same from either end, since both round the same points.
///
/// @param low the end the segment is followed from
/// @param high the end it is followed to, no lower than the other
record Joints(Position low, Position high) {
  /// The joints of the segment between two cells, which is followed from `from` when both are at
  /// one height.
  static Joints of(Position from, Position to) {
    return to.y() < from.y() ? new Joints(to, from) : new Joints(from, to);
  }

  /// Whether the segment has no joint, which is when it runs along one axis at most: along a second
  /// one it has to move somewhere, and it moves along its longest one at every step.
  boolean none() {
    return Stream.of(low.x() == high.x(), low.y() == high.y(), low.z() == high.z())
            .filter(level -> level)
            .count()
        >= 2;
  }

  /// The joints, in the order the segment is followed.
  List<Position> cells() {
    List<Position> line = CellGeometry.segment(low, high);
    var joints = new ArrayList<Position>();
    for (int i = 0; i + 1 < line.size(); i++) {
      joints.addAll(walk(line.get(i), line.get(i + 1)));
    }
    return joints;
  }

  /// Whether a cell is one of the joints. It is worked out from the cells of the segment next to
  /// the cell, so a segment that runs far outside the bounds costs no more than a short one.
  boolean hold(Position cell) {
    BigInteger last = CellGeometry.steps(low, high);
    // A walk leaves the coordinate the whole segment runs along at that of one of its two cells, so
    // only the walks to and from the segment's cell there can hold the cell.
    BigInteger index = CellGeometry.stepAt(low, high, cell);
    return Stream.of(index.subtract(BigInteger.ONE), index)
        .filter(step -> step.signum() >= 0 && step.compareTo(last) < 0)
        .anyMatch(step ->
            walk(
                    CellGeometry.cellAt(low, high, step),
                    CellGeometry.cellAt(low, high, step.add(BigInteger.ONE)))
                .contains(cell));
  }

  /// The cells between two cells of the segment in a row, neither of them included. Along an axis
  /// they differ by at most one, so each move is a step through a face.
  private List<Position> walk(Position at, Position next) {
    BigInteger runX = CellGeometry.difference(low.x(), high.x()).abs();
    BigInteger runZ = CellGeometry.difference(low.z(), high.z()).abs();
    boolean alongX = runX.compareTo(runZ) >= 0;
    Position first =
        alongX ? new Position(next.x(), at.y(), at.z()) : new Position(at.x(), at.y(), next.z());
    var second = new Position(next.x(), at.y(), next.z());
    return Stream.of(first, second)
        .distinct()
        .filter(cell -> !cell.equals(at) && !cell.equals(next))
        .toList();
  }
}
