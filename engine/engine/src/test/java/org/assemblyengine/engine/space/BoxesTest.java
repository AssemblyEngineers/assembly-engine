package org.assemblyengine.engine.space;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins what [Boxes] says of a box: the box around cells, what one holds and what two share.
class BoxesTest {
  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  @Test
  void aroundNoCellsIsNothing() {
    assertEquals(Optional.empty(), Boxes.around(List.of()));
  }

  @Test
  void aroundOneCellIsThatCell() {
    var cell = new Position(4, -5, 6);

    assertEquals(Optional.of(new Box(cell, cell)), Boxes.around(Set.of(cell)));
  }

  @Test
  void aroundCellsTakesTheLeastAndGreatestOfEachAxisSeparately() {
    var cells = List.of(new Position(3, 9, -2), new Position(-1, 4, 7), new Position(2, -6, 0));

    assertEquals(Optional.of(box(-1, -6, -2, 3, 9, 7)), Boxes.around(cells));
  }

  @Test
  void holdsABoxOnlyWhenEveryAxisIsInside() {
    var outer = box(0, 0, 0, 10, 10, 10);

    assertTrue(Boxes.contains(outer, outer));
    assertTrue(Boxes.contains(outer, box(1, 2, 3, 9, 8, 7)));
    assertFalse(Boxes.contains(outer, box(-1, 0, 0, 10, 10, 10)));
    assertFalse(Boxes.contains(outer, box(0, -1, 0, 10, 10, 10)));
    assertFalse(Boxes.contains(outer, box(0, 0, -1, 10, 10, 10)));
    assertFalse(Boxes.contains(outer, box(0, 0, 0, 11, 10, 10)));
    assertFalse(Boxes.contains(outer, box(0, 0, 0, 10, 11, 10)));
    assertFalse(Boxes.contains(outer, box(0, 0, 0, 10, 10, 11)));
  }

  @Test
  void aBoxDoesNotHoldItsOuter() {
    assertFalse(Boxes.contains(box(1, 1, 1, 2, 2, 2), box(0, 0, 0, 3, 3, 3)));
  }

  @Test
  void overlapsWhenTheyShareACellOnEveryAxis() {
    var box = box(0, 0, 0, 5, 5, 5);

    assertTrue(Boxes.overlaps(box, box(5, 5, 5, 9, 9, 9)));
    assertTrue(Boxes.overlaps(box(5, 5, 5, 9, 9, 9), box));
    assertTrue(Boxes.overlaps(box, box(-3, -3, -3, 0, 0, 0)));
    assertTrue(Boxes.overlaps(box, box(1, 1, 1, 2, 2, 2)));
  }

  @Test
  void doesNotOverlapWhenOneAxisIsApart() {
    var box = box(0, 0, 0, 5, 5, 5);

    assertFalse(Boxes.overlaps(box, box(6, 0, 0, 9, 5, 5)));
    assertFalse(Boxes.overlaps(box, box(0, 6, 0, 5, 9, 5)));
    assertFalse(Boxes.overlaps(box, box(0, 0, 6, 5, 5, 9)));
    assertFalse(Boxes.overlaps(box, box(-9, 0, 0, -1, 5, 5)));
    assertFalse(Boxes.overlaps(box, box(0, -9, 0, 5, -1, 5)));
    assertFalse(Boxes.overlaps(box, box(0, 0, -9, 5, 5, -1)));
  }
}
