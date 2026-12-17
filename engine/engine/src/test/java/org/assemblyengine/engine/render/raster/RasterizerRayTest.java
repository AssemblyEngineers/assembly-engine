package org.assemblyengine.engine.render.raster;

import static org.assemblyengine.engine.render.raster.TinyScene.AIR;
import static org.assemblyengine.engine.render.raster.TinyScene.FALLBACK_COLOR;
import static org.assemblyengine.engine.render.raster.TinyScene.air;
import static org.assemblyengine.engine.render.raster.TinyScene.around;
import static org.assemblyengine.engine.render.raster.TinyScene.blockAt;
import static org.assemblyengine.engine.render.raster.TinyScene.pixel;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins surface selection and tint composition through the full rasterizer.
class RasterizerRayTest {
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content OVERLAY = new Content.Plain("minecraft:grass_block", Map.of());
  private static final Drawing CUBE = TinyScene.fallbackCube();
  private static final int CENTER = 8 * 16 + 8;

  @Test
  void theFirstCellTouchedAtACornerCanShowItsFace() {
    StoredSnapshot snapshot = around(blockAt(STONE, 0, 0, CENTER + 16));
    var frame = new Frame(new Position(8, 0, 8), new Position(9, 1, 9));
    Scene scene =
        Scene.build(frame, snapshot, List.of(), List.of(), List.of(), ImageKind.BEFORE, _ -> CUBE);
    var still = new Pose.Vec(0, 0, 0);
    var pose = new Pose(new Pose.Vec(8.5, 0.5, 8.5), new Pose.Vec(1, 1, 1), still, still, 1);

    byte[] rows = Rasterizer.draw(scene, pose, ImageKind.BEFORE);

    // Z steps first at (9, 1, 9), visiting the stone at (8, 0, 9) for that point alone.
    // The ray can see the stone's north face at its upper east corner.
    assertEquals(0xCC00CC, pixel(rows, 800, 450));
  }

  @Test
  void aClearTexelLetsTheRayReachTheNextCellAndAnOpaqueTieUsesTheLaterQuad() {
    StoredSnapshot snapshot = around(blockAt(STONE, 0, 0, CENTER));
    var frame = new Frame(new Position(8, 0, 8), new Position(8, 1, 8));
    var units = List.of(List.of(new Cell(new Position(8, 1, 8), AIR, OVERLAY)));
    Drawing overlay =
        new Drawing(
            List.of(
                top(0.75, 0x7FFF0000, 0x80FF0000),
                top(0.75, 0x7F00FF00, 0x8000FF00),
                top(0.25, 0x7FFFFFFF, 0xFFFFFFFF)),
            false);
    Scene scene =
        Scene.build(
            frame,
            snapshot,
            units,
            List.of(),
            List.of(),
            ImageKind.AFTER,
            content -> content.equals(OVERLAY) ? overlay : CUBE);

    Pose pose = poseWithIdenticalRows(3, 0, 0.125);
    byte[] rows = Rasterizer.draw(scene, pose, ImageKind.AFTER);

    // Both rays pass through the upper cell. At alpha 127 the stone below shows through.
    // At alpha 128 the green wins its tie with the red and hides the white below it.
    assertEquals(FALLBACK_COLOR, pixel(rows, 798, 450));
    assertEquals(0x00FF00, pixel(rows, 801, 450));
  }

  @Test
  void emptyPlanCellsTintFromFarToNearAndTheNextRayStartsWithoutTints() {
    var frame = new Frame(new Position(8, 0, 8), new Position(9, 2, 8));
    var clear = List.of(new Cell(new Position(8, 2, 8), AIR, AIR));
    var confirms = List.of(new PlanReading.Confirm(new Position(8, 1, 8), AIR, "e"));
    StoredSnapshot snapshot = around(air(0, 0));
    var floor = List.of(new Cell(new Position(8, 0, 8), AIR, STONE));
    Scene scene =
        Scene.build(
            frame,
            snapshot,
            List.of(clear, floor),
            confirms,
            List.of(),
            ImageKind.CHANGE,
            _ -> CUBE);

    Pose pose = poseWithIdenticalRows(4, -0.375, 0.75);
    byte[] rows = Rasterizer.draw(scene, pose, ImageKind.CHANGE);

    // The ray at column 800 crosses all three plan cells. Its magenta floor is tinted green
    // (AD51C1), then orange (CD6A73), then green again (8F916D).
    assertEquals(0x8F916D, pixel(rows, 800, 450));
    // The next ray has left column x = 8 before entering the scene.
    assertEquals(0x78A7FF, pixel(rows, 801, 450));
  }

  // Identical rows let the tests choose exact ray coordinates with a column number alone.
  private static Pose poseWithIdenticalRows(double height, double forwardX, double stepX) {
    return new Pose(
        new Pose.Vec(8.5, height, 8.5),
        new Pose.Vec(forwardX, -1, 0),
        new Pose.Vec(0, 0, 0),
        new Pose.Vec(stepX, 0, 0),
        1);
  }

  private static Drawing.Quad top(double height, int left, int right) {
    var across = new Drawing.Affine(1, 0, 0, 0);
    var down = new Drawing.Affine(0, 0, 1, 0);
    return new Drawing.Quad(
        Face.UP,
        false,
        Face.UP.direction(),
        height,
        across,
        down,
        across,
        down,
        new Texture(2, 1, new int[] {left, right}));
  }
}
