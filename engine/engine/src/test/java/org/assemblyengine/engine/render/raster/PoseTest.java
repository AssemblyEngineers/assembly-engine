package org.assemblyengine.engine.render.raster;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins the poses of the `top` and `iso` views to their exact bits, so that no change to how a pose
/// is computed can move an existing image.
class PoseTest {
  private static final Frame ONE_BOX = new Frame(new Position(0, 0, 0), new Position(0, 0, 0));
  private static final Frame LARGE = new Frame(new Position(0, 0, 0), new Position(6, 2, 10));

  // The raw bits of eye, forward, up and right (x, y, z each), then of the focal distance.
  private static long[] bits(Pose pose) {
    return new long[] {
      Double.doubleToRawLongBits(pose.eye().x()),
      Double.doubleToRawLongBits(pose.eye().y()),
      Double.doubleToRawLongBits(pose.eye().z()),
      Double.doubleToRawLongBits(pose.forward().x()),
      Double.doubleToRawLongBits(pose.forward().y()),
      Double.doubleToRawLongBits(pose.forward().z()),
      Double.doubleToRawLongBits(pose.up().x()),
      Double.doubleToRawLongBits(pose.up().y()),
      Double.doubleToRawLongBits(pose.up().z()),
      Double.doubleToRawLongBits(pose.right().x()),
      Double.doubleToRawLongBits(pose.right().y()),
      Double.doubleToRawLongBits(pose.right().z()),
      Double.doubleToRawLongBits(pose.focal())
    };
  }

  private static final long[] ISO_ONE_BOX = {
    4608856512155881892L, 4608856512155881892L, 4608856512155881892L,
    -4619996508395130083L, -4619996508395130083L, -4619996508395130083L,
    -4622346069541639105L, 4605529566940507199L, -4622346069541639105L,
    4604544271217802190L, 0L, -4618827765636973618L,
    4648864171041534436L
  };

  private static final long[] TOP_ONE_BOX = {
    4602678819172646912L, 4611708241924233908L, 4602678819172646912L,
    0L, -4616189618054758400L, 0L,
    0L, 0L, -4616189618054758400L,
    4607182418800017408L, 0L, 0L,
    4648864171041534436L
  };

  private static final long[] ISO_LARGE = {
    4621950598930346219L, 4620824699023503595L, 4623076498837188843L,
    -4619996508395130083L, -4619996508395130083L, -4619996508395130083L,
    -4622346069541639105L, 4605529566940507199L, -4622346069541639105L,
    4604544271217802190L, 0L, -4618827765636973618L,
    4648864171041534436L
  };

  private static final long[] TOP_LARGE = {
    4615063718147915776L, 4623599651837786249L, 4617878467915022336L,
    0L, -4616189618054758400L, 0L,
    0L, 0L, -4616189618054758400L,
    4607182418800017408L, 0L, 0L,
    4648864171041534436L
  };

  @Test
  void isoPoseOfAOneCellFrameKeepsItsBits() {
    assertArrayEquals(ISO_ONE_BOX, bits(Pose.of(View.ISO, ONE_BOX)));
  }

  @Test
  void topPoseOfAOneCellFrameKeepsItsBits() {
    assertArrayEquals(TOP_ONE_BOX, bits(Pose.of(View.TOP, ONE_BOX)));
  }

  @Test
  void isoPoseOfALargerFrameKeepsItsBits() {
    assertArrayEquals(ISO_LARGE, bits(Pose.of(View.ISO, LARGE)));
  }

  @Test
  void topPoseOfALargerFrameKeepsItsBits() {
    assertArrayEquals(TOP_LARGE, bits(Pose.of(View.TOP, LARGE)));
  }

  @Test
  void theDefaultCameraGivesTheViewsOwnBits() {
    assertArrayEquals(ISO_ONE_BOX, bits(Pose.of(View.ISO, ONE_BOX, RenderCamera.DEFAULT)));
    assertArrayEquals(TOP_ONE_BOX, bits(Pose.of(View.TOP, ONE_BOX, RenderCamera.DEFAULT)));
    assertArrayEquals(ISO_LARGE, bits(Pose.of(View.ISO, LARGE, RenderCamera.DEFAULT)));
    assertArrayEquals(TOP_LARGE, bits(Pose.of(View.TOP, LARGE, RenderCamera.DEFAULT)));
  }

  private static Pose.Vec target(Frame frame) {
    return new Pose.Vec(
        (frame.min().x() + frame.max().x() + 1) / 2.0,
        (frame.min().y() + frame.max().y() + 1) / 2.0,
        (frame.min().z() + frame.max().z() + 1) / 2.0);
  }

  private static double length(Pose.Vec vector) {
    return StrictMath.sqrt(vector.dot(vector));
  }

  private static RenderCamera orbit(int degrees) {
    return new RenderCamera(degrees, 0, 100, 0, 0, 0);
  }

  @Test
  void anOrbitOfHalfATurnPutsTheEyeOnTheOtherSide() {
    Pose own = Pose.of(View.ISO, LARGE);
    Pose turned = Pose.of(View.ISO, LARGE, orbit(180));
    Pose.Vec center = target(LARGE);

    assertTrue(own.eye().x() > center.x() && own.eye().z() > center.z());
    assertTrue(turned.eye().x() < center.x() && turned.eye().z() < center.z());
    assertEquals(length(own.eye().minus(center)), length(turned.eye().minus(center)), 1e-9);
    assertEquals(own.eye().y(), turned.eye().y(), 1e-9);
  }

  @Test
  void aTiltOfNinetyOnIsoLooksStraightDownWithNorthWestAtTheTop() {
    Pose pose = Pose.of(View.ISO, LARGE, new RenderCamera(0, 90, 100, 0, 0, 0));

    assertEquals(0, pose.forward().x(), 1e-12);
    assertEquals(-1, pose.forward().y(), 1e-12);
    assertEquals(0, pose.forward().z(), 1e-12);
    assertTrue(pose.up().x() < 0 && pose.up().z() < 0);
    assertEquals(0, pose.up().y(), 1e-12);
  }

  @Test
  void aTiltPastTheZenithOfTopIsTop() {
    Pose own = Pose.of(View.TOP, LARGE, new RenderCamera(0, 30, 100, 0, 0, 0));
    Pose unmoved = Pose.of(View.TOP, LARGE);

    assertEquals(unmoved.forward().y(), own.forward().y(), 1e-12);
    assertEquals(unmoved.up().z(), own.up().z(), 1e-12);
    assertEquals(unmoved.eye().y(), own.eye().y(), 1e-9);
  }

  @Test
  void aDistanceOfFiftyHalvesTheDistanceFromTheTarget() {
    Pose own = Pose.of(View.ISO, LARGE);
    Pose half = Pose.of(View.ISO, LARGE, new RenderCamera(0, 0, 50, 0, 0, 0));
    Pose.Vec center = target(LARGE);

    assertEquals(length(own.eye().minus(center)) / 2, length(half.eye().minus(center)), 1e-9);
  }

  @Test
  void aShiftMovesTheEyeByExactlyTheShift() {
    Pose own = Pose.of(View.ISO, LARGE, orbit(90));
    Pose shifted = Pose.of(View.ISO, LARGE, new RenderCamera(90, 0, 100, 1, 0, -2));

    assertEquals(own.eye().x() + 1, shifted.eye().x(), 1e-12);
    assertEquals(own.eye().y(), shifted.eye().y(), 1e-12);
    assertEquals(own.eye().z() - 2, shifted.eye().z(), 1e-12);
  }

  @Test
  void theRightDirectionStaysAUnitVectorAcrossFromForwardAndUp() {
    for (View view : View.values()) {
      for (int tilt : new int[] {-90, 0, 90}) {
        for (int orbit = 0; orbit < 360; orbit++) {
          Pose pose = Pose.of(view, LARGE, new RenderCamera(orbit, tilt, 100, 0, 0, 0));

          assertEquals(1, length(pose.right()), 1e-12);
          assertEquals(0, pose.right().dot(pose.forward()), 1e-12);
          assertEquals(0, pose.right().dot(pose.up()), 1e-12);
        }
      }
    }
  }
}
