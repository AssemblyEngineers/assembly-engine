package org.assemblyengine.engine.render.raster;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import javax.imageio.ImageIO;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.render.asset.BiomeColors;
import org.assemblyengine.engine.render.asset.CellDrawings;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.assemblyengine.world.snapshot.TiledSnapshot;
import org.junit.jupiter.api.Test;

/// Pins how a scene counts its cells: those with no content in the frame's columns, edges included,
/// apart from the others, and the fallbacks at the plan's cells, its `confirm` cells among them.
class SceneTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  // The scene counts a drawing as a fallback by its flag alone.
  private static final Drawing FALLBACK = new Drawing(List.of(), true);

  // A snapshot of the chunk (0, 0) alone, from y 0 and 16 high, with the runs given.
  private static StoredSnapshot chunkAtOrigin(List<Content> palette, List<SnapshotChunk.Run> runs) {
    var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs);

    return new StoredSnapshot(
        "minecraft:overworld", 1_728_000, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }

  @Test
  void anUnknownCellOnAnEdgeOfTheFramesColumnsIsNotInTheMargin() {
    // Only the chunk (0, 0) is read, all air. The plan's two cells are at (-1, 0, -1) and
    // (16, 0, 16), each in a chunk not read, so the frame's 18 by 18 columns hold 18 * 18 - 16 * 16
    // cells with no content, along each of its four edges. The scene is 34 by 1 by 34 cells.
    var snapshot = chunkAtOrigin(List.of(AIR), List.of(new SnapshotChunk.Run(0, 16 * 256)));
    var units =
        List.of(
            List.of(new Cell(new Position(-1, 0, -1), AIR, AIR)),
            List.of(new Cell(new Position(16, 0, 16), AIR, AIR)));

    Frame frame = Frame.of(units, List.of(), List.of()).orElseThrow();

    Scene scene =
        Scene.build(frame, snapshot, units, List.of(), List.of(), ImageKind.BEFORE, _ -> FALLBACK);

    assertEquals(new Scene.Counts(18 * 18 - 16 * 16, 34 * 34 - 18 * 18, 0, 0), scene.counts());
  }

  @Test
  void aTiledSnapshotGivesTheSceneTheCellsOfEveryTile() {
    // As above, with a second tile of air at the chunk (-1, -1), before the first in key order. Its
    // cell (-1, 0, -1) is in the frame's columns and its 80 other cells of the scene in the margin,
    // so each tile the scene left out would leave more unknown.
    var corner =
        new StoredSnapshot(
            "minecraft:overworld",
            1_728_000,
            0,
            16,
            new Snapshot.Area(-1, -1, 1, 1),
            List.of(
                new SnapshotChunk.Ok(
                    new ChunkPos(-1, -1), List.of(AIR), List.of(new SnapshotChunk.Run(0, 4096)))));
    var origin = chunkAtOrigin(List.of(AIR), List.of(new SnapshotChunk.Run(0, 16 * 256)));
    var snapshot =
        new TiledSnapshot("minecraft:overworld", 1_728_000, 0, 16, List.of(corner, origin));
    var units =
        List.of(
            List.of(new Cell(new Position(-1, 0, -1), AIR, AIR)),
            List.of(new Cell(new Position(16, 0, 16), AIR, AIR)));

    Frame frame = Frame.of(units, List.of(), List.of()).orElseThrow();

    Scene scene =
        Scene.build(frame, snapshot, units, List.of(), List.of(), ImageKind.BEFORE, _ -> FALLBACK);

    assertEquals(
        new Scene.Counts(18 * 18 - 16 * 16 - 1, 34 * 34 - 18 * 18 - 80, 0, 0), scene.counts());
  }

  @Test
  void aConfirmCellKeepsTheSnapshotsContentAndCountsAsAPlanFallback() {
    // The chunk (0, 0) is a floor of stone at y 0, all a fallback here. The plan confirms the
    // stone at (8, 0, 8) and writes nothing, so its frame is that cell and the scene is the 17 by
    // 1 by 17 cells from (0, 0, 0). The 33 at x 16 or z 16 are outside the chunk and not read.
    var snapshot =
        chunkAtOrigin(
            List.of(STONE, AIR),
            List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 15 * 256)));
    List<List<Cell>> units = List.of();
    var confirms = List.of(new PlanReading.Confirm(new Position(8, 0, 8), STONE, "e"));

    Frame frame = Frame.of(units, confirms, List.of()).orElseThrow();

    for (boolean showsPlan : new boolean[] {false, true}) {
      Scene scene =
          Scene.build(
              frame,
              snapshot,
              units,
              confirms,
              List.of(),
              showsPlan ? ImageKind.AFTER : ImageKind.BEFORE,
              _ -> FALLBACK);

      String shown = "showsPlan " + showsPlan;

      // Every cell read is stone and a fallback, and the one at the confirm cell is the plan's.
      assertEquals(new Scene.Counts(0, 33, 16 * 16, 1), scene.counts(), shown);

      int at = 8 * 17 + 8;
      int value = scene.cells()[at];

      assertEquals(Scene.PLAN | Scene.CONFIRM, value & ~Scene.WHAT, shown);
      assertEquals(FALLBACK, scene.drawing(value), shown);
    }
  }

  @Test
  void aConflictCellKeepsTheSnapshotsContentAndCountsAsAPlanFallback() {
    // As the confirm cell above, but the plan's one cell is a conflict at (8, 0, 8), which writes
    // nothing in any image.
    var snapshot =
        chunkAtOrigin(
            List.of(STONE, AIR),
            List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 15 * 256)));
    List<List<Cell>> units = List.of();
    var conflicts = List.of(new Position(8, 0, 8));

    Frame frame = Frame.of(units, List.of(), conflicts).orElseThrow();

    for (boolean showsPlan : new boolean[] {false, true}) {
      Scene scene =
          Scene.build(
              frame,
              snapshot,
              units,
              List.of(),
              conflicts,
              showsPlan ? ImageKind.AFTER : ImageKind.BEFORE,
              _ -> FALLBACK);

      String shown = "showsPlan " + showsPlan;

      assertEquals(new Scene.Counts(0, 33, 16 * 16, 1), scene.counts(), shown);

      int value = scene.cells()[8 * 17 + 8];

      assertEquals(Scene.PLAN | Scene.CONFLICT, value & ~Scene.WHAT, shown);
      assertEquals(FALLBACK, scene.drawing(value), shown);
    }
  }

  @Test
  void plannedWritesUseSnapshotBiomeColorsInAfterAndChange() throws IOException {
    var grass = new Content.Plain("minecraft:grass_block", Map.of());
    var upper = new Content.Plain("minecraft:tall_grass", Map.of("half", "upper"));
    var biomes =
        new Biomes(
            List.of("x:lower", "x:upper"),
            List.of(new SnapshotChunk.Run(0, 16), new SnapshotChunk.Run(1, 48)));
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(grass), List.of(new SnapshotChunk.Run(0, 4096)), biomes);
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld", 1, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    var units =
        List.of(
            List.of(
                new Cell(new Position(8, 4, 8), grass, grass),
                new Cell(new Position(9, 4, 8), grass, upper)));
    var confirms = List.of(new PlanReading.Confirm(new Position(10, 4, 8), grass, "e"));
    var conflicts = List.of(new Position(11, 4, 8));
    Frame frame = Frame.of(units, confirms, conflicts).orElseThrow();

    var colormap = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
    var mapPng = new ByteArrayOutputStream();
    ImageIO.write(colormap, "png", mapPng);
    var colors =
        BiomeColors.of(
            Map.of(
                "x:lower",
                    new BiomeColors.Entry(
                        0, 0, 0, "none", OptionalInt.of(0x123456), OptionalInt.empty()),
                "x:upper",
                    new BiomeColors.Entry(
                        0, 0, 0, "none", OptionalInt.of(0xABCDEF), OptionalInt.empty())),
            Map.of("assets/minecraft/textures/colormap/grass.png", mapPng.toByteArray()));
    var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
    image.setRGB(0, 0, 0xFFFFFFFF);
    var png = new ByteArrayOutputStream();
    ImageIO.write(image, "png", png);
    byte[] state =
        "{\"variants\":{\"\":{\"model\":\"fixture:block/tinted\"}}}"
            .getBytes(StandardCharsets.UTF_8);
    byte[] model =
        "{\"textures\":{\"t\":\"fixture:block/t\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{\"up\":{\"texture\":\"#t\",\"tintindex\":0}}}]}"
            .getBytes(StandardCharsets.UTF_8);
    var looks =
        new CellDrawings(
            Map.of(
                "assets/minecraft/blockstates/grass_block.json", state,
                "assets/minecraft/blockstates/tall_grass.json", state,
                "assets/fixture/models/block/tinted.json", model,
                "assets/fixture/textures/block/t.png", png.toByteArray()),
            colors);

    for (ImageKind kind : List.of(ImageKind.AFTER, ImageKind.CHANGE)) {
      Scene scene = Scene.build(frame, snapshot, units, confirms, conflicts, kind, looks);
      for (int x = 8; x <= 11; x++) {
        int index = (4 * scene.sizeZ() + 8) * scene.sizeX() + x;
        int pixel = scene.drawing(scene.cells()[index]).quads().getFirst().texture().pixel(0, 0);
        assertEquals(x == 9 ? 0xFF123456 : 0xFFABCDEF, pixel, kind + " x=" + x);
      }
    }
  }
}
