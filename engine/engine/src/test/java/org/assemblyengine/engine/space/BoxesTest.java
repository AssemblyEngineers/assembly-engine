package org.assemblyengine.engine.space;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins what [Boxes] says of a box: the box around cells, what one holds, what two share and the
/// cells inside one.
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

  @Test
  void theCellsOfABoxAreByYThenZThenX() {
    assertEquals(
        List.of(
            new Position(1, 2, 3),
            new Position(2, 2, 3),
            new Position(1, 2, 4),
            new Position(2, 2, 4),
            new Position(1, 3, 3),
            new Position(2, 3, 3),
            new Position(1, 3, 4),
            new Position(2, 3, 4)),
        Boxes.cells(box(1, 2, 3, 2, 3, 4)).toList());
  }

  @Test
  void theCellsOfAnAreaInSomeBoxesAreThoseEachCellWouldSayOneAtATime() {
    var random = new Random(1);
    for (int round = 0; round < 500; round++) {
      Box area = random(random);
      List<Box> boxes = Stream.generate(() -> random(random)).limit(random.nextInt(4)).toList();
      List<Position> in =
          Boxes.cells(area)
              .filter(at -> boxes.stream().anyMatch(b -> Boxes.contains(b, new Box(at, at))))
              .toList();

      List<Position> given = Boxes.cells(area, boxes).toList();

      assertEquals(in.size(), given.size(), area + " " + boxes);
      assertEquals(Set.copyOf(in), Set.copyOf(given), area + " " + boxes);
    }
  }

  // A small box near the origin.
  private static Box random(Random random) {
    long x = random.nextInt(7) - 3L;
    long y = random.nextInt(7) - 3L;
    long z = random.nextInt(7) - 3L;

    return box(x, y, z, x + random.nextInt(5), y + random.nextInt(5), z + random.nextInt(5));
  }

  @Test
  void theCellsOfAnAreaAtTheEndsOfTheCoordinatesAreFound() {
    var everywhere =
        box(
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MAX_VALUE,
            Long.MAX_VALUE,
            Long.MAX_VALUE);
    var lowest =
        box(
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MIN_VALUE);
    var highest = new Position(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);

    assertEquals(
        List.of(lowest.min(), highest),
        Boxes.cells(everywhere, List.of(new Box(highest, highest), lowest)).toList());
  }
}
