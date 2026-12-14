package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;

/// Pins the records of a path that rounds its corners, and the cells it lays.
class CurvedPathTest {
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Part PART = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
  private static final Set<Side> HORIZONTAL = Set.of(Side.NORTH, Side.EAST, Side.SOUTH, Side.WEST);

  private static Position at(long x, long z) {
    return new Position(x, 64, z);
  }

  private static List<Position> corners(long... coordinates) {
    var corners = new ArrayList<Position>();
    for (int i = 0; i < coordinates.length; i += 2) {
      corners.add(at(coordinates[i], coordinates[i + 1]));
    }

    return corners;
  }

  @Test
  void aPathRefusesANullListOrOneHoldingNullAndHoldsCopies() {
    List<Position> twoCorners = corners(0, 0, 5, 0);
    List<Position> withNull = Arrays.asList(at(0, 0), null);
    List<Long> withNullRadius = Arrays.asList(0L, null);

    assertThrows(NullPointerException.class, () -> new Path(null, List.of(0L, 0L)));
    assertThrows(NullPointerException.class, () -> new Path(twoCorners, null));
    assertThrows(NullPointerException.class, () -> new Path(withNull, List.of(0L, 0L)));
    assertThrows(NullPointerException.class, () -> new Path(twoCorners, withNullRadius));
    assertThrows(NullPointerException.class, () -> new Path.Cell(null, Side.EAST));
    assertThrows(NullPointerException.class, () -> new Path.Cell(at(0, 0), null));

    var radii = new ArrayList<>(List.of(0L, 0L));
    var held = new Path(twoCorners, radii);
    radii.set(0, 4L);
    assertEquals(List.of(0L, 0L), held.radii());
  }

  @Test
  void aPathAndASweepRefuseTheShapesOfCornersAndRadiiTheContractNames() {
    var anchors = List.<Anchor>of(new Anchor.At(at(0, 0)), new Anchor.At(at(5, 0)));
    var profile = List.of(new Section(0, 0, PART));

    for (List<Long> radii :
        List.of(
            List.of(0L), List.of(0L, 0L, 0L), List.of(0L, -1L), List.of(1L, 0L), List.of(0L, 1L))) {
      assertThrows(IllegalArgumentException.class, () -> new Path(corners(0, 0, 5, 0), radii));
      assertThrows(
          IllegalArgumentException.class, () -> new Form.Sweep(anchors, radii, profile, List.of()));
    }

    assertThrows(IllegalArgumentException.class, () -> new Path(corners(0, 0), List.of(0L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Path(corners(0, 0, 8, 0, 8, 8), List.of(0L, -1L, 0L)));
  }

  @Test
  void aSweepMadeWithoutRadiiHasARadiusOf0ForEachAnchor() {
    var anchors =
        List.<Anchor>of(new Anchor.At(at(0, 0)), new Anchor.At(at(5, 0)), new Anchor.At(at(5, 5)));
    var profile = List.of(new Section(0, 0, PART));

    assertEquals(List.of(0L, 0L, 0L), new Form.Sweep(anchors, profile).radii());
    assertEquals(List.of(0L, 0L, 0L), new Form.Sweep(anchors, profile, List.of()).radii());
    assertEquals(
        List.of(0L, 2L, 0L),
        new Form.Sweep(anchors, List.of(0L, 2L, 0L), profile, List.of()).radii());
  }

  @Test
  void aCurvedPathThatCannotBeLaidIsRefusedByTheRecordAndAnAcrossThatCannotBeLaidByCells() {
    // Corners at two heights, a corner given twice, a turn straight back, a radius that needs more
    // than a leg, a coordinate or a radius past the bound.
    assertThrows(
        IllegalArgumentException.class,
        () -> new Path(List.of(at(0, 0), new Position(8, 65, 0), at(8, 8)), List.of(0L, 2L, 0L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Path(corners(0, 0, 0, 0, 8, 0), List.of(0L, 2L, 0L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Path(corners(0, 0, 8, 0, 0, 0, 0, 5), List.of(0L, 3L, 0L, 0L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Path(corners(0, 0, 8, 0, 8, 8), List.of(0L, 9L, 0L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Path(corners(0, 0, 33554433, 0, 33554433, 8), List.of(0L, 1L, 0L)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Path(corners(0, 0, 8, 0, 8, 8), List.of(0L, 33554433L, 0L)));

    // A path that is straight has none of these limits.
    assertEquals(
        3,
        new Path(List.of(at(0, 0), new Position(8, 65, 0), at(8, 8)), List.of(0L, 0L, 0L))
            .corners()
            .size());

    var path = new Path(corners(0, 0, 10, 0, 10, 10), List.of(0L, 2L, 0L));
    assertThrows(IllegalArgumentException.class, () -> path.cells(33554433));
    assertThrows(IllegalArgumentException.class, () -> path.cells(-33554433));
    assertEquals(path.cells(0), path.cells(0));
  }

  @Test
  void theCellsOfAStraightPathAreThoseOfItsSegmentsMovedTowardTheRightWithNoCellTwice() {
    var path = new Path(corners(0, 0, 6, 3, 6, 9), List.of(0L, 0L, 0L));
    List<Path.Cell> stations = path.cells(0);

    assertEquals(13, stations.size());
    assertEquals(new Path.Cell(at(0, 0), Side.EAST), stations.getFirst());
    assertEquals(new Path.Cell(at(1, 1), Side.EAST), stations.get(1));
    assertEquals(new Path.Cell(at(6, 3), Side.EAST), stations.get(6));
    assertEquals(new Path.Cell(at(6, 4), Side.SOUTH), stations.get(7));
    assertEquals(new Path.Cell(at(6, 9), Side.SOUTH), stations.getLast());

    // Moved 2 cells to the right of each segment, the corner is reached once from each side.
    List<Path.Cell> beside = path.cells(2);
    assertEquals(new Path.Cell(at(0, 2), Side.EAST), beside.getFirst());
    assertEquals(new Path.Cell(at(6, 5), Side.EAST), beside.get(6));
    assertEquals(new Path.Cell(at(4, 3), Side.SOUTH), beside.get(7));
    assertEquals(14, beside.size());
  }

  @Test
  void aStraightPathOfOneCellFacesEastAndAnAcrossMovesItToItsRight() {
    var path = new Path(corners(3, 3, 3, 3), List.of(0L, 0L));

    assertEquals(List.of(new Path.Cell(at(3, 3), Side.EAST)), path.cells(0));
    assertEquals(List.of(new Path.Cell(at(3, 5), Side.EAST)), path.cells(2));
  }

  @Test
  void theCellsAreUnmodifiableFaceAHorizontalSideAndAreTheSameEveryTime() {
    var path = new Path(corners(0, 0, 12, 4, -3, 12), List.of(0L, 3L, 0L));
    List<Path.Cell> cells = path.cells(1);

    assertThrows(UnsupportedOperationException.class, () -> cells.add(cells.getFirst()));
    assertThrows(UnsupportedOperationException.class, cells::clear);
    assertTrue(cells.stream().allMatch(cell -> HORIZONTAL.contains(cell.facing())));
    assertEquals(cells, new Path(corners(0, 0, 12, 4, -3, 12), List.of(0L, 3L, 0L)).cells(1));
    assertEquals(cells, path.cells(1));
  }

  @Test
  void aCurveHasNoGapNoStepBackAndRunsFromTheStartOfItsLineToItsEnd() {
    // A quarter turn in each of the eight octants its first leg can run in, to the right and to
    // the left, with a section on the path, one each side of it and one wide on the outside.
    long[][] firstLegs = {
      {12, 3}, {12, -3}, {-12, 3}, {-12, -3}, {3, 12}, {-3, 12}, {3, -12}, {-3, -12}
    };
    for (long[] leg : firstLegs) {
      for (int sign : new int[] {1, -1}) {
        long[] second = {leg[0] - sign * leg[1] * 2, leg[1] + sign * leg[0] * 2};
        var path =
            new Path(
                corners(0, 0, leg[0], leg[1], leg[0] + second[0], leg[1] + second[1]),
                List.of(0L, 4L, 0L));
        for (long across : new long[] {0, -1, 1, 6, -6}) {
          assertLaid(path.cells(across), "leg " + Arrays.toString(leg) + " " + sign + " " + across);
        }
      }
    }
  }

  // The second path turns back on itself by a sharp corner, and the third by a hairpin, so on some
  // offsets a walk goes out to a meet point and back, and undoes the steps.
  @Test
  void visitingAPathGivesTheCellsOfAListOfItInOrderAndStopsWhereTheVisitorSaysSo() {
    var paths =
        List.of(
            new Path(corners(0, 0, 10, 0, 10, 10), List.of(0L, 3L, 0L)),
            new Path(corners(0, 0, 10, 0, 2, 1, 2, 10), List.of(0L, 0L, 3L, 0L)),
            new Path(corners(5, 1, 1, 8, 8, 1), List.of(0L, 1L, 0L)));

    int laid = 0;
    for (Path path : paths) {
      for (long across = -6; across <= 6; across++) {
        if (!path.fitsAt(across)) {
          long unfit = across;
          assertThrows(IllegalArgumentException.class, () -> path.visit(unfit, cell -> true));
          continue;
        }

        var visited = new ArrayList<Path.Cell>();
        assertTrue(
            path.visit(
                across,
                cell -> {
                  visited.add(cell);
                  return true;
                }));
        assertEquals(path.cells(across), visited, path + " across " + across);
        laid++;

        var first = new ArrayList<Path.Cell>();
        assertTrue(!path.visit(across, cell -> first.add(cell) && first.size() < 3));
        assertEquals(visited.subList(0, 3), first, path + " across " + across);
      }
    }

    assertTrue(laid > 20, "paths were laid: " + laid);
  }

  // A fold of 5 cells at a corner of radius 2, on a line 2 to its left, is at its bound of
  // 2 + 2 + 1, and the same path with a radius of 1 has a bound of 4.
  @Test
  void aFoldAtItsBoundIsLaidAndOnePastItMakesThePathUnfitAtThatOffsetAlone() {
    var at = new Path(corners(3, 7, 7, 4, 6, 0, 0, 4), List.of(0L, 0L, 2L, 0L));
    var past = new Path(corners(3, 7, 7, 4, 6, 0, 0, 4), List.of(0L, 0L, 1L, 0L));

    assertTrue(at.fitsAt(-2));
    assertTrue(at.cells(-2).size() > 2);
    assertTrue(at.visit(-2, cell -> true));

    assertTrue(past.fitsAt(0));
    assertTrue(!past.fitsAt(-2));
    assertThrows(IllegalArgumentException.class, () -> past.cells(-2));
    assertThrows(IllegalArgumentException.class, () -> past.visit(-2, cell -> true));
  }

  // The line goes out along the first leg and back along it, a fold of half the leg.
  @Test
  void aLineThatRunsBackAlongItselfFurtherThanTheRadiusAllowsIsUnfit() {
    for (long leg : new long[] {8, 1024, 1L << 25}) {
      var path = new Path(corners(0, 0, leg, 0, 0, 1, 0, 40), List.of(0L, 0L, 3L, 0L));

      assertTrue(!path.fitsAt(0), "leg " + leg);
      assertThrows(IllegalArgumentException.class, () -> path.cells(0), "leg " + leg);
    }
  }

  // The cells after the fold are on the last leg, which is off the line of the first.
  @Test
  void aVisitStopsWalkingAtTheFoldThatPassesItsBoundAndGivesNoCellBeyondIt() {
    var path = new Path(corners(0, 0, 1024, 0, 0, 1, 0, 40), List.of(0L, 0L, 3L, 0L));
    var visited = new ArrayList<Path.Cell>();

    assertThrows(IllegalArgumentException.class, () -> path.visit(0, visited::add));

    assertTrue(visited.size() > 1000, "cells before the fold: " + visited.size());
    assertTrue(visited.stream().allMatch(cell -> cell.at().z() == 0));
  }

  // Every one of these lines either folds past its bound and is refused, or is laid, and the cells
  // that a fold may still undo are held back for it: no walk meets a cell it has handed on already.
  @Test
  void aLineOfSharpCornersHoldsEveryCellItsFoldsCanUndo() {
    var random = new java.util.Random(276);
    int laid = 0;

    for (int run = 0; run < 6000; run++) {
      int range = run % 2 == 0 ? 10 : 40;
      int count = 3 + random.nextInt(5);
      long[] coordinates = new long[2 * count];
      long[] radii = new long[count];
      for (int i = 0; i < coordinates.length; i++) {
        coordinates[i] = random.nextInt(2 * range + 1) - (long) range;
      }

      for (int i = 1; i + 1 < count; i++) {
        radii[i] = random.nextInt(range / 2) + (i == 1 ? 1L : 0L);
      }

      Path path;
      try {
        path = new Path(corners(coordinates), Arrays.stream(radii).boxed().toList());
      } catch (IllegalArgumentException unfit) {
        continue;
      }

      for (long across = -4; across <= 4; across++) {
        if (path.fitsAt(across)) {
          var visited = new ArrayList<Path.Cell>();
          path.visit(across, visited::add);
          assertEquals(path.cells(across), visited, path + " across " + across);
          if (visited.size() >= 2) {
            assertLaid(visited, path + " across " + across);
          }

          laid++;
        } else {
          long unfit = across;
          assertThrows(IllegalArgumentException.class, () -> path.cells(unfit), path + " " + unfit);
        }
      }
    }

    assertTrue(laid > 1000, "lines were laid: " + laid);
  }

  // The segmented line of this diagonal has steps that touch by an edge only, which is the gap a
  // walked path closes.
  @Test
  void aWalkedStraightDiagonalSharesAFaceBetweenEveryCellAtEveryOffset() {
    var corners = corners(0, 0, 10, 7);
    var walked = new Path(corners, List.of(0L, 0L), Path.Laying.WALKED);
    var segmented = new Path(corners, List.of(0L, 0L), Path.Laying.SEGMENTED);

    for (long across : new long[] {0, 1, -1}) {
      assertLaid(walked.cells(across), "walked " + across);
    }

    assertTrue(
        IntStream.range(0, segmented.cells(0).size() - 1)
            .anyMatch(i -> edgeOnly(segmented.cells(0).get(i), segmented.cells(0).get(i + 1))),
        "the segmented diagonal touches by an edge somewhere");
    assertEquals(new Path.Cell(at(0, 0), Side.EAST), walked.cells(0).getFirst());
    assertEquals(at(10, 7), walked.cells(0).getLast().at());
  }

  @Test
  void aSegmentedPathKeepsTheCellsOfItsSegmentsWhateverMadeIt() {
    var corners = corners(0, 0, 10, 7, 10, 15);
    var radii = List.of(0L, 0L, 0L);
    var made = new Path(corners, radii);

    assertEquals(Path.Laying.SEGMENTED, made.laying());
    for (long across : new long[] {0, 1, -2}) {
      assertEquals(
          made.cells(across), new Path(corners, radii, Path.Laying.SEGMENTED).cells(across));
      assertNotEquals(
          made.cells(across), new Path(corners, radii, Path.Laying.WALKED).cells(across));
    }

    assertEquals(
        Path.Laying.WALKED, new Path(corners(0, 0, 10, 0, 10, 10), List.of(0L, 2L, 0L)).laying());
    assertEquals(
        Path.Laying.SEGMENTED, new Form.Sweep(anchors(corners), List.of(PART_SECTION)).laying());
    assertEquals(
        Path.Laying.SEGMENTED,
        new Form.Sweep(anchors(corners), List.of(0L, 0L, 0L), List.of(PART_SECTION), List.of())
            .laying());
    assertEquals(
        Path.Laying.WALKED,
        new Form.Sweep(anchors(corners), List.of(0L, 2L, 0L), List.of(PART_SECTION), List.of())
            .laying());
  }

  @Test
  void aLayingIsRequiredAndASegmentedPathOrSweepHasNoRadiusAboveZero() {
    var corners = corners(0, 0, 10, 0, 10, 10);
    var arced = List.of(0L, 2L, 0L);

    assertThrows(NullPointerException.class, () -> new Path(corners, arced, null));
    assertThrows(
        NullPointerException.class,
        () -> new Form.Sweep(anchors(corners), arced, null, List.of(PART_SECTION), List.of()));
    assertThrows(
        IllegalArgumentException.class, () -> new Path(corners, arced, Path.Laying.SEGMENTED));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Form.Sweep(
                anchors(corners), arced, Path.Laying.SEGMENTED, List.of(PART_SECTION), List.of()));

    assertEquals(
        Path.Laying.WALKED,
        new Form.Sweep(
                anchors(corners), arced, Path.Laying.WALKED, List.of(PART_SECTION), List.of())
            .laying());
  }

  // A walked path is refused for what a walked one cannot be laid with, whatever its radii, and a
  // segmented path with the same corners is not.
  @Test
  void aWalkedPathOfSharpCornersIsRefusedWhereItCannotBeLaidAndASegmentedOneIsNot() {
    var radii = List.of(0L, 0L, 0L);
    var turnsBack = corners(0, 0, 10, 0, 4, 0);
    var repeats = corners(0, 0, 5, 0, 5, 0);
    var heights = List.of(at(0, 0), new Position(8, 65, 0), at(8, 8));
    var outside = corners(0, 0, 33554433, 0, 33554433, 8);

    for (List<Position> unfit : List.of(turnsBack, repeats, heights, outside)) {
      assertThrows(
          IllegalArgumentException.class, () -> new Path(unfit, radii, Path.Laying.WALKED));
      assertEquals(unfit, new Path(unfit, radii, Path.Laying.SEGMENTED).corners());
    }
  }

  // A turn whose offset legs meet beyond the far end of a leg is unfit at the offsets on the inside
  // of the turn, here the positive ones, and fits at 0 and on the outside, where the line takes an
  // arc around the corner instead.
  @Test
  void aWalkedPathOfSharpCornersIsUnfitAtTheOffsetsWhoseMeetPointLiesBeyondALeg() {
    var path = new Path(corners(0, 0, 10, 0, 9, 1), List.of(0L, 0L, 0L), Path.Laying.WALKED);

    assertTrue(path.fitsAt(0));
    assertTrue(path.fitsAt(-3));
    assertFalse(path.fitsAt(3));
    for (long across = -3; across <= 3; across++) {
      long offset = across;
      if (path.fitsAt(offset)) {
        assertLaid(path.cells(offset), "offset " + offset);
      } else {
        assertThrows(IllegalArgumentException.class, () -> path.cells(offset));
      }
    }
  }

  private static boolean edgeOnly(Path.Cell first, Path.Cell second) {
    return Math.abs(first.at().x() - second.at().x()) + Math.abs(first.at().z() - second.at().z())
        > 1;
  }

  private static final Section PART_SECTION = new Section(0, 0, PART);

  private static List<Anchor> anchors(List<Position> corners) {
    return corners.stream().<Anchor>map(Anchor.At::new).toList();
  }

  private static void assertLaid(List<Path.Cell> cells, String name) {
    assertTrue(cells.size() >= 2, name);
    for (int i = 0; i + 1 < cells.size(); i++) {
      Position here = cells.get(i).at();
      Position next = cells.get(i + 1).at();
      assertEquals(
          1, Math.abs(here.x() - next.x()) + Math.abs(here.z() - next.z()), name + " at " + i);

      if (i + 2 < cells.size()) {
        assertNotEquals(here, cells.get(i + 2).at(), name + " at " + i);
      }
    }
  }
}
