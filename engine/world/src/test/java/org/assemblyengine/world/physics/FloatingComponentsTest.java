package org.assemblyengine.world.physics;

import static org.assemblyengine.world.WorldData.AIR;
import static org.assemblyengine.world.WorldData.DIRT;
import static org.assemblyengine.world.WorldData.STONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.WorldData;
import org.assemblyengine.world.WorldFault;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the unsupported-component rule: which components of a world float, which of them newly
/// float once a plan is written, how far an unknown cell supports and who a component is blamed on.
class FloatingComponentsTest {
  private static final long TEST_STRATUM_Y = 5;
  private static final long TEST_STRATUM_Z = 8;
  private static final long VERTICAL_COLUMN = 0;
  private static final long BELOW_WORLD_Y = -1;
  private static final long WRITTEN_EDGE_OFFSET = 17;
  private static final long NEAR_EDGE_OFFSET = 18;
  private static final long MAX_TEST_DESCENT = 1024;
  // The cells of a world are known inside this cube and unknown outside it, and the lowest layer is
  // its floor, as a snapshot's is.
  private static final long LOW = 0;
  private static final long HIGH = 63;

  // A world that holds the given cells and air in every other cell of the cube.
  private static FloatingComponents.World world(Map<Position, Content> cells) {
    return at -> {
      boolean inside =
          at.x() >= LOW
              && at.x() <= HIGH
              && at.y() >= LOW
              && at.y() <= HIGH
              && at.z() >= LOW
              && at.z() <= HIGH;

      return inside ? Optional.of(cells.getOrDefault(at, AIR)) : Optional.empty();
    };
  }

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  private static Map<Position, Content> stone(Position... cells) {
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    for (Position cell : cells) {
      held.put(cell, STONE);
    }

    return held;
  }

  // The components that newly float when the plan writes `written` over `before`, as cells.
  private static List<List<Position>> newly(
      Map<Position, Content> before, Map<Position, Content> after, Position... written) {
    return FloatingComponents.newlyFloating(world(before), world(after), LOW, Set.of(written))
        .stream()
        .<List<Position>>map(List::copyOf)
        .toList();
  }

  @Test
  void beyondCoordinateLimitIsUnknownWithoutReadingTheOppositeEdge() {
    for (long edge : List.of(Long.MIN_VALUE, Long.MAX_VALUE)) {
      Position written = at(edge, TEST_STRATUM_Y, TEST_STRATUM_Z);
      Position opposite =
          at(
              edge == Long.MIN_VALUE ? Long.MAX_VALUE : Long.MIN_VALUE,
              TEST_STRATUM_Y,
              TEST_STRATUM_Z);
      FloatingComponents.World before =
          cell -> {
            if (cell.equals(opposite)) throw new AssertionError("read wrapped coordinate");
            return Optional.of(AIR);
          };
      FloatingComponents.World after =
          cell -> {
            if (cell.equals(opposite)) throw new AssertionError("read wrapped coordinate");
            return Optional.of(cell.equals(written) ? STONE : AIR);
          };

      assertEquals(
          List.of(List.of(written)),
          FloatingComponents.newlyFloating(before, after, LOW, List.of(written)).stream()
              .map(List::copyOf)
              .toList());
    }
  }

  @Test
  void beyondCoordinateLimitOutsideTheMarginSupportsAComponent() {
    Position written = at(Long.MAX_VALUE - WRITTEN_EDGE_OFFSET, TEST_STRATUM_Y, TEST_STRATUM_Z);
    Position opposite = at(Long.MIN_VALUE, TEST_STRATUM_Y, TEST_STRATUM_Z);
    FloatingComponents.World before =
        cell -> {
          if (cell.equals(opposite)) throw new AssertionError("read wrapped coordinate");
          boolean component = cell.y() == 5 && cell.z() == 8 && cell.x() >= written.x();
          return Optional.of(component ? STONE : AIR);
        };
    FloatingComponents.World after =
        cell -> {
          if (cell.equals(opposite)) throw new AssertionError("read wrapped coordinate");
          boolean component = cell.y() == 5 && cell.z() == 8 && cell.x() > written.x();
          return Optional.of(component ? STONE : AIR);
        };

    assertEquals(List.of(), FloatingComponents.newlyFloating(before, after, LOW, List.of(written)));
  }

  @Test
  void distantFootprintDoesNotBringAnUnknownCellWithinTheMargin() {
    Position near = at(VERTICAL_COLUMN, Long.MAX_VALUE - NEAR_EDGE_OFFSET, VERTICAL_COLUMN);
    Position far = at(VERTICAL_COLUMN, BELOW_WORLD_Y, VERTICAL_COLUMN);
    Position outside = at(VERTICAL_COLUMN, Long.MAX_VALUE, VERTICAL_COLUMN);
    FloatingComponents.World before =
        cell -> {
          if (cell.equals(outside)) return Optional.empty();
          boolean component =
              cell.x() == 0 && cell.z() == 0 && cell.y() >= near.y() && cell.y() < Long.MAX_VALUE;
          return Optional.of(component ? STONE : AIR);
        };
    FloatingComponents.World after =
        cell -> {
          if (cell.equals(outside)) return Optional.empty();
          boolean component =
              cell.x() == 0 && cell.z() == 0 && cell.y() > near.y() && cell.y() < Long.MAX_VALUE;
          return Optional.of(component ? STONE : AIR);
        };

    assertEquals(
        List.of(), FloatingComponents.newlyFloating(before, after, near.y(), List.of(near, far)));
  }

  @Test
  void aBlockWrittenInTheAirFloats() {
    // Nothing under it, and every neighbor known.
    assertEquals(List.of(List.of(at(8, 5, 8))), newly(Map.of(), stone(at(8, 5, 8)), at(8, 5, 8)));
  }

  @Test
  void aBlockOnTheLowestLayerIsOnGround() {
    // The cells of the lowest layer are the ground.
    assertEquals(List.of(), newly(Map.of(), stone(at(8, 0, 8)), at(8, 0, 8)));
  }

  @Test
  void aBlockOnABlockOnGroundIsSupported() {
    var after = stone(at(8, 0, 8), at(8, 1, 8), at(8, 2, 8));

    assertEquals(List.of(), newly(stone(at(8, 0, 8), at(8, 1, 8)), after, at(8, 2, 8)));
  }

  @Test
  void aLaterCutInvalidatesSupportInTheSameSnapshotColumn() {
    var top = at(8, 9, 8);
    var cut = at(8, 4, 8);
    var snapshot =
        new SnapshotView(
            WorldData.snapshot(
                0,
                0,
                1,
                1,
                List.of(
                    new SnapshotChunk.Ok(
                        new ChunkPos(0, 0),
                        List.of(STONE, AIR),
                        List.of(
                            new SnapshotChunk.Run(0, 9 * 256),
                            new SnapshotChunk.Run(1, 7 * 256))))));
    var edits = stone(top);
    var after = FloatingComponents.overlay(snapshot, edits);
    assertEquals(
        List.of(), FloatingComponents.newlyFloating(snapshot::read, after, LOW, edits.keySet()));
    // The other columns still hold up the top. Cut the entire layer to isolate it.
    for (int x = 0; x < 16; x++) {
      for (int z = 0; z < 16; z++) edits.put(at(x, cut.y(), z), AIR);
    }
    var floating = FloatingComponents.newlyFloating(snapshot::read, after, LOW, edits.keySet());
    assertEquals(1, floating.size());
    assertTrue(floating.getFirst().contains(top));
    edits.remove(cut);
    assertEquals(
        List.of(), FloatingComponents.newlyFloating(snapshot::read, after, LOW, edits.keySet()));
  }

  @Test
  void anOverlaySeedAboveTheProbeLimitStillFindsGround() {
    long height = MAX_TEST_DESCENT + 16;
    var snapshot =
        new SnapshotView(
            new StoredSnapshot(
                "minecraft:overworld",
                0,
                LOW,
                height,
                new Snapshot.Area(0, 0, 1, 1),
                List.of(
                    new SnapshotChunk.Ok(
                        new ChunkPos(0, 0),
                        List.of(STONE),
                        List.of(new SnapshotChunk.Run(0, height * 256))))));
    var top = at(8, MAX_TEST_DESCENT, 8);
    var after = FloatingComponents.overlay(snapshot, stone(top));
    assertEquals(
        List.of(), FloatingComponents.newlyFloating(snapshot::read, after, LOW, List.of(top)));
  }

  @Test
  void aSolidColumnReachesGroundWithoutReadingItsSides() {
    Position top = at(8, 5, 8);
    var column = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    for (long y = LOW; y <= top.y(); y++) column.add(at(top.x(), y, top.z()));
    FloatingComponents.World world =
        cell -> {
          if (!column.contains(cell)) throw new AssertionError("read outside column");
          return Optional.of(STONE);
        };
    assertEquals(Set.of(top), FloatingComponents.heldUp(world, LOW, List.of(top), List.of(top)));
  }

  @Test
  void aTallColumnFindsSideSupportWithoutDescendingToTheFloor() {
    Position top = at(LOW, Long.MAX_VALUE, LOW);
    FloatingComponents.World column =
        cell -> {
          if (cell.y() < top.y() - MAX_TEST_DESCENT) throw new AssertionError("unbounded descent");
          if (cell.x() != top.x() || cell.z() != top.z()) return Optional.empty();
          return Optional.of(STONE);
        };
    // The first unknown outside the margin touches the column 16 layers below the write.
    assertEquals(Set.of(top), FloatingComponents.heldUp(column, LOW, List.of(top), List.of(top)));
  }

  @Test
  void aTallColumnReachesTheFloorUntilAWriteCutsItOff() {
    Position top = at(LOW, MAX_TEST_DESCENT, LOW);
    Position cut = at(LOW, LOW + 1, LOW);
    FloatingComponents.World column =
        cell ->
            Optional.of(
                cell.x() == top.x() && cell.z() == top.z() && cell.y() <= top.y() ? STONE : AIR);
    FloatingComponents.World severed =
        cell -> cell.equals(cut) ? Optional.of(AIR) : column.at(cell);

    assertEquals(Set.of(top), FloatingComponents.heldUp(column, LOW, List.of(top), List.of(top)));
    var floating = FloatingComponents.newlyFloating(column, severed, LOW, List.of(cut));
    assertEquals(1, floating.size());
    assertEquals(at(LOW, cut.y() + 1, LOW), floating.getFirst().first());
    assertEquals(top, floating.getFirst().last());
    assertEquals(top.y() - cut.y(), floating.getFirst().size());
  }

  @Test
  void aGroundedColumnDoesNotSupportADisconnectedIslandAboveIt() {
    var base = stone(at(8, 0, 8), at(8, 1, 8));
    var after = new LinkedHashMap<>(base);
    after.putAll(stone(at(8, 2, 8), at(8, 4, 8), at(8, 5, 8)));
    assertEquals(
        List.of(List.of(at(8, 4, 8), at(8, 5, 8))),
        newly(base, after, at(8, 2, 8), at(8, 4, 8), at(8, 5, 8)));
  }

  @Test
  void unknownBelowAColumnIsJudgedAgainstEveryWrite() {
    Position top = at(8, 5, 8);
    Position bottom = at(8, 4, 8);
    Position unknown = at(8, 3, 8);
    FloatingComponents.World world =
        cell -> {
          if (cell.equals(unknown)) return Optional.empty();
          return Optional.of(cell.equals(top) || cell.equals(bottom) ? STONE : AIR);
        };
    Position far = at(8, unknown.y() + FloatingComponents.MARGIN + 1, 8);
    Position near = at(8, unknown.y() + FloatingComponents.MARGIN, 8);
    assertEquals(Set.of(top), FloatingComponents.heldUp(world, LOW, List.of(far), List.of(top)));
    assertEquals(Set.of(), FloatingComponents.heldUp(world, LOW, List.of(far, near), List.of(top)));
  }

  @Test
  void aComponentJoinedToGroundOnlySideways() {
    // A component is supported by any of its cells, not only the one under it.
    var after = stone(at(8, 0, 8), at(9, 0, 8), at(9, 1, 8), at(9, 2, 8));

    assertEquals(
        List.of(), newly(stone(at(8, 0, 8)), after, at(9, 0, 8), at(9, 1, 8), at(9, 2, 8)));
  }

  @Test
  void aPillarCutFromTheGroundFloats() {
    var before = stone(at(4, 0, 4), at(4, 1, 4), at(4, 2, 4));
    var after = stone(at(4, 1, 4), at(4, 2, 4));

    // The pillar was supported before and no cell of it is written.
    assertEquals(List.of(List.of(at(4, 1, 4), at(4, 2, 4))), newly(before, after, at(4, 0, 4)));
  }

  @Test
  void aComponentThatFloatedBeforeThePlanIsNotNew() {
    var island = stone(at(20, 9, 20), at(21, 9, 20));
    var after = new LinkedHashMap<>(island);
    after.putAll(stone(at(2, 0, 2)));

    // The plan builds elsewhere, on the ground.
    assertEquals(List.of(), newly(island, after, at(2, 0, 2)));
  }

  @Test
  void aWriteInsideAnIslandThatFloatedBeforeIsNotNew() {
    var island = stone(at(20, 9, 20), at(21, 9, 20));
    var after = new LinkedHashMap<Position, Content>();
    after.put(at(20, 9, 20), DIRT);
    after.put(at(21, 9, 20), STONE);

    // Every cell was in a component that floated before, though one is written.
    assertEquals(List.of(), newly(island, after, at(20, 9, 20)));
  }

  @Test
  void aWriteBesideAnIslandThatFloatedBeforeAndCutsOffItsEndIsNotNew() {
    var island = stone(at(20, 9, 20), at(21, 9, 20), at(22, 9, 20));

    // The cell cleared touched the island, and what is left of it was whole in the
    // component that floated before.
    assertEquals(List.of(), newly(island, stone(at(20, 9, 20), at(21, 9, 20)), at(22, 9, 20)));
  }

  @Test
  void aBlockAddedToAnIslandThatFloatedBeforeIsNew() {
    var island = stone(at(20, 9, 20), at(21, 9, 20));
    var after = new LinkedHashMap<>(island);
    after.putAll(stone(at(22, 9, 20)));

    // One cell of the component was air before, so it is not whole in a floating one.
    assertEquals(
        List.of(List.of(at(20, 9, 20), at(21, 9, 20), at(22, 9, 20))),
        newly(island, after, at(22, 9, 20)));
  }

  @Test
  void aLedgeCutFromItsPillarFloats() {
    var before = stone(at(4, 0, 4), at(4, 1, 4), at(5, 1, 4));
    var after = stone(at(4, 1, 4), at(5, 1, 4));

    assertEquals(List.of(List.of(at(4, 1, 4), at(5, 1, 4))), newly(before, after, at(4, 0, 4)));
  }

  @Test
  void anUnknownCellWithinTheMarginSupportsNothing() {
    // The block touches the cube's edge at x 0 from the west, which is unknown and 1 step from the
    // written cell, so it floats.
    assertEquals(List.of(List.of(at(0, 5, 8))), newly(Map.of(), stone(at(0, 5, 8)), at(0, 5, 8)));
  }

  // The cells [0, 5, 8] to [last, 5, 8], which touch the unknown cell [-1, 5, 8] at one end.
  private static Map<Position, Content> line(long last) {
    var cells = new LinkedHashMap<Position, Content>();
    for (long x = 0; x <= last; x++) {
      cells.put(at(x, 5, 8), STONE);
    }

    return cells;
  }

  @Test
  void anUnknownCellWithinTheMarginOfAWriteHoldsNothingUpWhateverTheLengthOfTheComponent() {
    // The unknown cell is 16 steps from the cell written at [15, 5, 8].
    assertEquals(1, newly(line(14), line(15), at(15, 5, 8)).size());
  }

  @Test
  void anUnknownCellBeyondTheMarginOfEveryWriteHoldsAComponentUp() {
    // The unknown cell is 17 steps from the cell written at [16, 5, 8], so the line
    // that joins them is supported, and only what the plan newly detaches is found.
    assertEquals(List.of(), newly(line(15), line(16), at(16, 5, 8)));
  }

  @Test
  void componentsAreOrderedByTheirLowestCell() {
    var after = stone(at(9, 9, 9), at(3, 5, 3), at(6, 5, 1));

    assertEquals(
        List.of(List.of(at(6, 5, 1)), List.of(at(3, 5, 3)), List.of(at(9, 9, 9))),
        newly(Map.of(), after, at(9, 9, 9), at(3, 5, 3), at(6, 5, 1)));
  }

  @Test
  void airOfEveryKindIsNotABlock() {
    var after = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    after.put(at(8, 5, 8), new Content.Plain("minecraft:cave_air", Map.of()));
    after.put(at(8, 6, 8), new Content.Plain("minecraft:void_air", Map.of()));

    assertEquals(List.of(), newly(Map.of(), after, at(8, 5, 8), at(8, 6, 8)));
  }

  @Test
  void aComponentIsBlamedOnTheElementOfItsLowestOwnedCell() {
    NavigableSet<Position> component = new TreeSet<>(Coordinates.BOTTOM_UP);
    component.addAll(List.of(at(1, 4, 1), at(1, 5, 1), at(2, 5, 1)));
    var owners = Map.of(at(1, 5, 1), "upper", at(2, 5, 1), "side");

    // The lowest cell is by y first, then z, then x.
    assertEquals("upper", FloatingComponents.attributedTo(component, owners, owners));
  }

  @Test
  void aComponentWithNoOwnedCellIsBlamedOnTheElementOfTheWrittenCellThatTouchesItFirst() {
    NavigableSet<Position> component = new TreeSet<>(Coordinates.BOTTOM_UP);
    component.addAll(List.of(at(1, 5, 1), at(1, 6, 1)));
    var owners = Map.of(at(1, 7, 1), "above", at(2, 5, 1), "beside");

    // The cell beside is lower than the cell above.
    assertEquals("beside", FloatingComponents.attributedTo(component, owners, owners));
  }

  @Test
  void aWrittenCellWithNoOwnerIsBlamedOnTheElementThatSetsIt() {
    NavigableSet<Position> component = new TreeSet<>(Coordinates.BOTTOM_UP);
    component.add(at(1, 5, 1));
    var setters = Map.of(at(1, 4, 1), "clearing");

    assertEquals("clearing", FloatingComponents.attributedTo(component, Map.of(), setters));
  }

  @Test
  void aComponentTouchingNoWrittenCellAndHoldingNoOwnedOneIsAWorldFault() {
    NavigableSet<Position> component = new TreeSet<>(Coordinates.BOTTOM_UP);
    component.add(at(1, 5, 1));

    WorldFault fault =
        assertThrows(
            WorldFault.class, () -> FloatingComponents.attributedTo(component, Map.of(), Map.of()));
    assertEquals("floating-component-touches-a-write-cell", fault.invariant());
  }
}
