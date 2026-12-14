package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.render.raster.Drawing;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.engine.render.raster.RasterProbe;
import org.assemblyengine.engine.render.raster.Texture;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins which cells are drawn from the archive's models and which as fallbacks, and that a drawing
/// and a texture are made once.
class CellDrawingsTest {
  private static final Content THING = new Content.Plain("test:thing", Map.of());
  private static final byte[] GRAY = TestPng.rgba(1, 1, 0xFF808080).build();

  private static Archive thing(String model) {
    return new Archive()
        .blockstate("test:thing", "{'variants':{'':{'model':'test:thing'}}}")
        .model("test:thing", model)
        .texture("test:gray", GRAY);
  }

  private static final String UP = "'up':{'texture':'#t'}";
  private static final String NORTH = "'north':{'texture':'#t'}";
  private static final String CUBE = cube(UP + "," + NORTH);

  // A model of one cube element with the faces given, textured from `t`.
  private static String cube(String faces) {
    return "{'textures':{'t':'test:gray'},'elements':[{'from':[0,0,0],'to':[16,16,16],'faces':{"
        + faces
        + "}}]}";
  }

  @Test
  void aContentWithAssetsIsDrawnFromTheElementsOfItsModels() {
    Drawing drawing = thing(CUBE).drawings().of(THING);

    assertFalse(drawing.fallback());
    assertEquals(
        List.of(Face.UP, Face.NORTH), drawing.quads().stream().map(Drawing.Quad::side).toList());
    assertEquals(0xFF808080, RasterProbe.sample(drawing.quads().getFirst().texture(), 0.5, 0.5));
  }

  @Test
  void aContentWithNoAssetsIsAFallback() {
    CellDrawings drawings = thing(CUBE).drawings();

    assertSame(CellDrawings.FALLBACK, drawings.of(new Content.Plain("test:other", Map.of())));
    assertSame(
        CellDrawings.FALLBACK,
        thing("{'textures':{'t':'test:gray'}}").drawings().of(THING),
        "a model with no elements");
    assertSame(
        CellDrawings.FALLBACK,
        thing(CUBE.replace("test:gray", "test:absent")).drawings().of(THING),
        "a texture the archive lacks");
  }

  @Test
  void aBlockEntityContentIsDrawnLikeItsBlock() {
    var withPayload = new Content.WithPayload("test:thing", Map.of(), "AAAA");

    assertFalse(thing(CUBE).drawings().of(withPayload).fallback());
  }

  @Test
  void theModelsOfAMultipartStateAreDrawnTogether() {
    Archive archive =
        new Archive()
            .blockstate(
                "test:thing",
                "{'multipart':[{'apply':{'model':'test:a'}},"
                    + "{'when':{'lit':'true'},'apply':{'model':'test:b'}}]}")
            .model("test:a", cube(UP))
            .model("test:b", cube(NORTH))
            .texture("test:gray", GRAY);

    Drawing lit = archive.drawings().of(new Content.Plain("test:thing", Map.of("lit", "true")));
    Drawing unlit = archive.drawings().of(new Content.Plain("test:thing", Map.of("lit", "false")));

    assertEquals(
        List.of(Face.UP, Face.NORTH), lit.quads().stream().map(Drawing.Quad::side).toList());
    assertEquals(List.of(Face.UP), unlit.quads().stream().map(Drawing.Quad::side).toList());
  }

  @Test
  void aDrawingIsMadeOncePerContentAndATextureOncePerEntry() {
    CellDrawings drawings = thing(CUBE).drawings();

    Drawing first = drawings.of(THING);
    Drawing second = drawings.of(new Content.Plain("test:thing", Map.of()));

    assertSame(first, second);
    assertSame(first.quads().get(0).texture(), first.quads().get(1).texture());
  }

  @Test
  void aTextureThatIsNotAPngIsTheMissingTexture() {
    Drawing drawing = thing(CUBE).texture("test:gray").drawings().of(THING);

    assertFalse(drawing.fallback());
    assertSame(Texture.MISSING, drawing.quads().getFirst().texture());
    assertNotSame(CellDrawings.FALLBACK, drawing);
  }

  @Test
  void aNumberWithAnExponentAtTheLimitOfAnIntInAModelFileDrawsInsteadOfThrowing() {
    String model =
        "{'textures':{'t':'test:gray'},'elements':[{'from':[-1e-2147483647,0,0],"
            + "'to':[16,16,16],'rotation':{'origin':[1e-2147483647,8,8],'axis':'y',"
            + "'angle':0e2147483647,'rescale':true},"
            + "'faces':{'up':{'texture':'#t','uv':[1e2147483647,0,0,1e-2147483647]}}}]}";

    Drawing drawing = thing(model).drawings().of(THING);

    assertFalse(drawing.fallback());
    assertTrue(drawing.quads().stream().allMatch(quad -> Double.isFinite(quad.offset())));
  }
}
