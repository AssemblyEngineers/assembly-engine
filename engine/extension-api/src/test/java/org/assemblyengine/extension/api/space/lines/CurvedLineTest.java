package org.assemblyengine.extension.api.space.lines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks the cells a curved path hands on, and holds back for its folds, against the whole line
/// listed and then undone by a plain reading of the rule, which shares nothing with the code that
/// streams them.
class CurvedLineTest {
  private static Path path(long[] coordinates, long... radii) {
    var corners = new ArrayList<Position>();
    for (int i = 0; i < coordinates.length; i += 2) {
      corners.add(new Position(coordinates[i], 64, coordinates[i + 1]));
    }

    return new Path(corners, java.util.Arrays.stream(radii).boxed().toList());
  }

  /// The cells taken in order, except that a cell at the place of the cell before the last one kept
  /// is not taken and the last one kept is dropped.
  private static List<LineCell> undone(List<LineCell> line) {
    var kept = new ArrayList<LineCell>();
    for (LineCell cell : line) {
      int size = kept.size();
      if (size >= 2 && kept.get(size - 2).cell().at().equals(cell.cell().at())) {
        kept.removeLast();
      } else {
        kept.add(cell);
      }
    }

    return kept;
  }

  private static List<Path.Cell> cellsOf(List<LineCell> cells) {
    return cells.stream().map(LineCell::cell).toList();
  }

  /// Checks that a path is refused at an offset, or that both of its readings give the cells of the
  /// whole line undone.
  private static boolean checked(Path path, long across) {
    if (!path.fitsAt(across)) {
      assertThrows(
          IllegalArgumentException.class, () -> path.cells(across), path + " across " + across);
      return false;
    }

    List<LineCell> undone = undone(CurvedLine.listed(path.corners(), path.radii(), across));
    List<Path.Cell> expected = cellsOf(undone);
    var visited = new ArrayList<Path.Cell>();
    assertTrue(path.visit(across, visited::add));
    var read = new ArrayList<LineCell>();
    CurvedLine.cursor(path.corners(), path.radii(), across).forEachRemaining(read::add);

    assertEquals(expected, visited, path + " across " + across);
    assertEquals(expected, path.cells(across), path + " across " + across);
    assertEquals(undone, read, path + " across " + across);
    return true;
  }

  // Paths of sharp corners with one small arc, each at an offset where a fold that continues over
  // a walk that starts none needs cells a line holding too few would already have handed on.
  @Test
  void aFoldThatRunsOnOverAWalkThatStartsNoneStillFindsTheCellsItUndoes() {
    var first =
        path(
            new long[] {3, 1, 0, 3, 0, -1, -2, 1, 0, 2, -1, -1, 2, 1, 3, 4, -3, 3},
            0,
            0,
            1,
            0,
            0,
            0,
            0,
            0,
            0);
    var second =
        path(
            new long[] {-5, -1, 0, 4, 1, 2, 4, -3, -4, 3, -1, -2, -4, -5, 5, -2},
            0,
            0,
            0,
            0,
            0,
            0,
            1,
            0);
    var third =
        path(
            new long[] {1, -4, -4, 2, -1, 2, 3, -1, 0, -1, -2, -4, 4, 1, 0, -1, -3, 4},
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            1,
            0);

    assertTrue(checked(first, 1));
    assertTrue(checked(second, 1));
    assertTrue(checked(third, -1));
  }

  @Test
  void theCellsHandedOnAreThoseOfTheWholeLineUndoneForRandomPathsOfSharpCorners() {
    var random = new Random(3);
    int laid = 0;

    for (int run = 0; run < 60_000; run++) {
      int range = 3 + random.nextInt(4);
      int count = 3 + random.nextInt(7);
      long[] coordinates = new long[2 * count];
      long[] radii = new long[count];
      for (int i = 0; i < coordinates.length; i++) {
        coordinates[i] = random.nextInt(2 * range + 1) - (long) range;
      }

      radii[1 + random.nextInt(count - 2)] = 1L + random.nextInt(3);

      Path path;
      try {
        path = path(coordinates, radii);
      } catch (IllegalArgumentException unfit) {
        continue;
      }

      for (long across = -6; across <= 6; across++) {
        laid += checked(path, across) ? 1 : 0;
      }
    }

    assertTrue(laid > 100_000, "lines were laid: " + laid);
  }
}
