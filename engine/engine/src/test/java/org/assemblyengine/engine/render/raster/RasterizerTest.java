package org.assemblyengine.engine.render.raster;

import static org.assemblyengine.engine.render.raster.TinyScene.AIR;
import static org.assemblyengine.engine.render.raster.TinyScene.LAYER;
import static org.assemblyengine.engine.render.raster.TinyScene.NORTH_EAST;
import static org.assemblyengine.engine.render.raster.TinyScene.TICK;
import static org.assemblyengine.engine.render.raster.TinyScene.air;
import static org.assemblyengine.engine.render.raster.TinyScene.around;
import static org.assemblyengine.engine.render.raster.TinyScene.blockAt;
import static org.assemblyengine.engine.render.raster.TinyScene.corners;
import static org.assemblyengine.engine.render.raster.TinyScene.pixel;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins what a pixel shows: the pose of each view, which way the image faces, the fallback color
/// and the light on each face, the color of cells without content, and the tints. The scenes are
/// small stored snapshots built here, since the fixtures' own scene has one color of surface.
class RasterizerTest {
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final int SKY = 0x78A7FF;
  private static final int FALLBACK = TinyScene.FALLBACK_COLOR;
  private static final Drawing CUBE = TinyScene.fallbackCube();

  // A chunk of 16 layers from y 0 that is air but for one stone at the cell index given.
  private static SnapshotChunk stoneAt(int cx, int cz, int index) {
    return blockAt(STONE, cx, cz, index);
  }

  // The scene of an image where every cell with content is a fallback, as an archive with no assets
  // draws it.
  private static Scene fallbackScene(
      Frame frame, StoredSnapshot snapshot, List<List<Cell>> units, ImageKind image) {
    return Scene.build(frame, snapshot, units, List.of(), List.of(), image, _ -> CUBE);
  }

  private static byte[] draw(
      StoredSnapshot snapshot, List<List<Cell>> units, View view, ImageKind image) {
    return TinyScene.draw(snapshot, units, view, image, _ -> CUBE);
  }

  @Test
  void topLooksDownWithNorthAtTheTopAndEastAtTheRight() {
    byte[] rows = draw(around(stoneAt(0, 0, NORTH_EAST)), corners(), View.TOP, ImageKind.BEFORE);

    // The stone's top face centers at (12.5, 1, 2.5), 4.5 east and 5.5 north of the frame's center
    // (8, 0.5, 8), at 19.24 from the eye. A pixel is 0.0299 cells wide there, so the face is at
    // pixel (950, 266).
    assertEquals(FALLBACK, pixel(rows, 950, 266));
    assertEquals(SKY, pixel(rows, 650, 266));
    assertEquals(SKY, pixel(rows, 950, 634));
    assertEquals(SKY, pixel(rows, 800, 450));
  }

  @Test
  void isoLooksDownFromTheSouthEastWithNorthWestAtTheTop() {
    byte[] rows = draw(around(stoneAt(0, 0, NORTH_EAST)), corners(), View.ISO, ImageKind.BEFORE);

    // The same face is 7.07 to the right of the center along north-east and 0.82 above it, at 20.03
    // from the eye, which is pixel (1027, 424).
    assertEquals(FALLBACK, pixel(rows, 1027, 424));
    assertEquals(SKY, pixel(rows, 573, 424));
    assertEquals(SKY, pixel(rows, 1027, 476));
  }

  @Test
  void theViewsHaveTheEyesAndDirectionsOfTheContract() {
    var frame = new Frame(new Position(0, 0, 0), new Position(15, 0, 15));
    double reach = Math.sqrt(16 * 16 + 1 + 16 * 16) / (2 * Math.sin(Math.toRadians(35)));

    Pose top = Pose.of(View.TOP, frame);
    Pose iso = Pose.of(View.ISO, frame);

    assertEquals(new Pose.Vec(8, 0.5 + reach, 8), top.eye());
    assertEquals(new Pose.Vec(1, 0, 0), top.right());

    assertEquals(0.5 + reach / Math.sqrt(3), iso.eye().y(), 1e-9);
    assertEquals(8 + reach / Math.sqrt(3), iso.eye().x(), 1e-9);
    assertEquals(8 + reach / Math.sqrt(3), iso.eye().z(), 1e-9);
    assertEquals(1 / Math.sqrt(2), iso.right().x(), 1e-9);
    assertEquals(0, iso.right().y(), 1e-9);
    assertEquals(-1 / Math.sqrt(2), iso.right().z(), 1e-9);
    assertEquals(450 / Math.tan(Math.toRadians(35)), iso.focal(), 1e-9);
  }

  @Test
  void aSideFaceShowsTheFallbackInTheShareOfLightItsDirectionGets() {
    byte[] rows = draw(around(stoneAt(0, 0, NORTH_EAST)), corners(), View.ISO, ImageKind.BEFORE);

    // Looking from the south-east, the lit sides of the cube are its south face and its east face,
    // below the top face: FF00FF at 80 percent and at 60 percent, rounded down in each channel.
    Set<Integer> seen = new TreeSet<>();

    for (int y = 380; y < 470; y++) {
      for (int x = 990; x < 1070; x++) {
        seen.add(pixel(rows, x, y));
      }
    }

    assertEquals(Set.of(SKY, FALLBACK, 0xCC00CC, 0x990099), seen);
  }

  @Test
  void theSouthFaceGets80PercentAndTheEastFaceGets60Percent() {
    byte[] rows = draw(around(stoneAt(0, 0, NORTH_EAST)), corners(), View.ISO, ImageKind.BEFORE);

    // The top face's center is pixel (1027, 424) and the cube is 32.1 pixels per cell there. The
    // south face's center is 0.35 cells left of it and 0.61 below, and the east face's the same
    // right of it, so the south face is the one on the left.
    assertEquals(FALLBACK, pixel(rows, 1027, 424));
    assertEquals(0xCC00CC, pixel(rows, 1016, 444));
    assertEquals(0x990099, pixel(rows, 1038, 444));
  }

  // A snapshot of the 3 by 3 chunks around the origin, all air, whose cells start at y 64.
  private static StoredSnapshot airFrom64() {
    var chunks = new ArrayList<SnapshotChunk>();

    for (int cz = -1; cz <= 1; cz++) {
      for (int cx = -1; cx <= 1; cx++) {
        chunks.add(air(cx, cz));
      }
    }

    return new StoredSnapshot(
        "minecraft:overworld", TICK, 64, 16, new Snapshot.Area(-1, -1, 3, 3), chunks);
  }

  @Test
  void aCellHigherThanTheOnesBeforeItIsInTheFrameAndDrawn() {
    // The highest cell is first, so a frame that took its top from the last cell would stop at 64
    // and leave the cell at 70 out of the scene.
    var units = List.of(cell(8, 70, 8, STONE), cell(0, 64, 0, AIR), cell(15, 64, 15, AIR));

    Frame frame = Frame.of(units, List.of(), List.of()).orElseThrow();
    Scene scene = fallbackScene(frame, airFrom64(), units, ImageKind.AFTER);

    byte[] rows = Rasterizer.draw(scene, Pose.of(View.TOP, frame), ImageKind.AFTER);

    assertEquals(new Frame(new Position(0, 64, 0), new Position(15, 70, 15)), frame);
    assertEquals(new Scene.Counts(0, 0, 1, 1), scene.counts());
    assertEquals(FALLBACK, pixel(rows, 800, 450));
  }

  @Test
  void cellsWithoutContentShowCyanBehindWhatIsDrawnAndAreCounted() {
    // Only the chunk (0, 0) is read: everything else in the scene has no content.
    StoredSnapshot snapshot =
        new StoredSnapshot(
            "minecraft:overworld",
            TICK,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(stoneAt(0, 0, NORTH_EAST)));

    Frame frame = Frame.of(corners(), List.of(), List.of()).orElseThrow();
    Scene scene = fallbackScene(frame, snapshot, corners(), ImageKind.BEFORE);

    byte[] rows = Rasterizer.draw(scene, Pose.of(View.TOP, frame), ImageKind.BEFORE);

    // The scene is 32 by 1 by 32 cells and the columns of the frame are all read.
    assertEquals(new Scene.Counts(0, 32 * 32 - 16 * 16, 1, 0), scene.counts());

    // The cell (-5, 0, 8) has no content: a ray down through it meets nothing drawn, and shows
    // 00FFFF unshaded. Its top face center is at pixel (382, 466).
    assertEquals(0x00FFFF, pixel(rows, 382, 466));

    // The stone in front of unknown cells is drawn, not hidden by them.
    assertEquals(FALLBACK, pixel(rows, 950, 266));

    // Inside the read chunk a ray that meets nothing shows the sky.
    assertEquals(SKY, pixel(rows, 800, 450));
  }

  // The chunk (0, 0) with a floor of stone at y 0 and air above it.
  private static StoredSnapshot floorOfStone() {
    var floor =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(STONE, AIR),
            List.of(new SnapshotChunk.Run(0, LAYER), new SnapshotChunk.Run(1, 15 * LAYER)));

    return around(floor);
  }

  // A plan cell that sets a position to a content, expecting what it holds.
  private static List<Cell> cell(int x, int y, int z, Content to) {
    return List.of(new Cell(new Position(x, y, z), AIR, to));
  }

  @Test
  void aCellOfThePlanDrawnAsNothingIsAUnitCubeOfItsTintOverWhatIsBehindIt() {
    // The plan clears (8, 1, 8), above the floor, and two corners that frame the plan at y 1.
    var units = List.of(cell(0, 1, 0, AIR), cell(8, 1, 8, AIR), cell(15, 1, 15, AIR));

    byte[] change = draw(floorOfStone(), units, View.TOP, ImageKind.CHANGE);
    byte[] after = draw(floorOfStone(), units, View.TOP, ImageKind.AFTER);
    byte[] before = draw(floorOfStone(), units, View.TOP, ImageKind.BEFORE);

    // The center pixel looks down through (8, 1, 8) at the floor's stone, FF00FF. Under the green
    // tint that is 60 * FF + 40 * 33 over 100 = AD, 60 * 00 + 40 * CC = 51 and 60 * FF + 40 * 66 =
    // C1. An image with no tint shows the fallback itself.
    assertEquals(0xAD51C1, pixel(change, 800, 450));

    assertEquals(FALLBACK, pixel(after, 800, 450));
    assertEquals(FALLBACK, pixel(before, 800, 450));
  }

  @Test
  void aCellOfThePlanDrawnFromContentIsTintedOnItsSurface() {
    // The plan sets the floor's stone at (8, 0, 8) to stone, with two corners that frame the plan.
    var units = List.of(cell(0, 0, 0, STONE), cell(8, 0, 8, STONE), cell(15, 0, 15, STONE));

    byte[] change = draw(floorOfStone(), units, View.TOP, ImageKind.CHANGE);

    assertEquals(0xAD51C1, pixel(change, 800, 450));

    // The floor at (12, 0, 12) is not a cell of the plan, so it is not tinted.
    assertEquals(FALLBACK, pixel(change, 800 + 5 * 33, 450 + 5 * 33));
  }

  // A confirm cell of the plan at a position, expecting what it holds.
  private static PlanReading.Confirm confirm(int x, int y, int z, Content from) {
    return new PlanReading.Confirm(new Position(x, y, z), from, "e");
  }

  @Test
  void aConfirmCellDrawnFromContentKeepsItAndIsTintedOrangeOnItsSurface() {
    // The plan confirms the floor's stone at (8, 0, 8) and writes two corners that frame it.
    var units = List.of(cell(0, 0, 0, STONE), cell(15, 0, 15, STONE));
    var confirms = List.of(confirm(8, 0, 8, STONE));

    byte[] change = drawConfirming(units, confirms, ImageKind.CHANGE);
    byte[] after = drawConfirming(units, confirms, ImageKind.AFTER);
    byte[] before = drawConfirming(units, confirms, ImageKind.BEFORE);

    // FF00FF under the orange tint is 60 * FF + 40 * FF over 100 = FF, 60 * 00 + 40 * 91 = 3A and
    // 60 * FF + 40 * 00 = 99. The images with no tint show the stored snapshot's stone, which a
    // confirm cell keeps in every kind.
    assertEquals(0xFF3A99, pixel(change, 800, 450));
    assertEquals(FALLBACK, pixel(after, 800, 450));
    assertEquals(FALLBACK, pixel(before, 800, 450));

    // The floor at (12, 0, 12) is no cell of the plan, so it is not tinted.
    assertEquals(FALLBACK, pixel(change, 800 + 5 * 33, 450 + 5 * 33));
  }

  @Test
  void aConfirmCellDrawnAsNothingIsAUnitCubeOfTheOrangeTint() {
    // The plan confirms the air at (8, 1, 8), above the floor, with two corners that frame it.
    var units = List.of(cell(0, 1, 0, AIR), cell(15, 1, 15, AIR));
    var confirms = List.of(confirm(8, 1, 8, AIR));

    byte[] change = drawConfirming(units, confirms, ImageKind.CHANGE);

    // The ray down through (8, 1, 8) passes the orange cube and meets the floor's stone, FF00FF,
    // which the cube tints as the surface tint does.
    assertEquals(0xFF3A99, pixel(change, 800, 450));
  }

  @Test
  void aConflictCellKeepsTheSnapshotsContentAndIsTintedRedOnItsSurface() {
    // The plan has a conflict at the floor's stone at (8, 0, 8), between two corners that frame
    // it, and a confirm cell at (12, 0, 12), so the two kinds' tints are told apart.
    var units = List.of(cell(0, 0, 0, STONE), cell(15, 0, 15, STONE));
    var confirms = List.of(confirm(12, 0, 12, STONE));
    var conflicts = List.of(new Position(8, 0, 8));

    byte[] change = drawWith(units, confirms, conflicts, ImageKind.CHANGE);
    byte[] after = drawWith(units, confirms, conflicts, ImageKind.AFTER);

    // FF00FF under the red tint is 60 * FF + 40 * E5 over 100 = F4, 60 * 00 + 40 * 39 = 16 and
    // 60 * FF + 40 * 35 = AE. A conflict writes nothing, so `after` shows the stored snapshot's
    // stone there untinted.
    assertEquals(0xF416AE, pixel(change, 800, 450));
    assertEquals(FALLBACK, pixel(after, 800, 450));
    assertEquals(0xFF3A99, pixel(change, 800 + 5 * 33, 450 + 5 * 33));
  }

  private static byte[] drawConfirming(
      List<List<Cell>> units, List<PlanReading.Confirm> confirms, ImageKind image) {
    return drawWith(units, confirms, List.of(), image);
  }

  private static byte[] drawWith(
      List<List<Cell>> units,
      List<PlanReading.Confirm> confirms,
      List<Position> conflicts,
      ImageKind image) {
    return TinyScene.draw(floorOfStone(), units, confirms, conflicts, View.TOP, image, _ -> CUBE);
  }
}
