package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins how the quads of a scene tile are put together from a layer: a face a neighbor covers is
/// left out, in the tile's columns or past them, a flat cube hides nothing, every corner is moved
/// to its cell, the textures are listed once in code point order, each quad carries its cell's
/// mark, and a model number out of range in a cell the tile reads refuses the tile.
class SceneTilesTest {
  private static final int WORLD = 0;
  private static final int CLEAR_TINT = 0x33CC66;
  private static final Content STONE = new Content.Plain("test:stone", Map.of());
  private static final Content ANDESITE = new Content.Plain("test:andesite", Map.of());
  private static final Content OVER = new Content.Plain("test:over", Map.of());

  /// An archive of three cubes: stone and andesite, textured `test:z` and `test:a`, and one whose
  /// east face has a `uv` out of range, and of a plate for each side that covers that side of its
  /// cell and no other. Their textures are not PNG files, so they are opaque.
  private static Map<String, byte[]> archive() {
    var entries = new LinkedHashMap<String, byte[]>();
    block(entries, "stone", "test:z", "");
    block(entries, "andesite", "test:a", "");
    block(entries, "over", "test:z", ",\"uv\":[0,0,16,1e7]");
    for (Face side : Face.values()) {
      String name = side.name().toLowerCase(Locale.ROOT);
      String state = "{\"variants\":{\"\":{\"model\":\"test:plate_" + name + "\"}}}";
      entries.put("assets/test/blockstates/plate_" + name + ".json", utf8(state));
      entries.put("assets/test/models/plate_" + name + ".json", utf8(plate(side)));
    }
    entries.put("assets/test/textures/z.png", new byte[] {1});
    entries.put("assets/test/textures/a.png", new byte[] {1});
    return entries;
  }

  /// A model of one face on a side of the cell, with no `cullface`.
  private static String plate(Face side) {
    String box =
        switch (side) {
          case DOWN -> "\"from\":[0,0,0],\"to\":[16,0,16]";
          case UP -> "\"from\":[0,16,0],\"to\":[16,16,16]";
          case NORTH -> "\"from\":[0,0,0],\"to\":[16,16,0]";
          case SOUTH -> "\"from\":[0,0,16],\"to\":[16,16,16]";
          case WEST -> "\"from\":[0,0,0],\"to\":[0,16,16]";
          case EAST -> "\"from\":[16,0,0],\"to\":[16,16,16]";
        };
    String name = side.name().toLowerCase(Locale.ROOT);
    return "{\"elements\":[{" + box + ",\"faces\":{\"" + name + "\":{\"texture\":\"test:z\"}}}]}";
  }

  private static SceneItem plateOn(Face side) {
    String name = side.name().toLowerCase(Locale.ROOT);
    return block(new Content.Plain("test:plate_" + name, Map.of()));
  }

  private static void block(Map<String, byte[]> entries, String name, String texture, String uv) {
    String state = "{\"variants\":{\"\":{\"model\":\"test:" + name + "\"}}}";
    entries.put("assets/test/blockstates/" + name + ".json", utf8(state));
    entries.put("assets/test/models/" + name + ".json", utf8(cube(texture, uv)));
  }

  /// A cube each face of which is hidden against its own side, the east one with these members
  /// added.
  private static String cube(String texture, String east) {
    return "{\"textures\":{\"t\":\""
        + texture
        + "\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
        + "\"down\":{\"texture\":\"#t\",\"cullface\":\"down\"},"
        + "\"up\":{\"texture\":\"#t\",\"cullface\":\"up\"},"
        + "\"north\":{\"texture\":\"#t\",\"cullface\":\"north\"},"
        + "\"south\":{\"texture\":\"#t\",\"cullface\":\"south\"},"
        + "\"west\":{\"texture\":\"#t\",\"cullface\":\"west\"},"
        + "\"east\":{\"texture\":\"#t\",\"cullface\":\"east\""
        + east
        + "}}}]}";
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// A layer of the items given by cell, visited in ascending y, then z, then x.
  private record Cells(Map<List<Integer>, SceneItem> items) implements SceneLayer {
    @Override
    public Optional<SceneItem> at(int x, int y, int z) {
      return Optional.ofNullable(items.get(List.of(x, y, z)));
    }

    @Override
    public void cells(int tx, int tz, Visitor visitor) {
      var ordered =
          new TreeMap<List<Integer>, SceneItem>(
              Comparator.<List<Integer>>comparingInt(cell -> cell.get(1))
                  .thenComparingInt(cell -> cell.get(2))
                  .thenComparingInt(cell -> cell.get(0)));
      items.forEach((cell, item) -> {
        if (Math.floorDiv(cell.get(0), 64) == tx && Math.floorDiv(cell.get(2), 64) == tz) {
          ordered.put(cell, item);
        }
      });
      ordered.forEach((cell, item) -> visitor.visit(cell.get(0), cell.get(1), cell.get(2), item));
    }
  }

  /// A layer of a stone or other item at each cell given as `x, y, z`.
  private static Cells cells(Object... cellsAndItems) {
    var items = new LinkedHashMap<List<Integer>, SceneItem>();
    for (int i = 0; i < cellsAndItems.length; i += 2) {
      var cell = (int[]) cellsAndItems[i];
      items.put(List.of(cell[0], cell[1], cell[2]), (SceneItem) cellsAndItems[i + 1]);
    }
    return new Cells(items);
  }

  private static int[] at(int x, int y, int z) {
    return new int[] {x, y, z};
  }

  private static SceneItem block(Content content) {
    return new SceneItem.Block(content, WORLD);
  }

  private static TileQuads build(Cells layer, int tx, int tz) {
    return new SceneTiles(new SceneDrawings(archive()))
        .build(layer, tx, tz, SceneDetail.EVERY_QUAD);
  }

  private static TileQuads.Built built(Cells layer, int tx, int tz) {
    return assertInstanceOf(TileQuads.Built.class, build(layer, tx, tz));
  }

  private static void refused(Cells layer, String why) {
    var refused = assertInstanceOf(TileQuads.Refused.class, build(layer, 0, 0), why);
    assertEquals(TileQuads.Refusal.MODEL_NUMBER, refused.refusal(), why);
  }

  /// The plane each quad of a tile lies in, such as `x384`, in sixty-fourths of a block.
  private static List<String> planes(TileQuads.Built tile) {
    var planes = new ArrayList<String>();
    for (int quad = 0; quad < tile.count(); quad++) {
      planes.add(plane(tile, quad));
    }
    return planes;
  }

  private static String plane(TileQuads.Built tile, int quad) {
    String[] names = {"x", "y", "z"};
    for (int axis = 0; axis < 3; axis++) {
      int first = tile.vertex(quad, axis);
      boolean flat = true;
      for (int k = 1; k < 4; k++) {
        flat &= tile.vertex(quad, 5 * k + axis) == first;
      }
      if (flat) {
        return names[axis] + first;
      }
    }
    return "none";
  }

  @Test
  void aFaceTheNeighborCoversIsLeftOutAndEveryOtherFaceIsKept() {
    Cells layer = cells(at(5, 70, 5), block(STONE), at(6, 70, 5), block(STONE));

    TileQuads.Built tile = built(layer, 0, 0);

    // The faces down, up, north, south, west of the first and east of the second; the faces at
    // x = 6 * 64 = 384 that the two share are left out.
    assertEquals(
        List.of("y4480", "y4544", "z320", "z384", "x320", "y4480", "y4544", "z320", "z384", "x448"),
        planes(tile));
  }

  @Test
  void aNeighborHidesAFaceOnlyWithAQuadOnItsSideThatFacesBack() {
    for (Face side : Face.values()) {
      int[] cell = neighbor(side);
      Face back =
          switch (side) {
            case DOWN -> Face.UP;
            case UP -> Face.DOWN;
            case NORTH -> Face.SOUTH;
            case SOUTH -> Face.NORTH;
            case WEST -> Face.EAST;
            case EAST -> Face.WEST;
          };
      Cells facing = cells(at(5, 70, 5), block(STONE), cell, plateOn(back));
      Cells away = cells(at(5, 70, 5), block(STONE), cell, plateOn(side));

      // The plate's own quad has no cullface and is always kept.
      assertEquals(6, built(facing, 0, 0).count(), side.name());
      assertEquals(7, built(away, 0, 0).count(), side.name());
    }
  }

  /// The cell beside (5, 70, 5) on a side.
  private static int[] neighbor(Face side) {
    return switch (side) {
      case DOWN -> at(5, 69, 5);
      case UP -> at(5, 71, 5);
      case NORTH -> at(5, 70, 4);
      case SOUTH -> at(5, 70, 6);
      case WEST -> at(4, 70, 5);
      case EAST -> at(6, 70, 5);
    };
  }

  @Test
  void aNeighborPastTheTilesColumnsHidesAFaceOnEachSide() {
    Cells eastAndSouth =
        cells(
            at(63, 70, 5), block(STONE),
            at(64, 70, 5), block(STONE),
            at(10, 70, 63), block(STONE),
            at(10, 70, 64), block(STONE));

    // In tile (0, 0) the first stone loses its east face and the third its south face; in tile
    // (1, 0) the second loses its west face.
    assertEquals(
        List.of(
            "y4480", "y4544", "z320", "z384", "x4032", "y4480", "y4544", "z4032", "x640", "x704"),
        planes(built(eastAndSouth, 0, 0)));
    assertEquals(
        List.of("y4480", "y4544", "z320", "z384", "x4160"), planes(built(eastAndSouth, 1, 0)));
    assertEquals(
        List.of("y4480", "y4544", "z4160", "x640", "x704"), planes(built(eastAndSouth, 0, 1)));
  }

  @Test
  void aFlatCubeHidesNothingButLosesTheFacesItsNeighborCovers() {
    Cells layer =
        cells(at(5, 70, 5), block(STONE), at(5, 71, 5), new SceneItem.Flat(CLEAR_TINT, 4));

    TileQuads.Built tile = built(layer, 0, 0);

    // The stone keeps its six faces and the flat cube loses its down face.
    assertEquals(11, tile.count());
    assertEquals(List.of("y4544", "y4608"), List.of(plane(tile, 1), plane(tile, 6)));
    assertEquals(List.of("test:z"), tile.textures());
    assertEquals(-1, tile.texture(6));
    assertEquals(CLEAR_TINT, tile.tint(6));
    assertEquals(4, tile.mark(6));
    assertEquals(0, tile.mark(0));
  }

  @Test
  void everyCornerIsMovedFromItsCellsCornerToTheWorlds() {
    Cells layer = cells(at(-1, -5, -64), block(STONE));

    TileQuads.Built tile = built(layer, -1, -1);

    // The first corner of the down face is (0, 0, 64) in its cell, with the texture's (0, 0).
    assertEquals(
        List.of(-64, -320, -4032, 0, 0),
        List.of(
            tile.vertex(0, 0),
            tile.vertex(0, 1),
            tile.vertex(0, 2),
            tile.vertex(0, 3),
            tile.vertex(0, 4)));
    assertEquals(1, tile.shade(0));
  }

  @Test
  void theTexturesAreListedOnceInCodePointOrderAndEachQuadHoldsItsIndex() {
    // The stone, textured `test:z`, comes first; the andesite, textured `test:a`, second.
    Cells layer = cells(at(5, 70, 5), block(STONE), at(10, 70, 5), block(ANDESITE));

    TileQuads.Built tile = built(layer, 0, 0);

    assertEquals(List.of("test:a", "test:z"), tile.textures());
    assertEquals(1, tile.texture(0));
    assertEquals(1, tile.texture(5));
    assertEquals(0, tile.texture(6));
    assertEquals(-1, tile.tint(0));
  }

  @Test
  void aModelNumberOutOfRangeInTheColumnsRefusesTheTile() {
    refused(cells(at(5, 70, 5), block(OVER)), "a cell of the columns");
    refused(cells(at(5, 70, 5), block(STONE), at(9, 2, 9), block(OVER)), "a cell apart");
  }

  @Test
  void aModelNumberOutOfRangeBesideACellOfTheColumnsRefusesTheTileOnEachSide() {
    refused(cells(at(0, 70, 5), block(STONE), at(-1, 70, 5), block(OVER)), "west");
    refused(cells(at(63, 70, 5), block(STONE), at(64, 70, 5), block(OVER)), "east");
    refused(cells(at(5, 70, 0), block(STONE), at(5, 70, -1), block(OVER)), "north");
    refused(cells(at(5, 70, 63), block(STONE), at(5, 70, 64), block(OVER)), "south");
    refused(
        cells(at(0, 70, 5), new SceneItem.Flat(CLEAR_TINT, 4), at(-1, 70, 5), block(OVER)),
        "beside a flat cube");
  }

  @Test
  void aModelNumberOutOfRangeTheTileDoesNotReadRefusesNothing() {
    // Two cells out, beside a cell of the columns that holds nothing, and across a corner.
    Cells twoOut = cells(at(0, 70, 5), block(STONE), at(-2, 70, 5), block(OVER));
    Cells besideNothing = cells(at(5, 70, 5), block(STONE), at(64, 70, 5), block(OVER));
    Cells corner = cells(at(0, 70, 0), block(STONE), at(-1, 70, -1), block(OVER));

    assertEquals(6, built(twoOut, 0, 0).count());
    assertEquals(6, built(besideNothing, 0, 0).count());
    assertEquals(6, built(corner, 0, 0).count());
  }
}
