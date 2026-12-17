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

/// Pins how a cell is drawn from the models of an asset archive, by the pixels it gives: where a
/// texture lands on a face, which way the element's `rotation` and the variant's `x` and `y` turn a
/// model, what `uvlock` holds, which faces are seen, what is clipped to the cell, and the light on
/// the side a turned face looks toward, which a face of an element with `shade` off does not take,
/// and which of two faces at one distance shows. The block `test:thing` stands at the cell (12, 0,
/// 2) of a floor of air, and a test names the world point whose pixel it reads.
class ModelDrawingTest {
  private static final Content THING = new Content.Plain("test:thing", Map.of());
  private static final int SKY = 0x78A7FF;
  private static final int MAGENTA = 0xFF00FF;
  // The four pixels of the 2 by 2 texture, left to right and top to bottom.
  private static final int A = 0xFF0000;
  private static final int B = 0x00FF00;
  private static final int C = 0x0000FF;
  private static final int D = 0xFFFF00;
  private static final byte[] QUAD =
      TestPng.rgba(2, 2, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00).build();
  private static final int GRAY = 0xC8C8C8;
  private static final int RED = 0xC83C28;
  // The cell is (12, 0, 2), so these are its corners and middle in the world.
  private static final double X = 12;
  private static final double Z = 2;

  // An archive whose block `test:thing` has one variant, written as the JSON of its object without
  // the model, and the model JSON. The textures `test:quad` and `test:gray` are in it.
  private static Archive archive(String turn, String model) {
    return new Archive()
        .blockstate("test:thing", "{'variants':{'':{'model':'test:thing'" + turn + "}}}")
        .model("test:thing", model)
        .texture("test:quad", QUAD)
        .texture("test:gray", flat(GRAY));
  }

  private static byte[] flat(int rgb) {
    return TestPng.rgba(1, 1, 0xFF000000 | rgb).build();
  }

  private static byte[] image(Archive archive, View view) {
    return TinyScene.draw(
        around(blockAt(THING, 0, 0, NORTH_EAST)),
        corners(),
        view,
        ImageKind.BEFORE,
        archive.drawings()::of);
  }

  // A model of one element with one face, up, showing the 2 by 2 texture.
  private static String upFace(String from, String to, String face) {
    return "{'textures':{'t':'test:quad'},'elements':[{'from':"
        + from
        + ",'to':"
        + to
        + ",'faces':{'up':{'texture':'#t'"
        + face
        + "}}}]}";
  }

  private static String wholeCube(String face) {
    return upFace("[0,0,0]", "[16,16,16]", face);
  }

  // The four quarters of the top face of the cell, from the northwest clockwise: northwest,
  // northeast, southeast, southwest.
  private static List<Integer> quarters(byte[] rows) {
    return List.of(
        at(rows, View.TOP, X + 0.25, 1, Z + 0.25),
        at(rows, View.TOP, X + 0.75, 1, Z + 0.25),
        at(rows, View.TOP, X + 0.75, 1, Z + 0.75),
        at(rows, View.TOP, X + 0.25, 1, Z + 0.75));
  }

  @Test
  void aTopFaceShowsEachQuarterOfItsTextureWhereTheTextureIsPutByDefault() {
    byte[] rows = image(archive("", wholeCube("")), View.TOP);

    // North is at the top of the image and the texture's top is north, so A is the northwest.
    assertEquals(List.of(A, B, D, C), quarters(rows));
  }

  @Test
  void aFaceTurnsItsTextureClockwiseByItsRotation() {
    // Clockwise a quarter, the northwest shows what was at the southwest of the texture.
    var turned =
        Map.of(
            0, List.of(A, B, D, C),
            90, List.of(C, A, B, D),
            180, List.of(D, C, A, B),
            270, List.of(B, D, C, A));

    for (var entry : turned.entrySet()) {
      byte[] rows = image(archive("", wholeCube(",'rotation':" + entry.getKey())), View.TOP);

      assertEquals(entry.getValue(), quarters(rows), "rotation " + entry.getKey());
    }
  }

  @Test
  void aUvRegionIsStretchedOverTheFace() {
    byte[] bottomRight = image(archive("", wholeCube(",'uv':[8,8,16,16]")), View.TOP);
    byte[] mirrored = image(archive("", wholeCube(",'uv':[16,0,0,16]")), View.TOP);

    assertEquals(List.of(D, D, D, D), quarters(bottomRight));
    assertEquals(List.of(B, A, C, D), quarters(mirrored));
  }

  @Test
  void withoutUvAFaceShowsThePartOfTheTextureItLiesOn() {
    byte[] rows = image(archive("", upFace("[0,0,0]", "[8,16,16]", "")), View.TOP);

    // The west half of the cell shows the left half of the texture and the east half is not drawn.
    assertEquals(A, at(rows, View.TOP, X + 0.125, 1, Z + 0.25));
    assertEquals(C, at(rows, View.TOP, X + 0.125, 1, Z + 0.75));
    assertEquals(SKY, at(rows, View.TOP, X + 0.75, 1, Z + 0.25));
  }

  @Test
  void aTurnedModelTurnsItsTextureWithItUnlessUvlockHoldsTheTexture() {
    // The model turns a quarter, a half or three quarters clockwise seen from above.
    var withTheModel =
        Map.of(90, List.of(C, A, B, D), 180, List.of(D, C, A, B), 270, List.of(B, D, C, A));

    for (var entry : withTheModel.entrySet()) {
      String turn = ",'y':" + entry.getKey();

      byte[] free = image(archive(turn, wholeCube("")), View.TOP);
      byte[] locked = image(archive(turn + ",'uvlock':true", wholeCube("")), View.TOP);

      assertEquals(entry.getValue(), quarters(free), "y " + entry.getKey());
      assertEquals(List.of(A, B, D, C), quarters(locked), "uvlock with y " + entry.getKey());
    }
  }

  // A board along the west or east arm of a cell, 2 sixteenths thick, shown in the gray texture.
  private static String board(String from, String to, String rotation) {
    return "{'textures':{'t':'test:gray'},'elements':[{'from':"
        + from
        + ",'to':"
        + to
        + rotation
        + ",'faces':{'up':{'texture':'#t'}}}]}";
  }

  // The gray the top of the board shows, at 100 percent of the light.
  private static int boardAt(byte[] rows, double x, double z) {
    return at(rows, View.TOP, X + x, 0.125, Z + z);
  }

  @Test
  void aVariantTurnsAModelClockwiseSeenFromAboveAroundYAndTheWestArmGoesNorth() {
    byte[] rows = image(archive(",'y':90", board("[0,0,7]", "[8,2,9]", "")), View.TOP);

    assertEquals(GRAY, boardAt(rows, 0.5, 0.25));
    assertEquals(SKY, boardAt(rows, 0.5, 0.75));
    assertEquals(SKY, boardAt(rows, 0.25, 0.5));
  }

  @Test
  void aNegativeElementRotationTurnsClockwiseSeenFromThePositiveEndOfItsAxis() {
    String turn = ",'rotation':{'origin':[8,8,8],'axis':'y','angle':-45}";

    byte[] rows = image(archive("", board("[8,0,7]", "[16,2,9]", turn)), View.TOP);

    // Clockwise seen from above takes the east arm to the southeast, 4 sixteenths along it from the
    // origin is (10.83, 10.83).
    assertEquals(GRAY, boardAt(rows, 10.83 / 16, 10.83 / 16));
    assertEquals(SKY, boardAt(rows, 10.83 / 16, 5.17 / 16));
    assertEquals(SKY, boardAt(rows, 13.66 / 16, 8.0 / 16));
  }

  @Test
  void anElementRotationByAnyAngleTurnsTheElementByThatAngle() {
    String turn = ",'rotation':{'origin':[8,8,8],'axis':'y','angle':45}";

    byte[] rows = image(archive("", board("[8,0,7]", "[16,2,9]", turn)), View.TOP);

    // The east arm runs to the northeast, 4 sixteenths along it from the origin is (10.83, 5.17).
    assertEquals(GRAY, boardAt(rows, 10.83 / 16, 5.17 / 16));
    assertEquals(SKY, boardAt(rows, 10.83 / 16, 10.83 / 16));
    assertEquals(SKY, boardAt(rows, 13.66 / 16, 8.0 / 16));
  }

  @Test
  void aVariantTurnsTheTopOfAModelTowardNorthAroundX() {
    String faces =
        "'up':{'texture':'#up'},'down':{'texture':'#down'},'north':{'texture':'#north'},"
            + "'south':{'texture':'#south'}";
    String model =
        "{'textures':{'up':'test:red','down':'test:yellow','north':'test:green','south':'test:blue'},"
            + "'elements':[{'from':[0,14,0],'to':[16,16,16],'faces':{"
            + faces
            + "}}]}";

    byte[] rows =
        image(
            archive(",'x':90", model)
                .texture("test:red", flat(0xC83C28))
                .texture("test:yellow", flat(0xC8C828))
                .texture("test:green", flat(0x28C850))
                .texture("test:blue", flat(0x2850C8)),
            View.TOP);

    // The slab at the top is now a wall at the north, and its south face looks up.
    assertEquals(0x2850C8, at(rows, View.TOP, X + 0.5, 1, Z + 1.0 / 16));
    assertEquals(SKY, at(rows, View.TOP, X + 0.5, 1, Z + 15.0 / 16));
  }

  @Test
  void aFaceIsNotSeenFromBehind() {
    String down =
        "{'textures':{'t':'test:gray'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
            + "'faces':{'down':{'texture':'#t'}}}]}";
    String north = down.replace("'down'", "'north'");
    String south = down.replace("'down'", "'south'");

    byte[] fromAbove = image(archive("", down), View.TOP);
    byte[] away = image(archive("", north), View.ISO);
    byte[] toward = image(archive("", south), View.ISO);

    // The iso view looks from the southeast: a south face is seen from in front and a north face
    // from behind.
    assertEquals(SKY, at(fromAbove, View.TOP, X + 0.5, 0, Z + 0.5));
    assertEquals(SKY, at(away, View.ISO, X + 0.5, 0.5, Z));
    assertEquals(0xA0A0A0, at(toward, View.ISO, X + 0.5, 0.5, Z + 1));
  }

  @Test
  void aFaceTurnedToAnotherSideTakesTheLightOfThatSide() {
    String east =
        "{'textures':{'t':'test:gray'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
            + "'faces':{'east':{'texture':'#t'}}}]}";

    byte[] unturned = image(archive("", east), View.ISO);
    byte[] turned = image(archive(",'y':90", east), View.ISO);

    // The east face is lit at 60 percent. A quarter turn clockwise puts it at the south, at 80.
    assertEquals(0x787878, at(unturned, View.ISO, X + 1, 0.5, Z + 0.5));
    assertEquals(0xA0A0A0, at(turned, View.ISO, X + 0.5, 0.5, Z + 1));
  }

  // A cube element with a south and an east face, with the members given after its corners.
  private static String southAndEast(String members) {
    return "{'textures':{'t':'test:gray'},'elements':[{'from':[0,0,0],'to':[16,16,16]"
        + members
        + ",'faces':{'south':{'texture':'#t'},'east':{'texture':'#t'}}}]}";
  }

  // A cross plant's blade, turned 45 degrees about y, whose south face then looks southeast.
  private static String blade(String members) {
    return "{'textures':{'t':'test:gray'},'elements':[{'from':[0.8,0,8],'to':[15.2,16,8]"
        + members
        + ",'rotation':{'origin':[8,8,8],'axis':'y','angle':45},"
        + "'faces':{'south':{'texture':'#t'}}}]}";
  }

  @Test
  void aFaceOfAnElementWithShadeOffTakesNoLightOfItsSide() {
    byte[] off = image(archive("", southAndEast(",'shade':false")), View.ISO);
    byte[] on = image(archive("", southAndEast(",'shade':true")), View.ISO);
    byte[] bladeOff = image(archive("", blade(",'shade':false")), View.ISO);
    byte[] bladeOn = image(archive("", blade("")), View.ISO);

    // Shaded, the south face is lit at 80 percent and the east face at 60. With shade off both show
    // the texture as the top does, and so does the blade, which shaded takes the east's light.
    assertEquals(GRAY, at(off, View.ISO, X + 0.5, 0.5, Z + 1));
    assertEquals(GRAY, at(off, View.ISO, X + 1, 0.5, Z + 0.5));
    assertEquals(0xA0A0A0, at(on, View.ISO, X + 0.5, 0.5, Z + 1));
    assertEquals(0x787878, at(on, View.ISO, X + 1, 0.5, Z + 0.5));
    assertEquals(GRAY, at(bladeOff, View.ISO, X + 0.5, 0.5, Z + 0.5));
    assertEquals(0x787878, at(bladeOn, View.ISO, X + 0.5, 0.5, Z + 0.5));
  }

  @Test
  void aFaceIsDrawnOnlyInsideItsCell() {
    byte[] wide = image(archive("", upFace("[0,0,0]", "[32,16,16]", "")), View.TOP);
    byte[] tall = image(archive("", upFace("[0,0,0]", "[16,32,16]", "")), View.TOP);

    assertEquals(A, at(wide, View.TOP, X + 0.25, 1, Z + 0.25));
    assertEquals(SKY, at(wide, View.TOP, X + 1.5, 1, Z + 0.5));
    // A face above the cell is outside the scene, so nothing is drawn where it would have been.
    assertEquals(SKY, at(tall, View.TOP, X + 0.5, 2, Z + 0.5));
  }

  @Test
  void aFaceIsDrawnOnlyInsideItsCellOnEveryAxis() {
    // A plank half a cell up that reaches a whole cell past the cell on the west and the north, so
    // that a ray going down through the cell toward the northwest meets it outside the cell.
    String plank =
        "{'textures':{'t':'test:gray'},'elements':[{'from':[-16,0,-16],'to':[16,8,16],"
            + "'faces':{'up':{'texture':'#t'}}}]}";

    byte[] rows = image(archive("", plank), View.ISO);

    // A ray through (12.5, 0.5, 2.5) is inside the cell.
    assertEquals(GRAY, at(rows, View.ISO, X + 0.5, 0.5, Z + 0.5));
    // A ray that comes in over the cell and meets the plank 0.3 west of it, or 0.3 north of it.
    assertEquals(SKY, at(rows, View.ISO, X - 0.3, 0.5, Z + 0.2));
    assertEquals(SKY, at(rows, View.ISO, X + 0.2, 0.5, Z - 0.3));
  }

  // A model of two cubes, whose up faces show the textures `a` and then `b`.
  private static String twoCubes(String a, String b) {
    return "{'textures':{'a':'"
        + a
        + "','b':'"
        + b
        + "'},'elements':["
        + "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#a'}}},"
        + "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#b'}}}]}";
  }

  @Test
  void ofTwoFacesAtOneDistanceTheLaterInTheFileIsDrawn() {
    // A grass block's side: an overlay element over the same face, which comes later in the file.
    Archive archive = archive("", twoCubes("test:gray", "test:red")).texture("test:red", flat(RED));
    Archive swapped = archive("", twoCubes("test:red", "test:gray")).texture("test:red", flat(RED));

    assertEquals(List.of(RED, RED, RED, RED), quarters(image(archive, View.TOP)));
    assertEquals(List.of(GRAY, GRAY, GRAY, GRAY), quarters(image(swapped, View.TOP)));
  }

  @Test
  void aClearPixelOfTheLaterOfTwoFacesAtOneDistanceShowsTheEarlierFace() {
    // The overlay is red in its left half, clear in its right half on top and clear below.
    byte[] overlay = TestPng.rgba(2, 2, 0xFFC83C28, 0x00C83C28, 0xFFC83C28, 0x00C83C28).build();
    Archive archive =
        archive("", twoCubes("test:gray", "test:overlay")).texture("test:overlay", overlay);

    assertEquals(List.of(RED, GRAY, GRAY, RED), quarters(image(archive, View.TOP)));
  }

  @Test
  void ofTwoFacesAtOneDistanceOfTwoSelectedModelsTheLaterModelIsDrawn() {
    Archive archive =
        new Archive()
            .blockstate(
                "test:thing",
                "{'multipart':[{'apply':{'model':'test:base'}},{'apply':{'model':'test:overlay'}}]}")
            .model("test:base", wholeCube("").replace("test:quad", "test:gray"))
            .model("test:overlay", wholeCube("").replace("test:quad", "test:red"))
            .texture("test:gray", flat(GRAY))
            .texture("test:red", flat(RED));

    assertEquals(List.of(RED, RED, RED, RED), quarters(image(archive, View.TOP)));
  }

  // A model of two cubes, whose up faces show the gray texture and then the red one, with the
  // cullface each gives.
  private static String cullfaces(String first, String second) {
    return "{'textures':{'a':'test:gray','b':'test:red'},'elements':["
        + "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#a'"
        + first
        + "}}},"
        + "{'from':[0,0,0],'to':[16,16,16],'faces':{'up':{'texture':'#b'"
        + second
        + "}}}]}";
  }

  @Test
  void ofTwoFacesAtOneDistanceOneWithNoCullfaceIsDrawnAfterOneWithACullface() {
    Archive archive = archive("", cullfaces("", ",'cullface':'up'")).texture("test:red", flat(RED));

    Archive same =
        archive("", cullfaces(",'cullface':'up'", ",'cullface':'up'"))
            .texture("test:red", flat(RED));

    Archive later = archive("", cullfaces(",'cullface':'up'", "")).texture("test:red", flat(RED));

    // The earlier face is drawn over the later one, since the faces with no cullface come last.
    assertEquals(List.of(GRAY, GRAY, GRAY, GRAY), quarters(image(archive, View.TOP)));
    assertEquals(List.of(RED, RED, RED, RED), quarters(image(same, View.TOP)));
    assertEquals(List.of(RED, RED, RED, RED), quarters(image(later, View.TOP)));
  }

  @Test
  void ofTwoFacesAtOneDistanceOneOfAnEarlierSelectedModelWithNoCullfaceIsDrawnAfterAFaceWithOne() {
    Archive archive =
        new Archive()
            .blockstate(
                "test:thing",
                "{'multipart':[{'apply':{'model':'test:base'}},{'apply':{'model':'test:overlay'}}]}")
            .model("test:base", wholeCube("").replace("test:quad", "test:gray"))
            .model("test:overlay", wholeCube(",'cullface':'up'").replace("test:quad", "test:red"))
            .texture("test:gray", flat(GRAY))
            .texture("test:red", flat(RED));

    assertEquals(List.of(GRAY, GRAY, GRAY, GRAY), quarters(image(archive, View.TOP)));
  }

  @Test
  void theCullfaceOfAFaceIsTurnedByTheVariantBeforeTheGroupsAreOrdered() {
    // Turned over by x 180, the down faces look up and a cullface of down is a cullface of up,
    // which
    // is drawn after one of down.
    String twoDowns =
        "{'textures':{'a':'test:gray','b':'test:red'},'elements':["
            + "{'from':[0,0,0],'to':[16,16,16],'faces':{'down':{'texture':'#a','cullface':'down'}}},"
            + "{'from':[0,0,0],'to':[16,16,16],'faces':{'down':{'texture':'#b','cullface':'up'}}}]}";
    Archive archive = archive(",'x':180", twoDowns).texture("test:red", flat(RED));

    assertEquals(List.of(GRAY, GRAY, GRAY, GRAY), quarters(image(archive, View.TOP)));
  }

  @Test
  void uvlockHoldsTheTextureOfAFaceTurnedByXAsItIsOnTheSideItNowLooksToward() {
    // The north face turned over by x 180 looks south, and the texture is upright on a south face:
    // its top left is at the west and the top.
    String north =
        "{'textures':{'t':'test:quad'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
            + "'faces':{'north':{'texture':'#t'}}}]}";

    byte[] rows = image(archive(",'x':180,'uvlock':true", north), View.ISO);

    // The south face is lit at 80 percent.
    assertEquals(0xCC0000, at(rows, View.ISO, X + 0.25, 0.75, Z + 1));
    assertEquals(0x00CC00, at(rows, View.ISO, X + 0.75, 0.75, Z + 1));
    assertEquals(0x0000CC, at(rows, View.ISO, X + 0.25, 0.25, Z + 1));
    assertEquals(0xCCCC00, at(rows, View.ISO, X + 0.75, 0.25, Z + 1));
  }

  @Test
  void uvlockMovesThePartOfTheTextureAPartialFaceShowsWithTheFace() {
    // A stair's step: its top covers the north half of the cell and shows the top half of the
    // texture. A turn puts the top on the east, south or west half, and the texture stays where it
    // was, so the top shows the part of the texture that lies there: the east half shows the right
    // column, the south half the bottom row and the west half the left column.
    String step = upFace("[0,8,0]", "[16,16,8]", "");

    var expected =
        Map.of(
            0, List.of(A, B, SKY, SKY),
            90, List.of(SKY, B, D, SKY),
            180, List.of(SKY, SKY, D, C),
            270, List.of(A, SKY, SKY, C));

    for (var entry : expected.entrySet()) {
      byte[] rows = image(archive(",'y':" + entry.getKey() + ",'uvlock':true", step), View.TOP);

      assertEquals(entry.getValue(), quarters(rows), "y " + entry.getKey());
    }
  }

  @Test
  void aPixelOfATextureWithLessAlphaThan128LetsTheRayThrough() {
    // Alpha 127 is clear and alpha 128 is drawn, whatever the color.
    byte[] edge = TestPng.rgba(2, 2, 0x7FFF0000, 0x8000FF00, 0xFF0000FF, 0x00FFFF00).build();

    byte[] rows = image(archive("", wholeCube("")).texture("test:quad", edge), View.TOP);

    assertEquals(List.of(SKY, B, SKY, C), quarters(rows));
  }

  @Test
  void aTextureThatCannotBeReadShowsTheMissingTextureColor() {
    byte[] rows = image(archive("", wholeCube("")).texture("test:quad"), View.TOP);

    assertEquals(List.of(MAGENTA, MAGENTA, MAGENTA, MAGENTA), quarters(rows));
  }

  @Test
  void aTintShowsOverTheTexturePixelOfAPlanCell() {
    var units = new ArrayList<>(corners());
    units.add(List.of(new Cell(new Position(12, 0, 2), AIR, THING)));

    byte[] rows =
        TinyScene.draw(
            around(blockAt(THING, 0, 0, NORTH_EAST)),
            units,
            View.TOP,
            ImageKind.CHANGE,
            archive("", wholeCube("")).drawings()::of);

    // A is FF0000, and the green 33CC66 at 40 percent over it is AD5128.
    assertEquals(0xAD5128, at(rows, View.TOP, X + 0.25, 1, Z + 0.25));
  }
}
