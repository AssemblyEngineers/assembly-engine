package org.assemblyengine.engine.render.raster;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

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
}
