package org.assemblyengine.engine.render.raster;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the light each side of a box gets, which side a direction belongs to, and the names a model
/// gives its faces.
class FaceTest {
  private static final int GRAY = 0xC8C8C8;

  @Test
  void eachSideShowsItsShareOfTheLightRoundedDownInEachChannel() {
    assertEquals(0xC8C8C8, Face.UP.shade(GRAY));
    assertEquals(0x646464, Face.DOWN.shade(GRAY));
    assertEquals(0xA0A0A0, Face.NORTH.shade(GRAY));
    assertEquals(0xA0A0A0, Face.SOUTH.shade(GRAY));
    assertEquals(0x787878, Face.WEST.shade(GRAY));
    assertEquals(0x787878, Face.EAST.shade(GRAY));

    // 255 * 80 / 100 is 204, and 1 * 60 / 100 is 0: every channel rounds down on its own.
    assertEquals(0xCC0000, Face.NORTH.shade(0xFF0001));
    assertEquals(0x990000, Face.EAST.shade(0xFF0001));
  }

  @Test
  void aDirectionBelongsToTheSideItLooksMostNearlyToward() {
    assertEquals(Face.UP, Face.nearest(new Pose.Vec(0.1, 1, 0.2)));
    assertEquals(Face.DOWN, Face.nearest(new Pose.Vec(0.5, -0.6, 0.5)));
    assertEquals(Face.WEST, Face.nearest(new Pose.Vec(-3, 1, 2)));
    assertEquals(Face.SOUTH, Face.nearest(new Pose.Vec(0.2, 0.3, 0.9)));
  }

  @Test
  void aDirectionBetweenTwoSidesBelongsToTheFirstInTheGamesOrder() {
    // Down, up, north, south, west, east: up before east, north before west, south before east.
    assertEquals(Face.UP, Face.nearest(new Pose.Vec(1, 1, 0)));
    assertEquals(Face.NORTH, Face.nearest(new Pose.Vec(-1, 0, -1)));
    assertEquals(Face.SOUTH, Face.nearest(new Pose.Vec(1, 0, 1)));
  }

  @Test
  void aSideIsNamedByItsLowercaseName() {
    assertEquals(Optional.of(Face.NORTH), Face.named("north"));
    assertEquals(Optional.of(Face.DOWN), Face.named("down"));

    assertEquals(Optional.empty(), Face.named("top"));
    assertEquals(Optional.empty(), Face.named("North"));
    assertEquals(Optional.empty(), Face.named(""));
  }

  @Test
  void eachSideLooksAlongItsOwnAxisInTheDirectionItsNameSays() {
    assertEquals(Face.DOWN, Face.nearest(new Pose.Vec(0, -1, 0)));
    assertEquals(Face.UP, Face.nearest(new Pose.Vec(0, 1, 0)));
    assertEquals(Face.NORTH, Face.nearest(new Pose.Vec(0, 0, -1)));
    assertEquals(Face.SOUTH, Face.nearest(new Pose.Vec(0, 0, 1)));
    assertEquals(Face.WEST, Face.nearest(new Pose.Vec(-1, 0, 0)));
    assertEquals(Face.EAST, Face.nearest(new Pose.Vec(1, 0, 0)));
  }
}
