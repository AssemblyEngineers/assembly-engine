package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Pins how a scene tile draws a cell's content: air as nothing, the fallback cube, a model with a
/// number out of range, the order of the quads, the side a turned `cullface` names, the quads each
/// level of detail keeps and the sides they hide, and the texture, tint and shade of a quad.
class SceneDrawingsTest {
  private static final Content THING = new Content.Plain("test:thing", Map.of());
  private static final byte[] SOLID = TestPng.rgba(1, 1, 0xFF808080).build();
  private static final byte[] CLEAR = TestPng.rgba(1, 1, 0x00808080).build();
  private static final int LONG_DIGITS = 10_000_000;

  @Test
  @Timeout(10)
  void aTenMillionDigitUvRefusesTheSceneWithinItsTimeBound() {
    String model = cube("'up':{'texture':'#t','uv':[" + "9".repeat(LONG_DIGITS) + ",0,16,16]}");

    assertInstanceOf(SceneDrawing.OutOfRange.class, drawings(thing(model)).of(THING));
  }

  @Test
  @Timeout(10)
  void aTenMillionDigitUvStillRendersWithinItsTimeBound() {
    String model = cube("'up':{'texture':'#t','uv':[" + "9".repeat(LONG_DIGITS) + ",0,16,16]}");

    var drawing = thing(model).drawings().of(THING);

    assertFalse(drawing.fallback());
    assertEquals(1, drawing.quads().size());
  }

  @Test
  @Timeout(10)
  void aTenMillionDigitFromRefusesTheSceneWithinItsTimeBound() {
    String model =
        cube("'up':{'texture':'#t'}")
            .replace("[0,0,0]", "[32." + "0".repeat(LONG_DIGITS) + ",0,0]");

    assertInstanceOf(SceneDrawing.OutOfRange.class, drawings(thing(model)).of(THING));
  }

  @Test
  @Timeout(10)
  void aTenMillionDigitFromStillRendersWithinItsTimeBound() {
    String model =
        cube("'up':{'texture':'#t'}")
            .replace("[0,0,0]", "[32." + "0".repeat(LONG_DIGITS) + ",0,0]");

    var drawing = thing(model).drawings().of(THING);

    assertFalse(drawing.fallback());
    assertEquals(1, drawing.quads().size());
  }

  private static Archive thing(String model) {
    return thing("{'variants':{'':{'model':'test:thing'}}}", model);
  }

  private static Archive thing(String blockstate, String model) {
    return new Archive()
        .blockstate("test:thing", blockstate)
        .model("test:thing", model)
        .texture("test:solid", SOLID)
        .texture("test:clear", CLEAR);
  }

  private static SceneDrawings drawings(Archive archive) {
    return archive.sceneDrawings();
  }

  private static SceneDrawing.Quads quads(Archive archive) {
    return assertInstanceOf(SceneDrawing.Quads.class, drawings(archive).of(THING));
  }

  // One cube element with these faces, textured solid unless a face names another.
  private static String cube(String faces) {
    return "{'textures':{'t':'test:solid'},'elements':[{'from':[0,0,0],'to':[16,16,16],'faces':{"
        + faces
        + "}}]}";
  }

  private static int[] numbers(SceneQuad quad) {
    return IntStream.range(0, SceneQuad.NUMBERS).map(quad::number).toArray();
  }

  @Test
  void airOfEachKindHasNoQuadsWhateverTheArchiveSays() {
    Archive archive =
        new Archive()
            .blockstate("minecraft:air", "{'variants':{'':{'model':'test:thing'}}}")
            .model("test:thing", cube("'up':{'texture':'#t'}"))
            .texture("test:solid", SOLID);

    for (String air : List.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air")) {
      var drawing = drawings(archive).of(new Content.Plain(air, Map.of()));

      var quads = assertInstanceOf(SceneDrawing.Quads.class, drawing, air);
      assertEquals(List.of(), quads.quads(SceneDetail.EVERY_QUAD), air);
      assertFalse(quads.occludes(SceneDetail.EVERY_QUAD, Face.UP), air);
    }
  }

  @Test
  void aContentWithNoAssetsIsTheFallbackCubeThatHidesEverySide() {
    SceneDrawing.Quads fallback =
        assertInstanceOf(
            SceneDrawing.Quads.class,
            drawings(new Archive()).of(new Content.Plain("test:none", Map.of())));

    List<SceneQuad> quads = fallback.quads(SceneDetail.EVERY_QUAD);
    assertEquals(6, quads.size());
    int i = 0;
    for (Face side : Face.values()) {
      SceneQuad quad = quads.get(i++);
      assertEquals(Optional.empty(), quad.texture());
      assertEquals(0xFF00FF, quad.tint());
      assertTrue(quad.shade());
      assertEquals(Optional.of(side), quad.cull());
      assertTrue(fallback.occludes(SceneDetail.EVERY_QUAD, side), side.name());
    }
    // The down face of the unit cube, with the uv 0, 0, 16, 16.
    assertEquals(
        "[0, 0, 64, 0, 0, 0, 0, 0, 0, 1024, 64, 0, 0, 1024, 1024, 64, 0, 64, 1024, 0]",
        Arrays.toString(numbers(quads.getFirst())));
    assertEquals(quads, fallback.quads(SceneDetail.CUBE_LIKE));
  }

  @Test
  void aFlatCubeHasTheFallbacksQuadsInItsColorAndHidesNothing() {
    SceneDrawings drawings = drawings(new Archive());
    SceneDrawing.Quads fallback =
        (SceneDrawing.Quads) drawings.of(new Content.Plain("test:none", Map.of()));

    SceneDrawing.Quads flat = drawings.flat(0x33CC66);

    assertEquals(6, flat.quads(SceneDetail.CUBE_LIKE).size());
    int i = 0;
    for (Face side : Face.values()) {
      SceneQuad quad = flat.quads(SceneDetail.EVERY_QUAD).get(i);
      SceneQuad same = fallback.quads(SceneDetail.EVERY_QUAD).get(i++);
      assertEquals(0x33CC66, quad.tint());
      assertEquals(Arrays.toString(numbers(same)), Arrays.toString(numbers(quad)));
      assertEquals(same.cull(), quad.cull());
      assertFalse(flat.occludes(SceneDetail.EVERY_QUAD, side));
    }
    assertSame(flat, drawings.flat(0x33CC66));
  }

  @Test
  void aNumberOutOfRangeInAFromAToAnOriginOrAUvRefusesTheDrawing() {
    String box = "'from':[0,0,0],'to':[16,16,16]";
    String face = "'faces':{'up':{'texture':'#t'}}";
    List<String> elements =
        List.of(
            "'from':[0,0,1e-33],'to':[16,16,16]," + face,
            "'from':[0,0,0],'to':[16,16.000000000000000000000000000000001,16]," + face,
            box + ",'rotation':{'origin':[8,1000001,8],'axis':'y','angle':0}," + face,
            box + ",'faces':{'up':{'texture':'#t','uv':[0,0,16,-1e7]}}");

    for (String element : elements) {
      String model = "{'textures':{'t':'test:solid'},'elements':[{" + element + "}]}";

      assertInstanceOf(SceneDrawing.OutOfRange.class, drawings(thing(model)).of(THING), element);
    }
  }

  @Test
  void aNumberOutOfRangeInASecondElementOrModelRefusesTheDrawingToo() {
    String fine = "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#t'}}}";
    String over =
        "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#t','uv':[1e7,0,0,0]}}}";
    Archive twoElements =
        thing("{'textures':{'t':'test:solid'},'elements':[" + fine + "," + over + "]}");
    Archive twoModels =
        thing(
                "{'multipart':[{'apply':{'model':'test:thing'}},{'apply':{'model':'test:over'}}]}",
                "{'textures':{'t':'test:solid'},'elements':[" + fine + "]}")
            .model("test:over", "{'textures':{'t':'test:solid'},'elements':[" + over + "]}");

    assertInstanceOf(SceneDrawing.OutOfRange.class, drawings(twoElements).of(THING));
    assertInstanceOf(SceneDrawing.OutOfRange.class, drawings(twoModels).of(THING));
  }

  @Test
  void aNumberTheRangeDoesNotBoundRefusesNothing() {
    String model =
        "{'textures':{'t':'test:solid'},'display':{'gui':{'rotation':[1e9,0,0]}},"
            + "'elements':[{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#t'}}}]}";

    assertEquals(1, quads(thing(model)).quads(SceneDetail.EVERY_QUAD).size());
  }

  @Test
  void rendererOriginsKeepTheRangeTheSceneRefuses() {
    String model =
        "{'textures':{'t':'test:solid'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
            + "'rotation':{'origin':[1e999999999999999999999,8,8],'axis':'y','angle':22.5},"
            + "'faces':{'up':{'texture':'#t'}}}]}";

    assertInstanceOf(SceneDrawing.OutOfRange.class, drawings(thing(model)).of(THING));
    assertFalse(thing(model).drawings().of(THING).fallback());
  }

  @Test
  void acceptedSceneNumbersTrimZerosAndKeepAnglesOutsideTheCoordinatePlacesRule() {
    String ordinary = cube("'up':{'texture':'#t'}");
    String model =
        ordinary
            .replace("[0,0,0]", "[0e999999999999999999999,0,0]")
            .replace("[16,16,16]", "[0." + "0".repeat(100_000) + "1600e100002,16,16]")
            .replace(
                "'faces'",
                "'rotation':{'origin':[8,8,8],'axis':'y','angle':-0e-999999999999999999999},'faces'");

    assertEquals(
        Arrays.toString(numbers(quads(thing(ordinary)).quads(SceneDetail.EVERY_QUAD).getFirst())),
        Arrays.toString(numbers(quads(thing(model)).quads(SceneDetail.EVERY_QUAD).getFirst())));
  }

  @Test
  void aContentThatIsAFallbackForAnotherReasonIsNeverRefusedForANumber() {
    String model =
        "{'textures':{'t':'test:solid'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
            + "'faces':{'up':{'texture':'#t','uv':[1e7,0,0,0]},'down':{'texture':'#gone'}}}]}";

    SceneDrawing drawing = drawings(thing(model)).of(THING);

    var fallback = assertInstanceOf(SceneDrawing.Quads.class, drawing);
    assertEquals(0xFF00FF, fallback.quads(SceneDetail.EVERY_QUAD).getFirst().tint());
  }

  @Test
  void quadsAreGroupedByTheirCullfaceAndThenTheFacesWithNone() {
    // The first element's up face has no cullface and the second's down face has one, so the
    // second element's quad is drawn first; a cullface that names no side groups with none.
    String model =
        "{'textures':{'t':'test:solid'},'elements':["
            + "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#t'},"
            + "'north':{'texture':'#t','cullface':'sky'}}},"
            + "{'from':[0,0,0],'to':[16,16,16],'faces':{'east':{'texture':'#t','cullface':'east'},"
            + "'down':{'texture':'#t','cullface':'down'}}}]}";

    List<SceneQuad> quads = quads(thing(model)).quads(SceneDetail.EVERY_QUAD);

    assertEquals(
        List.of(Optional.of(Face.DOWN), Optional.of(Face.EAST), Optional.empty(), Optional.empty()),
        quads.stream().map(SceneQuad::cull).toList());
    // Within the group of none, the up face, whose first corner is at x 0, comes before the north
    // face of the same element, whose first corner is at x 64.
    assertEquals(0, quads.get(2).number(0));
    assertEquals(64, quads.get(3).number(0));
  }

  @Test
  void aVariantsTurnTurnsTheCullfaceAndTheQuadWithIt() {
    String model = cube("'north':{'texture':'#t','cullface':'north'}");
    Archive turnedY = thing("{'variants':{'':{'model':'test:thing','y':90}}}", model);
    Archive turnedX = thing("{'variants':{'':{'model':'test:thing','x':90}}}", model);
    Archive turnedBoth = thing("{'variants':{'':{'model':'test:thing','x':270,'y':270}}}", model);

    SceneQuad byY = quads(turnedY).quads(SceneDetail.EVERY_QUAD).getFirst();
    SceneQuad byX = quads(turnedX).quads(SceneDetail.EVERY_QUAD).getFirst();
    SceneQuad byBoth = quads(turnedBoth).quads(SceneDetail.EVERY_QUAD).getFirst();

    // y takes north to east: every corner lands on x = 64.
    assertEquals(Optional.of(Face.EAST), byY.cull());
    assertEquals(List.of(64, 64, 64, 64), xs(byY));
    // x takes north to down.
    assertEquals(Optional.of(Face.DOWN), byX.cull());
    // x 270 takes north to up, and y leaves up as it is.
    assertEquals(Optional.of(Face.UP), byBoth.cull());
  }

  @Test
  void aVariantsAngleIsTakenModulo360() {
    String model = cube("'north':{'texture':'#t','cullface':'north'}");
    Archive minus90 = thing("{'variants':{'':{'model':'test:thing','y':-90}}}", model);
    Archive turn450 = thing("{'variants':{'':{'model':'test:thing','x':450}}}", model);

    SceneQuad byMinus90 = quads(minus90).quads(SceneDetail.EVERY_QUAD).getFirst();
    SceneQuad by450 = quads(turn450).quads(SceneDetail.EVERY_QUAD).getFirst();

    // y -90 is y 270, three quarters from north to west: every corner lands on x = 0.
    assertEquals(Optional.of(Face.WEST), byMinus90.cull());
    assertEquals(List.of(0, 0, 0, 0), xs(byMinus90));
    // x 450 is x 90, which takes north to down.
    assertEquals(Optional.of(Face.DOWN), by450.cull());
  }

  private static List<Integer> xs(SceneQuad quad) {
    return IntStream.range(0, 4).map(k -> quad.number(5 * k)).boxed().toList();
  }

  @Test
  void detailOneKeepsTheFirstCubeLikeElementByItsFirstQuad() {
    // The first element spans the cell, but its only quad has no cullface and so comes after the
    // second element's down quad, which makes the second the first cube-like element.
    String model =
        "{'textures':{'t':'test:solid'},'elements':["
            + "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#t'}}},"
            + "{'from':[-1,0,0],'to':[16,16,17],'faces':{'down':{'texture':'#t','cullface':'down'},"
            + "'up':{'texture':'#t','cullface':'up'}}},"
            + "{'from':[0,0,0],'to':[16,8,16],'faces':{'west':{'texture':'#t','cullface':'west'}}}]}";

    SceneDrawing.Quads quads = quads(thing(model));

    assertEquals(4, quads.quads(SceneDetail.EVERY_QUAD).size());
    assertEquals(
        List.of(Optional.of(Face.DOWN), Optional.of(Face.UP)),
        quads.quads(SceneDetail.CUBE_LIKE).stream().map(SceneQuad::cull).toList());
    assertTrue(quads.occludes(SceneDetail.CUBE_LIKE, Face.DOWN));
    assertFalse(quads.occludes(SceneDetail.CUBE_LIKE, Face.WEST));
  }

  @Test
  void aCellWithNoCubeLikeElementHasNoQuadsAtDetailOne() {
    String slab =
        "{'textures':{'t':'test:solid'},'elements':[{'from':[0,0,0],'to':[16,8,16],"
            + "'faces':{'down':{'texture':'#t','cullface':'down'}}}]}";

    SceneDrawing.Quads quads = quads(thing(slab));

    assertEquals(1, quads.quads(SceneDetail.EVERY_QUAD).size());
    assertEquals(List.of(), quads.quads(SceneDetail.CUBE_LIKE));
    assertTrue(quads.occludes(SceneDetail.EVERY_QUAD, Face.DOWN));
    assertFalse(quads.occludes(SceneDetail.CUBE_LIKE, Face.DOWN));
  }

  @Test
  void aQuadCoversASideWhenItLiesInItsPlaneAndReachesItsEnds() {
    String model =
        "{'textures':{'t':'test:solid','c':'test:clear'},'elements':["
            // A bottom slab: its down face covers the bottom side, its up face no side.
            + "{'from':[0,0,0],'to':[16,8,16],'faces':{'down':{'texture':'#t'},'up':{'texture':'#t'}}},"
            // A face a unit past the cell on x and z covers the top.
            + "{'from':[-1,16,-1],'to':[17,16,17],'faces':{'up':{'texture':'#t'}}},"
            // A narrow north face covers nothing, and a clear south face hides nothing.
            + "{'from':[1,0,0],'to':[16,16,16],'faces':{'north':{'texture':'#t'},"
            + "'south':{'texture':'#c'}}}]}";

    SceneDrawing.Quads quads = quads(thing(model));

    assertTrue(quads.occludes(SceneDetail.EVERY_QUAD, Face.DOWN));
    assertTrue(quads.occludes(SceneDetail.EVERY_QUAD, Face.UP));
    assertFalse(quads.occludes(SceneDetail.EVERY_QUAD, Face.NORTH));
    assertFalse(quads.occludes(SceneDetail.EVERY_QUAD, Face.SOUTH));
    assertFalse(quads.occludes(SceneDetail.EVERY_QUAD, Face.EAST));
  }

  @Test
  void aQuadThatCrossesThePlaneOfASideCoversNothing() {
    // Turned 22.5 degrees about x with rescale, the down face reaches below and above y = 0.
    String model =
        "{'textures':{'t':'test:solid'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
            + "'rotation':{'origin':[8,8,8],'axis':'x','angle':22.5,'rescale':true},"
            + "'faces':{'down':{'texture':'#t'}}}]}";

    assertFalse(quads(thing(model)).occludes(SceneDetail.EVERY_QUAD, Face.DOWN));
  }

  @Test
  void aQuadNamesItsTextureByItsResourceAndTakesItsTintAndShade() {
    Archive archive =
        new Archive()
            .blockstate("minecraft:grass_block", "{'variants':{'':{'model':'test:grass'}}}")
            .model(
                "test:grass",
                "{'textures':{'t':'block/top'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
                    + "'shade':false,'faces':{'up':{'texture':'#t','tintindex':0},"
                    + "'down':{'texture':'test:solid','tintindex':-1}}}]}")
            .texture("minecraft:block/top", SOLID)
            .texture("test:solid", SOLID);

    var quads =
        assertInstanceOf(
                SceneDrawing.Quads.class,
                drawings(archive).of(new Content.Plain("minecraft:grass_block", Map.of())))
            .quads(SceneDetail.EVERY_QUAD);

    assertEquals(Optional.of("test:solid"), quads.get(0).texture());
    assertEquals(-1, quads.get(0).tint());
    assertEquals(Optional.of("minecraft:block/top"), quads.get(1).texture());
    assertEquals(0x91BD59, quads.get(1).tint());
    assertFalse(quads.get(1).shade());
  }

  @Test
  void aDrawingIsMadeOnceForABlockStateWhateverItsPayload() {
    SceneDrawings drawings = drawings(thing(cube("'up':{'texture':'#t'}")));

    SceneDrawing plain = drawings.of(THING);

    assertSame(plain, drawings.of(new Content.Plain("test:thing", Map.of())));
    assertSame(plain, drawings.of(new Content.WithPayload("test:thing", Map.of(), "AAAA")));
  }

  @Test
  void aTextureThatIsNoReadablePngHidesWhatItCovers() {
    Archive archive =
        new Archive()
            .blockstate("test:thing", "{'variants':{'':{'model':'test:thing'}}}")
            .model("test:thing", cube("'up':{'texture':'#t'}"))
            .texture("test:solid");

    assertTrue(quads(archive).occludes(SceneDetail.EVERY_QUAD, Face.UP));
  }
}
