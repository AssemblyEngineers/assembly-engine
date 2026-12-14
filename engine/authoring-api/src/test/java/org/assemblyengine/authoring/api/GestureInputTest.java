package org.assemblyengine.authoring.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins ordered cell data and the boundary between callers' lists and session input.
class GestureInputTest {
  @Test
  void sequenceKeepsDuplicateAndNegativeCoordinatesInAnImmutableCopy() {
    var first = new Position(0, -1, 9);
    var second = new Position(Long.MAX_VALUE, -2, Long.MIN_VALUE);
    var points = new ArrayList<>(List.of(first, second, first));

    var input = new SequenceInput(points);
    points.clear();

    assertEquals(List.of(first, second, first), input.points());
    assertThrows(UnsupportedOperationException.class, () -> input.points().add(second));
  }

  @Test
  void neitherPlacementShapeAcceptsAbsentPoints() {
    var corner = new Position(0, 0, 0);
    int pointCount = 2;
    var pointsWithNull = Arrays.asList(Arrays.copyOf(new Position[] {corner}, pointCount));

    assertThrows(NullPointerException.class, () -> new BoxInput(null, corner));
    assertThrows(NullPointerException.class, () -> new BoxInput(corner, null));
    assertThrows(NullPointerException.class, () -> new SequenceInput(null));
    assertThrows(NullPointerException.class, () -> new SequenceInput(pointsWithNull));
  }
}
