package org.assemblyengine.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;

/// Pins the order and the moves [Coordinates] gives a position.
class CoordinatesTest {
  private static final Position ORIGIN = new Position(0, 0, 0);

  @Test
  void ordersByYBeforeZAndZBeforeX() {
    var higherY = new Position(-9, 1, -9);
    var higherZ = new Position(-9, 0, 1);
    var higherX = new Position(1, 0, 0);

    assertTrue(Coordinates.BOTTOM_UP.compare(higherX, higherZ) < 0);
    assertTrue(Coordinates.BOTTOM_UP.compare(higherZ, higherY) < 0);
    assertTrue(Coordinates.BOTTOM_UP.compare(ORIGIN, higherX) < 0);
  }

  @Test
  void ordersEachAxisAscendingAndEqualPositionsAsEqual() {
    assertTrue(Coordinates.BOTTOM_UP.compare(new Position(0, -2, 0), new Position(0, -1, 0)) < 0);
    assertTrue(Coordinates.BOTTOM_UP.compare(new Position(0, 0, -2), new Position(0, 0, -1)) < 0);
    assertTrue(Coordinates.BOTTOM_UP.compare(new Position(-2, 0, 0), new Position(-1, 0, 0)) < 0);
    assertEquals(0, Coordinates.BOTTOM_UP.compare(new Position(3, 4, 5), new Position(3, 4, 5)));
  }

  @Test
  void sortsACellFileBottomUp() {
    var cells =
        new ArrayList<>(
            List.of(
                new Position(1, 1, 0),
                new Position(0, 0, 1),
                new Position(1, 0, 0),
                new Position(0, 1, 0)));

    cells.sort(Coordinates.BOTTOM_UP);

    assertEquals(
        List.of(
            new Position(1, 0, 0),
            new Position(0, 0, 1),
            new Position(0, 1, 0),
            new Position(1, 1, 0)),
        cells);
  }

  @Test
  void stepsOneCellOnEachSide() {
    assertEquals(new Position(0, -1, 0), Coordinates.step(ORIGIN, Side.DOWN));
    assertEquals(new Position(0, 1, 0), Coordinates.step(ORIGIN, Side.UP));
    assertEquals(new Position(0, 0, -1), Coordinates.step(ORIGIN, Side.NORTH));
    assertEquals(new Position(0, 0, 1), Coordinates.step(ORIGIN, Side.SOUTH));
    assertEquals(new Position(-1, 0, 0), Coordinates.step(ORIGIN, Side.WEST));
    assertEquals(new Position(1, 0, 0), Coordinates.step(ORIGIN, Side.EAST));
  }

  @Test
  void offsetsEachAxisByItsOwnDistance() {
    assertEquals(new Position(8, -4, 10), Coordinates.offset(new Position(5, -6, 3), 3, 2, 7));
  }

  @Test
  void movesToTheSyncProtocolPositionAndBack() {
    var sync = Coordinates.toSync(new Position(-1, 64, 9));

    assertEquals(-1, sync.x());
    assertEquals(64, sync.y());
    assertEquals(9, sync.z());
    assertEquals(new Position(-1, 64, 9), Coordinates.fromSync(sync));
  }
}
