package org.assemblyengine.extension.api.space.lines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Checks the cells a curved path hands on, and holds back for its folds, against the whole line
/// listed and then undone by a plain reading of the rule, which shares nothing with the code that
/// streams them.
class CurvedLineTest {
  private static final int BATCH_COUNT = 10;
  private static final int RUNS_PER_BATCH = 6_000;

  /// A generated path before validation, so rejected paths also count toward their batch size.
  private record PathInput(List<Position> corners, List<Long> radii) {}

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
    Supplier<String> location = () -> path + " across " + across;
    if (!path.fitsAt(across)) {
      assertThrows(IllegalArgumentException.class, () -> path.cells(across), location);
      return false;
    }

    List<LineCell> undone = undone(CurvedLine.listed(path.corners(), path.radii(), across));
    List<Path.Cell> expected = cellsOf(undone);
    var visited = new ArrayList<Path.Cell>();
    assertTrue(path.visit(across, visited::add), location);
    var read = new ArrayList<LineCell>();
    CurvedLine.cursor(path.corners(), path.radii(), across).forEachRemaining(read::add);

    assertEquals(expected, visited, location);
    assertEquals(expected, path.cells(across), location);
    assertEquals(undone, read, location);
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

  @ParameterizedTest(name = "{argumentSetName}")
  @MethodSource("randomPathBatches")
  void theCellsHandedOnAreThoseOfTheWholeLineUndoneForRandomPathsOfSharpCorners(
      List<PathInput> inputs) {
    int laid = 0;
    for (PathInput input : inputs) {
      Path candidate;
      try {
        candidate = new Path(input.corners(), input.radii());
      } catch (IllegalArgumentException unfit) {
        continue;
      }

      for (long across = -6; across <= 6; across++) {
        laid += checked(candidate, across) ? 1 : 0;
      }
    }

    // Count lines that reached the cell comparisons. Ten batches must together exceed 100,000.
    assertTrue(laid > 10_000, "lines were laid: " + laid);
  }

  private static List<Arguments> randomPathBatches() {
    // Draw from one seeded sequence in corpus order, independently of JUnit's execution order.
    var random = new Random(3);
    var batches = new ArrayList<Arguments>(BATCH_COUNT);
    for (int batch = 0; batch < BATCH_COUNT; batch++) {
      var inputs = new ArrayList<PathInput>(RUNS_PER_BATCH);
      for (int run = 0; run < RUNS_PER_BATCH; run++) {
        inputs.add(randomPath(random));
      }
      int start = batch * RUNS_PER_BATCH + 1;
      int end = start + RUNS_PER_BATCH - 1;
      batches.add(argumentSet("Runs " + start + " to " + end, List.copyOf(inputs)));
    }
    return batches;
  }

  private static PathInput randomPath(Random random) {
    int range = 3 + random.nextInt(4);
    int count = 3 + random.nextInt(7);
    var corners = new ArrayList<Position>(count);
    for (int i = 0; i < count; i++) {
      long x = random.nextInt(2 * range + 1) - (long) range;
      long z = random.nextInt(2 * range + 1) - (long) range;
      corners.add(new Position(x, 64, z));
    }

    var radii = new ArrayList<>(Collections.nCopies(count, 0L));
    radii.set(1 + random.nextInt(count - 2), 1L + random.nextInt(3));
    return new PathInput(List.copyOf(corners), List.copyOf(radii));
  }
}
