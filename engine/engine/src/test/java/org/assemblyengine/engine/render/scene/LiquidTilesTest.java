package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins which cells hold a liquid and how a liquid is culled against its neighbors in a tile, with
/// blocks of a small archive: a plate that covers only the down side of its cell, and a top slab
/// whose one element does not span its cell.
class LiquidTilesTest {
  private static final int WORLD = 0;
  private static final int Y = 70;
  // The up quad of a water source, 57 of 64 units up its cell, and the top of a whole cell.
  private static final String SOURCE_TOP = "y" + (64 * Y + 57);
  private static final String CELL_TOP = "y" + (64 * Y + 64);
  private static final Content WATER = new Content.Plain("minecraft:water", Map.of());

  private static Map<String, byte[]> archive() {
    var entries = new LinkedHashMap<String, byte[]>();
    entries.put("assets/test/blockstates/plate.json", utf8(state("plate")));
    entries.put(
        "assets/test/models/plate.json",
        utf8(model("[0,0,0]", "[16,0,16]", "{\"down\":{\"texture\":\"test:z\"}}")));
    entries.put("assets/test/blockstates/slab.json", utf8(state("slab")));
    entries.put(
        "assets/test/models/slab.json",
        utf8(
            model(
                "[0,8,0]", "[16,16,16]", "{\"up\":{\"texture\":\"test:z\",\"cullface\":\"up\"}}")));
    entries.put("assets/test/textures/z.png", new byte[] {1});
    return entries;
  }

  private static String state(String model) {
    return "{\"variants\":{\"\":{\"model\":\"test:" + model + "\"}}}";
  }

  private static String model(String from, String to, String faces) {
    return "{\"elements\":[{\"from\":" + from + ",\"to\":" + to + ",\"faces\":" + faces + "}]}";
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// A layer of the items given by cell.
  private record Cells(Map<List<Integer>, SceneItem> items) implements SceneLayer {
    @Override
    public Optional<SceneItem> at(int x, int y, int z) {
      return Optional.ofNullable(items.get(List.of(x, y, z)));
    }

    @Override
    public void cells(int tx, int tz, Visitor visitor) {
      items.forEach((cell, item) -> visitor.visit(cell.get(0), cell.get(1), cell.get(2), item));
    }
  }

  private static Cells column(Content below, Content above) {
    var items = new LinkedHashMap<List<Integer>, SceneItem>();
    items.put(List.of(5, Y, 5), new SceneItem.Block(below, WORLD));
    items.put(List.of(5, Y + 1, 5), new SceneItem.Block(above, WORLD));
    return new Cells(items);
  }

  private static TileQuads.Built build(Cells layer, SceneDetail detail) {
    var tiles = new SceneTiles(new SceneDrawings(archive()));
    return assertInstanceOf(TileQuads.Built.class, tiles.build(layer, 0, 0, detail));
  }

  /// The plane of each translucent quad, such as `y4544`, that lies flat across y.
  private static List<String> waterPlanes(TileQuads.Built tile) {
    var planes = new ArrayList<String>();
    for (int quad = 0; quad < tile.count(); quad++) {
      boolean flat = true;
      for (int k = 1; k < 4; k++) {
        flat &= tile.vertex(quad, 5 * k + 1) == tile.vertex(quad, 1);
      }
      if (flat && tile.translucent(quad) == 1) {
        planes.add("y" + tile.vertex(quad, 1));
      }
    }
    return planes;
  }

  @Test
  void aBlockOfWaterThatTheGameFillsHoldsTheWaterOfTheCellBelowIt() {
    for (String block : List.of("kelp", "kelp_plant", "seagrass", "tall_seagrass")) {
      Cells layer = column(WATER, new Content.Plain("minecraft:" + block, Map.of()));

      List<String> planes = waterPlanes(build(layer, SceneDetail.EVERY_QUAD));

      // The cell above holds the same water, so the source below it is a whole cell with no top.
      assertTrue(!planes.contains(SOURCE_TOP) && !planes.contains(CELL_TOP), block + " " + planes);
    }
  }

  @Test
  void aBlockWhoseWaterloggedIsNotTrueHoldsNoWater() {
    for (String value : List.of("yes", "false", "truee")) {
      Cells layer = column(WATER, new Content.Plain("test:plate", Map.of("waterlogged", value)));

      List<String> planes = waterPlanes(build(layer, SceneDetail.EVERY_QUAD));

      assertEquals(1, planes.stream().filter(SOURCE_TOP::equals).count(), value + " " + planes);
    }
  }

  @Test
  void aBlockWhoseWaterloggedIsTrueHoldsWater() {
    Cells layer = column(WATER, new Content.Plain("test:plate", Map.of("waterlogged", "true")));

    List<String> planes = waterPlanes(build(layer, SceneDetail.EVERY_QUAD));

    assertTrue(!planes.contains(SOURCE_TOP) && !planes.contains(CELL_TOP), planes.toString());
  }

  @Test
  void waterOverATopSlabDrawsItsBottomAtDetailOneWhereTheSlabIsDrawnNoMore() {
    Cells layer = column(new Content.Plain("test:slab", Map.of()), WATER);
    String bottom = "y" + (64 * (Y + 1));

    // At detail 0 the slab's up face covers its side and hides the water's bottom. At detail 1 the
    // slab keeps no quad, since its element does not span its cell, so it hides nothing.
    assertTrue(!waterPlanes(build(layer, SceneDetail.EVERY_QUAD)).contains(bottom));
    assertTrue(waterPlanes(build(layer, SceneDetail.CUBE_LIKE)).contains(bottom));
  }
}
