package org.assemblyengine.engine.render.asset;

import static org.assemblyengine.engine.render.raster.TinyScene.AIR;
import static org.assemblyengine.engine.render.raster.TinyScene.NORTH_EAST;
import static org.assemblyengine.engine.render.raster.TinyScene.around;
import static org.assemblyengine.engine.render.raster.TinyScene.at;
import static org.assemblyengine.engine.render.raster.TinyScene.blockAt;
import static org.assemblyengine.engine.render.raster.TinyScene.corners;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.render.raster.TinyScene;
import org.assemblyengine.engine.render.raster.View;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins how a block color reaches the pixels of a face: multiplied into the texture of a face with
/// a `tintindex` the content's block gives a color for, before the light of its side and the tint
/// of a change image, and nowhere else. The block stands at the cell (12, 0, 2) of a floor of air.
class BlockColorDrawingTest {
  private static final Content GRASS_BLOCK = new Content.Plain("minecraft:grass_block", Map.of());
  private static final int SKY = 0x78A7FF;
  private static final int WHITE = 0xFFFFFF;
  private static final double X = 12;
  private static final double Z = 2;
  // The texture's left half is white and its right half opaque gray 808080 on top and clear below.
  private static final byte[] HALVES =
      TestPng.rgba(2, 2, 0xFFFFFFFF, 0xFF808080, 0xFFFFFFFF, 0x00808080).build();

  // A model of one whole cube with an up face and an east face showing the texture, each with the
  // members given after its texture.
  private static String model(String face) {
    return "{'textures':{'t':'test:halves'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
        + "'faces':{'up':{'texture':'#t'"
        + face
        + "},'east':{'texture':'#t'"
        + face
        + "}}}]}";
  }

  private static CellDrawings drawings(Content content, String face, byte[] texture) {
    return new Archive()
        .blockstate(content.block(), "{'variants':{'':{'model':'test:block'}}}")
        .model("test:block", model(face))
        .texture("test:halves", texture)
        .drawings();
  }

  private static byte[] image(Content content, String face, View view) {
    return image(content, face, view, HALVES);
  }

  private static byte[] image(Content content, String face, View view, byte[] texture) {
    return TinyScene.draw(
        around(blockAt(content, 0, 0, NORTH_EAST)),
        corners(),
        view,
        ImageKind.BEFORE,
        drawings(content, face, texture)::of);
  }

  // The northwest, northeast and southeast quarters of the top face: the texture's white, gray and
  // clear pixels.
  private static List<Integer> top(byte[] rows) {
    return List.of(
        at(rows, View.TOP, X + 0.25, 1, Z + 0.25),
        at(rows, View.TOP, X + 0.75, 1, Z + 0.25),
        at(rows, View.TOP, X + 0.75, 1, Z + 0.75));
  }

  @Test
  void aFaceWithATintindexShowsEachTexturePixelTimesTheBlockColorAndAClearPixelStaysClear() {
    byte[] rows = image(GRASS_BLOCK, ",'tintindex':0", View.TOP);

    // Plains grass is 91BD59. 80 times 91 over FF is 48 rounded down, and so on.
    assertEquals(List.of(0x91BD59, 0x485E2C, SKY), top(rows));
  }

  @Test
  void anyTintindexButMinusOneTakesTheColorOfABlockWithOneColor() {
    byte[] rows = image(GRASS_BLOCK, ",'tintindex':7", View.TOP);

    assertEquals(List.of(0x91BD59, 0x485E2C, SKY), top(rows));
  }

  @Test
  void aFaceWithoutATintindexOrWithMinusOneShowsItsTextureAsItIs() {
    assertEquals(List.of(WHITE, 0x808080, SKY), top(image(GRASS_BLOCK, "", View.TOP)));
    assertEquals(
        List.of(WHITE, 0x808080, SKY), top(image(GRASS_BLOCK, ",'tintindex':-1", View.TOP)));
  }

  @Test
  void aBlockTheTableDoesNotNameShowsItsTextureAsItIsWhateverItsTintindex() {
    var lamp = new Content.Plain("mymod:lamp", Map.of());
    var dirt = new Content.Plain("minecraft:dirt", Map.of());

    assertEquals(List.of(WHITE, 0x808080, SKY), top(image(lamp, ",'tintindex':0", View.TOP)));
    assertEquals(List.of(WHITE, 0x808080, SKY), top(image(dirt, ",'tintindex':0", View.TOP)));
  }

  @Test
  void redstoneWireTakesTheColorOfThePowerItsStateHolds() {
    var unpowered = new Content.Plain("minecraft:redstone_wire", Map.of("power", "0"));
    var powered = new Content.Plain("minecraft:redstone_wire", Map.of("power", "15"));
    var unknown = new Content.Plain("minecraft:redstone_wire", Map.of("power", "16"));

    assertEquals(0x4C0000, top(image(unpowered, ",'tintindex':0", View.TOP)).getFirst());
    assertEquals(0xFF3200, top(image(powered, ",'tintindex':0", View.TOP)).getFirst());
    assertEquals(WHITE, top(image(unknown, ",'tintindex':0", View.TOP)).getFirst());
  }

  @Test
  void twoContentsSharingATextureEntryEachGetTheirOwnColorFromOneCellDrawings() {
    var unpowered = new Content.Plain("minecraft:redstone_wire", Map.of("power", "0"));
    var powered = new Content.Plain("minecraft:redstone_wire", Map.of("power", "15"));
    // One CellDrawings for both, so a texture made for one color is there when the other asks.
    var shared = drawings(powered, ",'tintindex':0", HALVES);

    for (var content : List.of(powered, unpowered, powered)) {
      byte[] rows =
          TinyScene.draw(
              around(blockAt(content, 0, 0, NORTH_EAST)),
              corners(),
              View.TOP,
              ImageKind.BEFORE,
              shared::of);

      int expected = content.equals(powered) ? 0xFF3200 : 0x4C0000;

      assertEquals(expected, top(rows).getFirst());
    }
  }

  @Test
  void twoFacesWithTheSameTintindexAndDifferentTexturesEachShowTheirOwnTextureTimesTheColor() {
    // Two half-width columns whose top faces share a tintindex but not a texture, so one content
    // asks one CellDrawings for two entries with one color.
    var model =
        "{'textures':{'a':'test:white','b':'test:gray'},'elements':["
            + "{'from':[0,0,0],'to':[8,16,16],'faces':{'up':{'texture':'#a','tintindex':0}}},"
            + "{'from':[8,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#b','tintindex':0}}}]}";
    var drawings =
        new Archive()
            .blockstate(GRASS_BLOCK.block(), "{'variants':{'':{'model':'test:block'}}}")
            .model("test:block", model)
            .texture("test:white", TestPng.rgba(1, 1, 0xFFFFFFFF).build())
            .texture("test:gray", TestPng.rgba(1, 1, 0xFF808080).build())
            .drawings();

    byte[] rows =
        TinyScene.draw(
            around(blockAt(GRASS_BLOCK, 0, 0, NORTH_EAST)),
            corners(),
            View.TOP,
            ImageKind.BEFORE,
            drawings::of);

    assertEquals(0x91BD59, at(rows, View.TOP, X + 0.25, 1, Z + 0.5));
    assertEquals(0x485E2C, at(rows, View.TOP, X + 0.75, 1, Z + 0.5));
  }

  @Test
  void theColorIsMultipliedInBeforeTheLightOfTheFacesSide() {
    // F4F4F4 times 91BD59 is 8AB454, and that at the east's 60 percent is 526C33. Lit first and
    // then colored it would be 536C32.
    byte[] light = TestPng.rgba(1, 1, 0xFFF4F4F4).build();

    byte[] rows = image(GRASS_BLOCK, ",'tintindex':0", View.ISO, light);

    assertEquals(0x526C33, at(rows, View.ISO, X + 1, 0.5, Z + 0.5));
  }

  @Test
  void theChangeTintShowsOverTheColoredPixel() {
    var units = new ArrayList<>(corners());
    units.add(List.of(new Cell(new Position(12, 0, 2), AIR, GRASS_BLOCK)));

    byte[] rows =
        TinyScene.draw(
            around(blockAt(GRASS_BLOCK, 0, 0, NORTH_EAST)),
            units,
            View.TOP,
            ImageKind.CHANGE,
            drawings(GRASS_BLOCK, ",'tintindex':0", HALVES)::of);

    // 91BD59 under the green 33CC66 at 40 percent is 6BC35E.
    assertEquals(0x6BC35E, at(rows, View.TOP, X + 0.25, 1, Z + 0.25));
  }
}
