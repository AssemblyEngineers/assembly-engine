package org.assemblyengine.engine.render.raster;

import static org.assemblyengine.engine.render.raster.TinyScene.AIR;
import static org.assemblyengine.engine.render.raster.TinyScene.LAYER;
import static org.assemblyengine.engine.render.raster.TinyScene.around;
import static org.assemblyengine.engine.render.raster.TinyScene.pixel;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.Test;

/// Pins what a moved camera shows of a house with a tree between it and the default `iso` eye,
/// which is the case a reviewer moves the camera for.
class RasterizerCameraTest {
  private static final Content HOUSE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content TREE = new Content.Plain("minecraft:oak_leaves", Map.of());
  private static final int RED = 0xFF0000;
  private static final int GREEN = 0x00FF00;
  private static final Drawing HOUSE_CUBE = TinyScene.solidCube(RED);
  private static final Drawing TREE_CUBE = TinyScene.solidCube(GREEN);

  // A chunk of 16 layers from y 0 with a slab of house at y 0 from x and z 6 to 10, and a tree of
  // one cell at (9, 2, 9), which stands between the house's center and an eye in the south-east.
  private static SnapshotChunk houseAndTree() {
    int[] palette = new int[16 * LAYER];
    for (int z = 6; z <= 10; z++) {
      for (int x = 6; x <= 10; x++) {
        palette[z * 16 + x] = 1;
      }
    }
    palette[2 * LAYER + 9 * 16 + 9] = 2;

    var runs = new ArrayList<SnapshotChunk.Run>();
    int start = 0;
    for (int index = 1; index <= palette.length; index++) {
      if (index == palette.length || palette[index] != palette[start]) {
        runs.add(new SnapshotChunk.Run(palette[start], index - start));
        start = index;
      }
    }

    return new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(AIR, HOUSE, TREE), runs);
  }

  private static Drawing drawing(Content content) {
    return content.equals(TREE) ? TREE_CUBE : HOUSE_CUBE;
  }

  private static List<List<Cell>> units() {
    return List.of(
        List.of(new Cell(new Position(0, 0, 0), AIR, AIR)),
        List.of(new Cell(new Position(16, 3, 16), AIR, AIR)));
  }

  private static byte[] draw(RenderCamera camera) {
    var snapshot = around(houseAndTree());
    Frame frame = Frame.of(units(), List.of(), List.of()).orElseThrow();
    Scene scene =
        Scene.build(
            frame,
            snapshot,
            units(),
            List.of(),
            List.of(),
            ImageKind.BEFORE,
            RasterizerCameraTest::drawing);
    return Rasterizer.draw(scene, Pose.of(View.ISO, frame, camera), ImageKind.BEFORE);
  }

  private static boolean isRed(int rgb) {
    return ((rgb >> 16) & 0xFF) > 0x80 && ((rgb >> 8) & 0xFF) < 0x40;
  }

  private static boolean isGreen(int rgb) {
    return ((rgb >> 8) & 0xFF) > 0x80 && ((rgb >> 16) & 0xFF) < 0x40;
  }

  @Test
  void theDefaultCameraSeesTheTreeAtTheCenter() {
    assertTrue(isGreen(pixel(draw(RenderCamera.DEFAULT), 800, 450)));
  }

  @Test
  void anOrbitOfHalfATurnSeesTheHouseAtTheCenter() {
    assertTrue(isRed(pixel(draw(new RenderCamera(180, 0, 100, 0, 0, 0)), 800, 450)));
  }

  @Test
  void aCloseEyeBetweenTheTreeAndTheHouseSeesTheHouse() {
    assertTrue(isRed(pixel(draw(new RenderCamera(0, 0, 2, 0, 0, 0)), 800, 450)));
  }

  @Test
  void anEyeInsideATreeDrawsTwiceToTheSameBytes() {
    var camera = new RenderCamera(0, 0, 6, 0, 0, 0);

    assertArrayEquals(draw(camera), draw(camera));
  }
}
