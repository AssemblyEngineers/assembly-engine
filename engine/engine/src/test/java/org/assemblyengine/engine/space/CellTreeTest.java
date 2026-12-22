package org.assemblyengine.engine.space;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Compares the tree with a plain list of the same cells, for boxes that miss, touch and cover
/// them, at negative coordinates and at the ends of what a `long` holds.
class CellTreeTest {
  private static final long LOW = Long.MIN_VALUE;
  private static final long HIGH = Long.MAX_VALUE;

  /// Cells enough to be halved several times, in an order that is not that of any axis: a slab
  /// about the origin and a few at the ends of the coordinates.
  private static final List<Position> CELLS = cells();

  private static List<Position> cells() {
    var cells = new ArrayList<Position>();
    LongStream.range(0, 120)
        .map(i -> i * 37 % 120)
        .forEach(i -> cells.add(new Position(i % 12 - 6, i / 60 - 1, i / 12 - 5)));
    for (long end : new long[] {LOW, HIGH}) {
      cells.add(new Position(end, 0, 0));
      cells.add(new Position(0, end, 0));
      cells.add(new Position(0, 0, end));
      cells.add(new Position(end, end, end));
    }

    return List.copyOf(cells);
  }

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  private static final List<Box> BOXES =
      List.of(
          // Misses.
          box(100, 0, 0, 200, 0, 0),
          box(6, -1, -5, 6, 0, 4),
          box(LOW, LOW, LOW, LOW + 1, LOW + 1, LOW + 1),
          // Touches one cell, an edge and a face.
          box(-6, -1, -5, -6, -1, -5),
          box(5, 0, 4, 50, 9, 40),
          box(-50, -1, -50, -6, -1, 50),
          box(HIGH, HIGH, HIGH, HIGH, HIGH, HIGH),
          box(LOW, 0, 0, LOW, 0, 0),
          // Covers part and all.
          box(-3, -1, -2, 2, 0, 1),
          box(LOW, LOW, LOW, -1, HIGH, HIGH),
          box(0, 0, 0, HIGH, HIGH, HIGH),
          box(-6, -1, -5, 5, 0, 4),
          box(LOW, LOW, LOW, HIGH, HIGH, HIGH));

  private static boolean holds(Box box, Position at) {
    return Boxes.contains(box, new Box(at, at));
  }

  @Test
  void findsTheCellsABoxHoldsAsAListDoes() {
    var tree = new CellTree(CELLS);

    for (Box box : BOXES) {
      boolean any = CELLS.stream().anyMatch(at -> holds(box, at));
      assertEquals(any, tree.any(box), box.toString());

      tree.take(box);
      List<Position> held = CELLS.stream().filter(at -> holds(box, at)).toList();
      assertTaken(tree, held, box.toString());
      tree.release();
      assertTaken(tree, List.of(), "after release");
    }
  }

  @Test
  void keepsWhatEveryBoxTakenHolds() {
    var tree = new CellTree(CELLS);
    var taken = new ArrayList<Box>();

    // Each box is taken on top of those before it, so a node taken whole is met again.
    for (Box box : BOXES) {
      tree.take(box);
      taken.add(box);
      List<Position> held =
          CELLS.stream().filter(at -> taken.stream().anyMatch(each -> holds(each, at))).toList();
      assertTaken(tree, held, box.toString());
    }

    tree.release();
    assertTaken(tree, List.of(), "after release");
  }

  private static void assertTaken(CellTree tree, List<Position> held, String what) {
    assertEquals(held.size(), tree.taken(), what);
    assertEquals(held, tree.firstTaken(CELLS.size()), what);
    assertEquals(held.stream().limit(3).toList(), tree.firstTaken(3), what);
    assertEquals(CELLS.stream().filter(at -> !held.contains(at)).toList(), tree.left(), what);
  }
}
