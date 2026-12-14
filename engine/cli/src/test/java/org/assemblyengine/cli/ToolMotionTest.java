package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Range;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// Snapping and range limits use the current point and exact integral arithmetic.
class ToolMotionTest {
  @Test
  void moveHoldsFixedAxesAndClampsAfterRoundingHalfTowardPositiveInfinity() {
    var handle = new Handle(new Name("drag"), List.of(Axis.X, Axis.Z), 10);
    var current =
        new HandlePoint(
            handle.name(),
            0,
            new Point(3, 17, 9),
            Optional.of(new Range(new Point(-13, 0, -100), new Point(14, 30, 12))));
    assertEquals(
        new Point(-10, 17, 12),
        ToolMotion.move(handle, current, new Point(-15, 99, 25)).orElseThrow());
    assertEquals(
        new Point(14, 17, -10),
        ToolMotion.move(handle, current, new Point(25, -99, -15)).orElseThrow());
  }

  @Test
  void clampsExactRoundingAtTheCoordinateLimits() {
    var handle = new Handle(new Name("drag"), List.of(Axis.X), 10);
    var unbounded = new HandlePoint(handle.name(), 0, new Point(0, 0, 0), Optional.empty());
    assertEquals(
        new Point(Long.MAX_VALUE, 0, 0),
        ToolMotion.move(handle, unbounded, new Point(Long.MAX_VALUE, 0, 0)).orElseThrow());
    var current =
        new HandlePoint(
            handle.name(),
            0,
            new Point(0, 0, 0),
            Optional.of(new Range(new Point(-5, 0, 0), new Point(5, 0, 0))));
    assertEquals(
        new Point(5, 0, 0),
        ToolMotion.move(handle, current, new Point(Long.MAX_VALUE, 0, 0)).orElseThrow());
  }

  @Test
  void insertionSnapsMovableAxesAndKeepsTheOthers() {
    var handle = new Handle(new Name("drag"), List.of(Axis.X, Axis.Z), 10);
    assertEquals(
        new Point(-10, 17, Long.MAX_VALUE),
        ToolMotion.insert(handle, new Point(-15, 17, Long.MAX_VALUE)));
    assertEquals(
        new Point(Long.MIN_VALUE, 17, 20),
        ToolMotion.insert(handle, new Point(Long.MIN_VALUE, 17, 15)));
  }
}
