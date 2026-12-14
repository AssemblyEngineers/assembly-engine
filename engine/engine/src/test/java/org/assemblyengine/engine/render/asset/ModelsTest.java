package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.render.raster.Drawing;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.engine.render.raster.Pose;
import org.assemblyengine.engine.render.raster.RasterProbe;
import org.assemblyengine.engine.render.raster.Texture;
import org.junit.jupiter.api.Test;

/// Pins the rectangles a model gives a cell: the geometry of each face after the element's turn and
/// the variant's, which faces are drawn at all, the texture positions `uvlock` gives a face as the
/// 1.20.1 game does, and that a number of any size converts before any arithmetic on it.
class ModelsTest {
  private static final Texture TEXTURE = Texture.solid(0x123456);
  private static final AssetJson.Num HUGE = new AssetJson.Num("1e2147483647");
  private static final AssetJson.Num HUGE_NEGATIVE = new AssetJson.Num("-1e2147483647");
  // 10^-2147483647, all but zero, and 10^2147483648, the least scale an int holds, which is huge.
  private static final AssetJson.Num TINY = new AssetJson.Num("1e-2147483647");
  private static final AssetJson.Num LEAST_SCALE = new AssetJson.Num("1e2147483648");

  private static AssetJson.Num number(int value) {
    return new AssetJson.Num(Integer.toString(value));
  }

  private static List<AssetJson.Num> numbers(int x, int y, int z) {
    return List.of(number(x), number(y), number(z));
  }

  private static ModelElement.Face face() {
    return new ModelElement.Face("t", "minecraft:t", List.of(), "", 0, -1);
  }

  // An element from (0, 0, 0) to the corner given with a face on each side named.
  private static ModelElement element(
      List<AssetJson.Num> from,
      List<AssetJson.Num> to,
      ModelElement.Rotation rotation,
      String... sides) {
    var faces = new LinkedHashMap<String, ModelElement.Face>();
    for (String side : sides) {
      faces.put(side, face());
    }

    return new ModelElement(from, to, true, rotation, faces, true);
  }

  private static Drawing draw(Orientation orientation, ModelElement... elements) {
    return Models.draw(
        List.of(new SelectedModel("t:m", orientation, List.of(elements))), (_, _) -> TEXTURE);
  }

  private static final Orientation UNTURNED = new Orientation(0, 0, false);
  private static final ModelElement.Rotation NONE = new ModelElement.None();
  private static final String[] SIDES = {"down", "up", "north", "south", "west", "east"};

  private static ModelElement cube(ModelElement.Rotation rotation) {
    return element(numbers(0, 0, 0), numbers(16, 16, 16), rotation, SIDES);
  }

  // The size of a rectangle's top edge in cells: one over the length of its position's gradient.
  private static double acrossLength(Drawing.Quad quad) {
    Drawing.Affine across = quad.across();
    return 1
        / Math.sqrt(across.x() * across.x() + across.y() * across.y() + across.z() * across.z());
  }

  @Test
  void aNumberOfAnySizeIsHeldToTheLimitAndNeverThrows() {
    assertEquals(1 << 20, Models.number(HUGE), 0);
    assertEquals(-(1 << 20), Models.number(HUGE_NEGATIVE), 0);
    assertEquals(0, Models.number(TINY), 0);
    assertEquals(1 << 20, Models.number(LEAST_SCALE), 0);
    assertEquals(22.5, Models.number(new AssetJson.Num("22.5")), 0);
    assertEquals(100_000, Models.number(new AssetJson.Num("1e5")), 0);
    assertEquals(0.0625, Models.number(new AssetJson.Num("0.0625")), 0);
  }

  @Test
  void aScaleNearTheLimitOfAnIntInAnyNumberOfAModelStillDraws() {
    // BigDecimal's add and multiply throw ArithmeticException at these scales, so any arithmetic
    // on a number as it was read would end the run.
    List<AssetJson.Num> extreme = List.of(HUGE, TINY, LEAST_SCALE);
    for (AssetJson.Num number : extreme) {
      var faces = new LinkedHashMap<String, ModelElement.Face>();
      faces.put(
          "up",
          new ModelElement.Face(
              "t", "minecraft:t", List.of(number, number, number, number), "", 0, -1));

      var turn = new ModelElement.About(List.of(number, number, number), "y", number, true);

      var element =
          new ModelElement(
              List.of(HUGE_NEGATIVE, HUGE_NEGATIVE, HUGE_NEGATIVE),
              List.of(HUGE, HUGE, HUGE),
              true,
              turn,
              faces,
              false);

      Drawing drawing = draw(new Orientation(Integer.MIN_VALUE, Integer.MAX_VALUE, true), element);

      assertEquals(1, drawing.quads().size());
      Drawing.Quad quad = drawing.quads().getFirst();
      for (double value :
          new double[] {
            quad.normal().x(), quad.normal().y(), quad.normal().z(), quad.offset(),
            quad.across().constant(), quad.down().constant(), quad.u().constant(),
                quad.v().constant()
          }) {
        assertTrue(Double.isFinite(value), "finite: " + value);
      }
    }
  }

  @Test
  void aFallbackIsTheSixFacesOfAUnitCubeInOneColor() {
    Drawing fallback = CellDrawings.FALLBACK;

    assertTrue(fallback.fallback());
    assertEquals(6, fallback.quads().size());

    Set<Face> sides = EnumSet.noneOf(Face.class);
    for (Drawing.Quad quad : fallback.quads()) {
      sides.add(quad.side());
      assertEquals(0xFFFF00FF, RasterProbe.sample(quad.texture(), 0.5, 0.5));
      // A unit cube's face is at 1 on the side of a positive direction and at 0 on the other.
      Pose.Vec toward = quad.normal();
      assertEquals(toward.x() + toward.y() + toward.z() > 0 ? 1 : 0, quad.offset(), 0);
      assertEquals(1, Math.abs(toward.x()) + Math.abs(toward.y()) + Math.abs(toward.z()), 0);
      assertEquals(1, acrossLength(quad), 0);
    }

    assertEquals(EnumSet.allOf(Face.class), sides);
  }

  @Test
  void aQuarterTurnOfTheVariantKeepsTheCubeExactlyOnTheGridAndMovesNorthToEast() {
    Drawing drawing = draw(new Orientation(0, 90, false), cube(NONE));

    // The model's north face, first of the faces drawn in the order of `SIDES` that looks north.
    Drawing.Quad north = drawing.quads().get(2);
    assertEquals(Face.EAST, north.side());
    assertEquals(1, north.normal().x(), 0);
    assertEquals(0, north.normal().y(), 0);
    assertEquals(0, north.normal().z(), 0);
    assertEquals(1, north.offset(), 0);
  }

  @Test
  void aVariantTurnsAboutXBeforeItTurnsAboutY() {
    // An axis=x log: x 90 takes the top to the north, and then y 90 takes the north to the east.
    // Turned the other way round the top would stay the top under y and go north under x.
    Drawing drawing = draw(new Orientation(90, 90, false), cube(NONE));

    assertEquals(Face.EAST, drawing.quads().get(1).side());
    assertEquals(Face.DOWN, drawing.quads().get(2).side());
    assertEquals(Face.WEST, drawing.quads().get(0).side());
    assertEquals(Face.UP, drawing.quads().get(3).side());
  }

  @Test
  void anElementIsTurnedByItsOwnRotationBeforeTheVariantTurnsTheModel() {
    // A wall torch: the element leans 22.5 degrees about z and the variant y 90 turns the model.
    // The top leans to the west first, and the variant then takes the west to the north.
    var lean = new ModelElement.About(numbers(8, 8, 8), "z", new AssetJson.Num("22.5"), false);

    Drawing drawing = draw(new Orientation(0, 90, false), cube(lean));

    Pose.Vec top = drawing.quads().get(1).normal();
    assertEquals(0, top.x(), 1e-12);
    assertEquals(Math.cos(Math.toRadians(22.5)), top.y(), 1e-12);
    assertEquals(-Math.sin(Math.toRadians(22.5)), top.z(), 1e-12);
  }

  @Test
  void aVariantXOf90TakesTheTopOfTheModelToTheNorth() {
    Drawing drawing = draw(new Orientation(90, 0, false), cube(NONE));

    assertEquals(Face.NORTH, drawing.quads().get(1).side());
    assertEquals(Face.DOWN, drawing.quads().get(2).side());
    assertEquals(Face.SOUTH, drawing.quads().get(0).side());
    assertEquals(Face.UP, drawing.quads().get(3).side());
  }

  @Test
  void anElementRotationAboutAnAxisIsRightHanded() {
    // Counterclockwise about the positive y axis seen from above takes east to north, up to
    // nothing about y, and north to west.
    var turn = new ModelElement.About(numbers(8, 8, 8), "y", number(90), false);

    Drawing drawing = draw(UNTURNED, cube(turn));

    assertEquals(Face.NORTH, drawing.quads().get(5).side());
    assertEquals(Face.WEST, drawing.quads().get(2).side());
    assertEquals(Face.UP, drawing.quads().get(1).side());
  }

  // The sides of a drawing's rectangles, which for a cube are in the order of `SIDES`.
  private static List<Face> sides(Drawing drawing) {
    return drawing.quads().stream().map(Drawing.Quad::side).toList();
  }

  /// A face turned exactly 45 degrees looks as nearly toward two sides, and the game's float
  /// corners decide which (`GameSidesTest` has the cases read from the game). About x by 45 around
  /// the middle of the cell they give the side the face turns toward: right-handed, down toward
  /// north, up toward south, north toward up and south toward down; west and east keep their sides.
  @Test
  void aFaceTurned45DegreesAboutXTakesTheSideItTurnsToward() {
    var turn = new ModelElement.About(numbers(8, 8, 8), "x", number(45), false);

    Drawing drawing = draw(UNTURNED, cube(turn));

    assertEquals(
        List.of(Face.NORTH, Face.SOUTH, Face.UP, Face.DOWN, Face.WEST, Face.EAST), sides(drawing));
  }

  /// About y by 45 with `rescale` at (3, 5, 11), south takes east, west south and east north, the
  /// sides they turn toward, and down and up keep their sides. North turns toward west but takes
  /// north: the game's float corners round that tie the other way.
  @Test
  void aFaceTurned45DegreesAboutYTakesTheSideTheGameRoundsItTo() {
    var turn = new ModelElement.About(numbers(3, 5, 11), "y", number(45), true);

    Drawing drawing = draw(UNTURNED, cube(turn));

    assertEquals(
        List.of(Face.DOWN, Face.UP, Face.NORTH, Face.EAST, Face.SOUTH, Face.NORTH), sides(drawing));
  }

  /// About z by 45, up turns toward west, west toward down and east toward up, and north and south
  /// keep their sides. The variant's y of 90 then takes west to north, north to east and south to
  /// west. Down turns toward east, which the variant takes to south, but the game's float corners
  /// round it to down.
  @Test
  void aFaceTurned45DegreesAboutZTakesTheSideTheGameRoundsItToAfterTheVariantTurnsIt() {
    var turn = new ModelElement.About(numbers(8, 8, 8), "z", number(45), false);

    Drawing drawing = draw(new Orientation(0, 90, false), cube(turn));

    assertEquals(
        List.of(Face.DOWN, Face.NORTH, Face.EAST, Face.WEST, Face.DOWN, Face.UP), sides(drawing));
  }

  /// About x by -45 each face turns the other way from 45: down toward south, up toward north,
  /// north toward down and south toward up.
  @Test
  void aFaceTurnedMinus45DegreesTakesTheSideItTurnsToward() {
    var turn = new ModelElement.About(numbers(8, 8, 8), "x", number(-45), false);

    Drawing drawing = draw(UNTURNED, cube(turn));

    assertEquals(
        List.of(Face.SOUTH, Face.NORTH, Face.DOWN, Face.UP, Face.WEST, Face.EAST), sides(drawing));
  }

  /// A face turned 22.5 degrees still looks most nearly toward its own side, so it keeps it.
  @Test
  void aFaceTurnedLessThan45DegreesKeepsItsSide() {
    var turn = new ModelElement.About(numbers(8, 8, 8), "y", new AssetJson.Num("22.5"), false);

    Drawing drawing = draw(UNTURNED, cube(turn));

    assertEquals(
        List.of(Face.DOWN, Face.UP, Face.NORTH, Face.SOUTH, Face.WEST, Face.EAST), sides(drawing));
  }

  /// The axis is read without regard to case, as the game reads it, for the side as for the turn.
  @Test
  void anUppercaseAxisTurnsTheSideAsItsLowercaseDoes() {
    var turn = new ModelElement.About(numbers(8, 8, 8), "X", number(45), false);

    Drawing drawing = draw(UNTURNED, cube(turn));

    assertEquals(
        List.of(Face.NORTH, Face.SOUTH, Face.UP, Face.DOWN, Face.WEST, Face.EAST), sides(drawing));
  }

  @Test
  void anAxisThatIsNotXYOrZTurnsNothing() {
    var turn = new ModelElement.About(numbers(8, 8, 8), "w", number(45), true);

    Drawing turned = draw(UNTURNED, cube(turn));

    assertEquals(draw(UNTURNED, cube(NONE)), turned);
  }

  @Test
  void rescaleWidensTheTurnedFacesByOneOverTheCosineOfTheAngle() {
    var plain = new ModelElement.About(numbers(8, 8, 8), "y", number(45), false);
    var rescaled = new ModelElement.About(numbers(8, 8, 8), "y", number(45), true);

    Drawing.Quad without = draw(UNTURNED, cube(plain)).quads().get(1);
    Drawing.Quad with = draw(UNTURNED, cube(rescaled)).quads().get(1);

    assertEquals(1, acrossLength(without), 1e-12);
    assertEquals(Math.sqrt(2), acrossLength(with), 1e-12);
  }

  @Test
  void rescaleWithAnAngleBeyond45DegreesScalesAsAt45() {
    var rescaled = new ModelElement.About(numbers(8, 8, 8), "x", number(300), true);

    Drawing.Quad quad = draw(UNTURNED, cube(rescaled)).quads().get(1);

    // The angle is folded to -60 and held to -45, and the x axis is not scaled.
    assertEquals(1, acrossLength(quad), 1e-12);

    Drawing.Quad north = draw(UNTURNED, cube(rescaled)).quads().get(2);

    assertEquals(
        Math.sqrt(2),
        1 / Math.hypot(north.down().x(), Math.hypot(north.down().y(), north.down().z())),
        1e-12);
  }

  @Test
  void aFaceNamedForNoSideAndAnElementWithNoFacesDrawNothing() {
    Drawing named =
        draw(UNTURNED, element(numbers(0, 0, 0), numbers(16, 16, 16), NONE, "top", "Up"));
    Drawing none = draw(UNTURNED, element(numbers(0, 0, 0), numbers(16, 16, 16), NONE));

    assertTrue(named.quads().isEmpty());
    assertTrue(none.quads().isEmpty());
    assertFalse(named.fallback());
  }

  @Test
  void aFlatElementDrawsOnlyTheFacesThatHaveArea() {
    // A plane in z at 8: its sides north and south have area and the other four have none.
    Drawing drawing = draw(UNTURNED, element(numbers(0, 0, 8), numbers(16, 16, 8), NONE, SIDES));

    assertEquals(
        List.of(Face.NORTH, Face.SOUTH), drawing.quads().stream().map(Drawing.Quad::side).toList());
  }

  // The texture position a rectangle gives a point of the cell given in sixteenths, as left and
  // top.
  private static List<Double> texturePosition(Drawing.Quad quad, double x, double y, double z) {
    double u = RasterProbe.at(quad.u(), x / 16.0, y / 16.0, z / 16.0);
    double v = RasterProbe.at(quad.v(), x / 16.0, y / 16.0, z / 16.0);
    return List.of(u * 16, v * 16);
  }

  private static void assertPosition(List<Double> expected, List<Double> actual, String side) {
    assertEquals(expected.get(0), actual.get(0), 1e-9, side + " left");
    assertEquals(expected.get(1), actual.get(1), 1e-9, side + " top");
  }

  @Test
  void withoutUvEachSideShowsThePartOfTheTextureThatMatchesItsPlaceInTheBlock() {
    // The box from (2, 3, 5) to (7, 11, 13), off center on every axis so that no side's formula
    // can pass for another's. Each side's top left corner as seen from outside shows the texture
    // position the game's default gives, and so does its bottom right corner.
    Drawing drawing = draw(UNTURNED, element(numbers(2, 3, 5), numbers(7, 11, 13), NONE, SIDES));

    // For each side in the order of `SIDES`: the two corners, then the texture left, top, right,
    // bottom.
    int[][] corners = {
      {2, 3, 13, 7, 3, 5, 2, 3, 7, 11}, // down
      {2, 11, 5, 7, 11, 13, 2, 5, 7, 13}, // up
      {7, 11, 5, 2, 3, 5, 9, 5, 14, 13}, // north
      {2, 11, 13, 7, 3, 13, 2, 5, 7, 13}, // south
      {2, 11, 5, 2, 3, 13, 5, 5, 13, 13}, // west
      {7, 11, 13, 7, 3, 5, 3, 5, 11, 13}, // east
    };

    for (int i = 0; i < SIDES.length; i++) {
      int[] c = corners[i];
      Drawing.Quad quad = drawing.quads().get(i);

      assertPosition(
          List.of((double) c[6], (double) c[7]), texturePosition(quad, c[0], c[1], c[2]), SIDES[i]);
      assertPosition(
          List.of((double) c[8], (double) c[9]), texturePosition(quad, c[3], c[4], c[5]), SIDES[i]);
    }
  }

  // A full cube with only its up face, which has the uv given (none when empty) and the rotation.
  private static ModelElement upFace(
      ModelElement.Rotation rotation, List<AssetJson.Num> uv, int degrees) {
    return oneFace("up", rotation, uv, degrees);
  }

  // A full cube with only the face named, which has the uv given (none when empty) and the
  // rotation.
  private static ModelElement oneFace(
      String side, ModelElement.Rotation rotation, List<AssetJson.Num> uv, int degrees) {
    var faces = new LinkedHashMap<String, ModelElement.Face>();
    faces.put(side, new ModelElement.Face("t", "minecraft:t", uv, "", degrees, -1));

    return new ModelElement(numbers(0, 0, 0), numbers(16, 16, 16), true, rotation, faces, true);
  }

  // A partial uv that runs forward on both axes and is off center on each, so a lock that moves it
  // by the wrong turn shows another part of the texture.
  private static final List<AssetJson.Num> PARTIAL =
      List.of(number(2), number(3), number(9), number(14));

  // Each corner is a point of the cell in sixteenths, then the texture left and top the game's
  // `FaceBakery.bakeQuad` gives the vertex there.
  private static void assertCorners(Drawing.Quad quad, double[][] corners) {
    for (double[] c : corners) {
      assertPosition(
          List.of(c[3], c[4]),
          texturePosition(quad, c[0], c[1], c[2]),
          "(" + c[0] + ", " + c[1] + ", " + c[2] + ")");
    }
  }

  /// At x 0 and y 0, `BlockMath.getUVLockTransform` moves nothing, and `FaceBakery.recomputeUVs`
  /// gives the face the rotation `floorMod(-90, 360)`, 270, by its `-atan2`. So the face shows what
  /// a rotation of 270 shows without the lock: by `BlockFaceUV.getU` and `getV` at 270, the up
  /// face's first corner, the northwest, shows the texture's top right (16, 0), and its third, the
  /// southeast, shows the bottom left (0, 16).
  @Test
  void uvlockWithNoTurnTakesTheNegativeOfAFacesRotation() {
    Drawing.Quad quad =
        draw(new Orientation(0, 0, true), upFace(NONE, List.of(), 90)).quads().getFirst();

    assertPosition(List.of(16.0, 0.0), texturePosition(quad, 0, 16, 0), "northwest");
    assertPosition(List.of(0.0, 16.0), texturePosition(quad, 16, 16, 16), "southeast");
  }

  /// Under y 90, `BlockMath.getUVLockTransform` moves a position (u, v) of the up face's texture to
  /// (16 - v, u). `FaceBakery.recomputeUVs` moves the corners of `[11, 1, 3, 7]` to (15, 11) and
  /// (9, 3). Left to right still runs backward, 15 to 9, but top to bottom ran forward, 1 to 7, and
  /// now runs 11 to 3, so it swaps the two: the uv is `[15, 3, 9, 11]`, with the rotation
  /// `floorMod(-90, 360)`, 270. The variant takes the face's first corner from the northwest to the
  /// northeast, which by `BlockFaceUV.getU` and `getV` at 270 shows (9, 3), and its third to the
  /// southwest, which shows (15, 11).
  @Test
  void uvlockKeepsTheDirectionOfEachAxisOfABackwardUvItTurnsAQuarter() {
    List<AssetJson.Num> uv = List.of(number(11), number(1), number(3), number(7));

    Drawing.Quad quad = draw(new Orientation(0, 90, true), upFace(NONE, uv, 0)).quads().getFirst();

    assertPosition(List.of(9.0, 3.0), texturePosition(quad, 16, 16, 0), "northeast");
    assertPosition(List.of(15.0, 11.0), texturePosition(quad, 0, 16, 16), "southwest");
  }

  /// Under y 90, the same move takes the corners of `[3, 1, 11, 7]` to (15, 3) and (9, 11). Top to
  /// bottom still runs forward, 3 to 11, but left to right ran forward, 3 to 11, and now runs 15 to
  /// 9, so `FaceBakery.recomputeUVs` swaps the two: the uv is `[9, 3, 15, 11]`, with the rotation
  /// 270. The face's first corner, now at the northeast, shows (15, 3), and its third, now at the
  /// southwest, shows (9, 11).
  @Test
  void uvlockSwapsTheLeftAndRightOfAForwardUvItTurnsAQuarter() {
    List<AssetJson.Num> uv = List.of(number(3), number(1), number(11), number(7));

    Drawing.Quad quad = draw(new Orientation(0, 90, true), upFace(NONE, uv, 0)).quads().getFirst();

    assertPosition(List.of(15.0, 3.0), texturePosition(quad, 16, 16, 0), "northeast");
    assertPosition(List.of(9.0, 11.0), texturePosition(quad, 0, 16, 16), "southwest");
  }

  /// `BlockMath.getUVLockTransform` reads only the variant's turn and the side the face is named
  /// for, never the element's own rotation. So at x 0 and y 0 an up face turned by its element -45
  /// about x, whose nearest side is a tie of up and north, shows its texture as it would with no
  /// lock: the element takes its northwest corner (0, 16, 0) to (0, 8, 8 - 8 sqrt 2), which shows
  /// (0, 0), and its southeast corner (16, 16, 16) to (16, 8 + 8 sqrt 2, 8), which shows (16, 16).
  @Test
  void uvlockLocksAFaceTurnedByItsElementByTheVariantTurnAlone() {
    var minus45 = new ModelElement.About(numbers(8, 8, 8), "x", number(-45), false);

    Drawing.Quad quad =
        draw(new Orientation(0, 0, true), upFace(minus45, List.of(), 0)).quads().getFirst();

    double reach = 8 * StrictMath.sqrt(2);

    assertPosition(List.of(0.0, 0.0), texturePosition(quad, 0, 8, 8 - reach), "northwest");
    assertPosition(List.of(16.0, 16.0), texturePosition(quad, 16, 8 + reach, 8), "southeast");
  }

  /// The same element under y 90, where the lock is not the identity, so it can only be read from
  /// the side the face is named for, up, and not from the side it is drawn toward. The game's
  /// `FaceBakery.bakeQuad` puts the four corners at (8 + 8 sqrt 2, 8, 0), (8, 8 + 8 sqrt 2, 0), (8,
  /// 8 + 8 sqrt 2, 16) and (8 + 8 sqrt 2, 8, 16), showing (16, 0), (0, 0), (0, 16) and (16, 16).
  @Test
  void uvlockReadsTheNamedSideOfAFaceTurnedByItsElementUnderAYTurn() {
    var minus45 = new ModelElement.About(numbers(8, 8, 8), "x", number(-45), false);

    Drawing.Quad quad =
        draw(new Orientation(0, 90, true), upFace(minus45, List.of(), 0)).quads().getFirst();

    double reach = 8 + 8 * StrictMath.sqrt(2);

    assertCorners(
        quad,
        new double[][] {
          {reach, 8, 0, 16, 0}, {8, reach, 0, 0, 0}, {8, reach, 16, 0, 16}, {reach, 8, 16, 16, 16}
        });
  }

  /// Under x 90 a north face with `uv` `[2, 3, 9, 14]` is drawn toward down, and the lock is read
  /// from north, the side it is named for. The game's `FaceBakery.bakeQuad` shows (7, 2), (7, 13),
  /// (14, 13) and (14, 2) at the corners (0, 0, 16), (0, 0, 0), (16, 0, 0) and (16, 0, 16).
  @Test
  void uvlockReadsTheSideAFaceIsNamedForUnderAnXTurn() {
    Drawing.Quad quad =
        draw(new Orientation(90, 0, true), oneFace("north", NONE, PARTIAL, 0)).quads().getFirst();

    assertEquals(Face.DOWN, quad.side());
    assertCorners(
        quad,
        new double[][] {
          {0, 0, 16, 7, 2}, {0, 0, 0, 7, 13}, {16, 0, 0, 14, 13}, {16, 0, 16, 14, 2}
        });
  }

  /// Under y 90 the lock of a north face, now looking east, is the identity, so the game's
  /// `FaceBakery.bakeQuad` draws it as it draws it unlocked: (2, 3), (2, 14), (9, 14) and (9, 3) at
  /// the corners (16, 16, 16), (16, 0, 16), (16, 0, 0) and (16, 16, 0).
  @Test
  void uvlockDrawsANorthFaceUnderAYTurnAsItIsUnlocked() {
    Drawing.Quad quad =
        draw(new Orientation(0, 90, true), oneFace("north", NONE, PARTIAL, 0)).quads().getFirst();

    assertCorners(
        quad,
        new double[][] {
          {16, 16, 16, 2, 3}, {16, 0, 16, 2, 14}, {16, 0, 0, 9, 14}, {16, 16, 0, 9, 3}
        });
  }

  /// Under y 90 the lock of a west face, now looking north, is the identity, so the game's
  /// `FaceBakery.bakeQuad` draws it as it draws it unlocked: (2, 3), (2, 14), (9, 14) and (9, 3) at
  /// the corners (16, 16, 0), (16, 0, 0), (0, 0, 0) and (0, 16, 0).
  @Test
  void uvlockDrawsAWestFaceUnderAYTurnAsItIsUnlocked() {
    Drawing.Quad quad =
        draw(new Orientation(0, 90, true), oneFace("west", NONE, PARTIAL, 0)).quads().getFirst();

    assertCorners(
        quad,
        new double[][] {{16, 16, 0, 2, 3}, {16, 0, 0, 2, 14}, {0, 0, 0, 9, 14}, {0, 16, 0, 9, 3}});
  }

  /// Under y 90 the lock turns a down face's texture a quarter. The game's `FaceBakery.bakeQuad`
  /// shows (3, 7), (3, 14), (14, 14) and (14, 7) at the corners (0, 0, 16), (0, 0, 0), (16, 0, 0)
  /// and (16, 0, 16).
  @Test
  void uvlockTurnsADownFaceUnderAYTurn() {
    Drawing.Quad quad =
        draw(new Orientation(0, 90, true), oneFace("down", NONE, PARTIAL, 0)).quads().getFirst();

    assertCorners(
        quad,
        new double[][] {
          {0, 0, 16, 3, 7}, {0, 0, 0, 3, 14}, {16, 0, 0, 14, 14}, {16, 0, 16, 14, 7}
        });
  }

  // An element with a face on every side, each with the uv given (none when empty).
  private static ModelElement boxWithUv(
      List<AssetJson.Num> from, List<AssetJson.Num> to, List<AssetJson.Num> uv) {
    var faces = new LinkedHashMap<String, ModelElement.Face>();
    for (String side : SIDES) {
      faces.put(side, new ModelElement.Face("t", "minecraft:t", uv, "", 0, -1));
    }

    return new ModelElement(from, to, true, NONE, faces, true);
  }

  // The rectangle looks the side given, lies on the plane of its corners, holds every corner, and
  // shows at each corner the texture left and top given. Each corner is a point of the cell in
  // sixteenths, then the texture left and top the game's `FaceBakery.bakeQuad` gives the vertex.
  private static void assertBaked(Drawing.Quad quad, Face side, double[][] corners) {
    assertEquals(side, quad.side());

    for (double[] c : corners) {
      double x = c[0] / 16.0;
      double y = c[1] / 16.0;
      double z = c[2] / 16.0;
      String where = side + " (" + c[0] + ", " + c[1] + ", " + c[2] + ")";

      assertEquals(
          quad.offset(),
          quad.normal().x() * x + quad.normal().y() * y + quad.normal().z() * z,
          1e-9,
          where + " plane");

      for (double along :
          new double[] {
            RasterProbe.at(quad.across(), x, y, z), RasterProbe.at(quad.down(), x, y, z)
          }) {
        assertTrue(along > -1e-9 && along < 1 + 1e-9, where + " within the rectangle");
      }
    }

    assertCorners(quad, corners);
  }

  private static void assertBoxBaked(Drawing drawing, Face[] sides, double[][][] corners) {
    assertEquals(SIDES.length, drawing.quads().size());
    for (int i = 0; i < SIDES.length; i++) {
      assertBaked(drawing.quads().get(i), sides[i], corners[i]);
    }
  }

  /// With `from` past `to` on x only, the game's `FaceBakery.bakeQuad` takes the corners of each
  /// face from `from` and `to` as they stand, so west is on the plane of `from` and east on that of
  /// `to`, and a face whose plane holds the x axis looks the other way: down looks up, up looks
  /// down, north looks south and south looks north. The `uv` starts at the corner `from` names, so
  /// the texture runs the other way along x.
  @Test
  void aFromPastItsToOnXDrawsEachFaceWhereTheGameBakesIt() {
    Drawing drawing = draw(UNTURNED, boxWithUv(numbers(10, 3, 4), numbers(2, 11, 12), PARTIAL));

    assertBoxBaked(
        drawing,
        new Face[] {Face.UP, Face.DOWN, Face.SOUTH, Face.NORTH, Face.WEST, Face.EAST},
        new double[][][] {
          {{2, 3, 4, 9, 14}, {2, 3, 12, 9, 3}, {10, 3, 12, 2, 3}, {10, 3, 4, 2, 14}}, // down
          {{2, 11, 12, 9, 14}, {2, 11, 4, 9, 3}, {10, 11, 4, 2, 3}, {10, 11, 12, 2, 14}}, // up
          {{2, 11, 4, 2, 3}, {2, 3, 4, 2, 14}, {10, 3, 4, 9, 14}, {10, 11, 4, 9, 3}}, // north
          {{10, 11, 12, 2, 3}, {10, 3, 12, 2, 14}, {2, 3, 12, 9, 14}, {2, 11, 12, 9, 3}}, // south
          {{10, 11, 4, 2, 3}, {10, 3, 4, 2, 14}, {10, 3, 12, 9, 14}, {10, 11, 12, 9, 3}}, // west
          {{2, 11, 12, 2, 3}, {2, 3, 12, 2, 14}, {2, 3, 4, 9, 14}, {2, 11, 4, 9, 3}}, // east
        });
  }

  /// With `from` past `to` on y only, down is on the plane of `from` and up on that of `to`, and
  /// the faces whose plane holds the y axis look the other way: north looks south, south looks
  /// north, west looks east and east looks west.
  @Test
  void aFromPastItsToOnYDrawsEachFaceWhereTheGameBakesIt() {
    Drawing drawing = draw(UNTURNED, boxWithUv(numbers(2, 11, 4), numbers(10, 3, 12), PARTIAL));

    assertBoxBaked(
        drawing,
        new Face[] {Face.DOWN, Face.UP, Face.SOUTH, Face.NORTH, Face.EAST, Face.WEST},
        new double[][][] {
          {{2, 11, 12, 2, 3}, {2, 11, 4, 2, 14}, {10, 11, 4, 9, 14}, {10, 11, 12, 9, 3}}, // down
          {{2, 3, 4, 2, 3}, {2, 3, 12, 2, 14}, {10, 3, 12, 9, 14}, {10, 3, 4, 9, 3}}, // up
          {{2, 11, 4, 9, 14}, {2, 3, 4, 9, 3}, {10, 3, 4, 2, 3}, {10, 11, 4, 2, 14}}, // north
          {{10, 11, 12, 9, 14}, {10, 3, 12, 9, 3}, {2, 3, 12, 2, 3}, {2, 11, 12, 2, 14}}, // south
          {{2, 11, 12, 9, 14}, {2, 3, 12, 9, 3}, {2, 3, 4, 2, 3}, {2, 11, 4, 2, 14}}, // west
          {{10, 11, 4, 9, 14}, {10, 3, 4, 9, 3}, {10, 3, 12, 2, 3}, {10, 11, 12, 2, 14}}, // east
        });
  }

  /// With `from` past `to` on every axis, each face is on the plane of the opposite side of the box
  /// and looks the way its name says, since the swaps along a face come in pairs.
  @Test
  void aFromPastItsToOnEveryAxisDrawsEachFaceWhereTheGameBakesIt() {
    Drawing drawing = draw(UNTURNED, boxWithUv(numbers(10, 11, 12), numbers(2, 3, 4), PARTIAL));

    assertBoxBaked(
        drawing,
        new Face[] {Face.DOWN, Face.UP, Face.NORTH, Face.SOUTH, Face.WEST, Face.EAST},
        new double[][][] {
          {{2, 11, 12, 9, 14}, {2, 11, 4, 9, 3}, {10, 11, 4, 2, 3}, {10, 11, 12, 2, 14}}, // down
          {{2, 3, 4, 9, 14}, {2, 3, 12, 9, 3}, {10, 3, 12, 2, 3}, {10, 3, 4, 2, 14}}, // up
          {{10, 11, 12, 9, 14}, {10, 3, 12, 9, 3}, {2, 3, 12, 2, 3}, {2, 11, 12, 2, 14}}, // north
          {{2, 11, 4, 9, 14}, {2, 3, 4, 9, 3}, {10, 3, 4, 2, 3}, {10, 11, 4, 2, 14}}, // south
          {{10, 11, 4, 9, 14}, {10, 3, 4, 9, 3}, {10, 3, 12, 2, 3}, {10, 11, 12, 2, 14}}, // west
          {{2, 11, 12, 9, 14}, {2, 3, 12, 9, 3}, {2, 3, 4, 2, 3}, {2, 11, 4, 2, 14}}, // east
        });
  }

  /// With no `uv`, the game takes a face's default from `from` and `to` as they stand, so the
  /// texture runs the other way along an axis that is swapped.
  @Test
  void aFromPastItsToWithoutUvShowsTheTextureWhereTheGameBakesIt() {
    Drawing onX = draw(UNTURNED, boxWithUv(numbers(10, 3, 4), numbers(2, 11, 12), List.of()));
    Drawing onEveryAxis =
        draw(UNTURNED, boxWithUv(numbers(10, 11, 12), numbers(2, 3, 4), List.of()));

    assertBaked(
        onX.quads().get(0),
        Face.UP,
        new double[][] {
          {2, 3, 4, 2, 12}, {2, 3, 12, 2, 4}, {10, 3, 12, 10, 4}, {10, 3, 4, 10, 12}
        });
    assertBaked(
        onX.quads().get(2),
        Face.SOUTH,
        new double[][] {
          {2, 11, 4, 14, 5}, {2, 3, 4, 14, 13}, {10, 3, 4, 6, 13}, {10, 11, 4, 6, 5}
        });
    assertBaked(
        onX.quads().get(4),
        Face.WEST,
        new double[][] {
          {10, 11, 4, 4, 5}, {10, 3, 4, 4, 13}, {10, 3, 12, 12, 13}, {10, 11, 12, 12, 5}
        });

    assertBaked(
        onEveryAxis.quads().get(0),
        Face.DOWN,
        new double[][] {
          {2, 11, 12, 2, 4}, {2, 11, 4, 2, 12}, {10, 11, 4, 10, 12}, {10, 11, 12, 10, 4}
        });
    assertBaked(
        onEveryAxis.quads().get(2),
        Face.NORTH,
        new double[][] {
          {10, 11, 12, 6, 5}, {10, 3, 12, 6, 13}, {2, 3, 12, 14, 13}, {2, 11, 12, 14, 5}
        });
    assertBaked(
        onEveryAxis.quads().get(1),
        Face.UP,
        new double[][] {
          {2, 3, 4, 2, 4}, {2, 3, 12, 2, 12}, {10, 3, 12, 10, 12}, {10, 3, 4, 10, 4}
        });
    assertBaked(
        onEveryAxis.quads().get(3),
        Face.SOUTH,
        new double[][] {
          {2, 11, 4, 2, 5}, {2, 3, 4, 2, 13}, {10, 3, 4, 10, 13}, {10, 11, 4, 10, 5}
        });
    assertBaked(
        onEveryAxis.quads().get(4),
        Face.WEST,
        new double[][] {
          {10, 11, 4, 4, 5}, {10, 3, 4, 4, 13}, {10, 3, 12, 12, 13}, {10, 11, 12, 12, 5}
        });
    assertBaked(
        onEveryAxis.quads().get(5),
        Face.EAST,
        new double[][] {
          {2, 11, 12, 4, 5}, {2, 3, 12, 4, 13}, {2, 3, 4, 12, 13}, {2, 11, 4, 12, 5}
        });
  }

  @Test
  void theRectanglesOfEveryModelAreDrawnInSelectionOrder() {
    var up = element(numbers(0, 0, 0), numbers(16, 16, 16), NONE, "up");
    var down = element(numbers(0, 0, 0), numbers(16, 16, 16), NONE, "down");

    Drawing drawing =
        Models.draw(
            List.of(
                new SelectedModel("t:a", UNTURNED, List.of(down)),
                new SelectedModel("t:b", UNTURNED, List.of(up))),
            (_, _) -> TEXTURE);

    assertEquals(
        List.of(Face.DOWN, Face.UP), drawing.quads().stream().map(Drawing.Quad::side).toList());
  }

  @Test
  void theFacesOfAnElementAreDrawnInTheOrderOfTheSidesWhateverOrderTheFileGives() {
    var element = element(numbers(0, 0, 0), numbers(16, 16, 16), NONE, "up", "down");

    assertEquals(List.of(Face.DOWN, Face.UP), sides(draw(UNTURNED, element)));
  }

  // A cube element with the faces given as pairs of a side and the cullface it names, in order.
  private static ModelElement culled(String... sidesAndCullfaces) {
    var faces = new LinkedHashMap<String, ModelElement.Face>();
    for (int i = 0; i < sidesAndCullfaces.length; i += 2) {
      faces.put(
          sidesAndCullfaces[i],
          new ModelElement.Face("t", "minecraft:t", List.of(), sidesAndCullfaces[i + 1], 0, -1));
    }

    return new ModelElement(numbers(0, 0, 0), numbers(16, 16, 16), true, NONE, faces, true);
  }

  @Test
  void theRectanglesAreDrawnByCullGroupBeforeTheirPlaceInTheFile() {
    // The groups are down, up, north, south, west, east, and then the faces with no cullface; a
    // cullface that names no side is none.
    var element =
        culled(
            "up", "",
            "south", "south",
            "down", "up",
            "north", "down",
            "west", "sideways",
            "east", "east");

    assertEquals(
        List.of(Face.NORTH, Face.DOWN, Face.SOUTH, Face.EAST, Face.UP, Face.WEST),
        sides(draw(UNTURNED, element)));
  }

  @Test
  void theVariantTurnsTheCullfaceOfEachFace() {
    var aroundY = culled("down", "north", "up", "south");
    var aroundX = culled("east", "up", "west", "down");

    assertEquals(List.of(Face.DOWN, Face.UP), sides(draw(UNTURNED, aroundY)));
    assertEquals(List.of(Face.UP, Face.DOWN), sides(draw(new Orientation(0, 180, false), aroundY)));
    assertEquals(List.of(Face.UP, Face.DOWN), sides(draw(new Orientation(0, 90, false), aroundY)));
    assertEquals(List.of(Face.WEST, Face.EAST), sides(draw(UNTURNED, aroundX)));
    assertEquals(
        List.of(Face.EAST, Face.WEST), sides(draw(new Orientation(180, 0, false), aroundX)));
  }

  @Test
  void aCullGroupHoldsTheRectanglesOfEveryModelInSelectionOrder() {
    var none = culled("up", "");
    var south = culled("south", "up");
    var north = culled("north", "up");

    Drawing drawing =
        Models.draw(
            List.of(
                new SelectedModel("t:a", UNTURNED, List.of(none, south)),
                new SelectedModel("t:b", UNTURNED, List.of(north))),
            (_, _) -> TEXTURE);

    assertEquals(List.of(Face.SOUTH, Face.NORTH, Face.UP), sides(drawing));
  }
}
