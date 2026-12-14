package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.engine.render.raster.Drawing;
import org.assemblyengine.engine.render.raster.Texture;
import org.junit.jupiter.api.Test;

/// Pins the light side of a face of an element turned 45 degrees to the one the 1.20.1 game gives
/// it. The game picks that side from the float rounding of the corners it bakes, so it depends on
/// the element's box, origin and `rescale` and on the variant, and the cases are read from the game
/// (`GameSidesTable`).
class GameSidesTest {
  private static final Texture TEXTURE = Texture.solid(0x123456);
  private static final String[] SIDES = {"down", "up", "north", "south", "west", "east"};
  private static final int ROWS = 216;
  private static final int QUARTERS = 4;
  private static final int FIRST_GROUP = 6;
  private static final int NO_LIMIT = -1;

  private static List<AssetJson.Num> numbers(String commaSeparated) {
    return Arrays.stream(commaSeparated.split(",", NO_LIMIT)).map(AssetJson.Num::new).toList();
  }

  private static ModelElement element(
      List<AssetJson.Num> from, List<AssetJson.Num> to, ModelElement.Rotation rotation) {
    var faces = new LinkedHashMap<String, ModelElement.Face>();
    for (String side : SIDES) {
      faces.put(side, new ModelElement.Face("t", "minecraft:t", List.of(), "", 0, -1));
    }

    return new ModelElement(from, to, true, rotation, faces, true);
  }

  /// The first letters of the sides of the rectangles drawn, in the order of the faces.
  private static String letters(Orientation orientation, ModelElement element) {
    Drawing drawing =
        Models.draw(
            List.of(new SelectedModel("t:m", orientation, List.of(element))), (_, _) -> TEXTURE);

    var letters = new StringBuilder();
    for (Drawing.Quad quad : drawing.quads()) {
      letters.append(quad.side().name().charAt(0));
    }

    return letters.toString();
  }

  /// Every face of every row takes the side the game gave it, at each of the sixteen variants. The
  /// rows give vanilla elements the engine once drew with another side than the game's, and a grid
  /// over the three axes, both angles and both `rescale` values.
  @Test
  void everyFaceTakesTheSideTheGameGivesIt() {
    var mismatches = new ArrayList<String>();
    List<String> rows = GameSidesTable.ROWS.lines().toList();

    for (int row = 0; row < rows.size(); row++) {
      String[] cells = rows.get(row).split(" ", NO_LIMIT);
      var turn =
          new ModelElement.About(
              numbers(cells[5]), cells[0], new AssetJson.Num(cells[1]), cells[2].equals("r"));
      ModelElement element = element(numbers(cells[3]), numbers(cells[4]), turn);

      for (int x = 0; x < QUARTERS; x++) {
        for (int y = 0; y < QUARTERS; y++) {
          String group = cells[FIRST_GROUP + QUARTERS * x + y];
          String expected = group.replace("-", "");
          String actual = letters(new Orientation(90 * x, 90 * y, false), element);

          if (!expected.equals(actual)) {
            mismatches.add(
                "row "
                    + (row + 1)
                    + " x "
                    + 90 * x
                    + " y "
                    + 90 * y
                    + ": game "
                    + group
                    + " engine "
                    + actual);
          }
        }
      }
    }

    assertEquals(ROWS, rows.size());
    assertEquals(List.of(), mismatches.stream().limit(20).toList());
  }

  private static ModelElement cubeTurnedAbout(String axis, String angle, boolean rescale) {
    var origin = numbers("3,5,11");
    var turn = new ModelElement.About(origin, axis, new AssetJson.Num(angle), rescale);
    return element(numbers("0,0,0"), numbers("16,16,16"), turn);
  }

  /// About y by 45 with `rescale` at the origin (3, 5, 11), the game's corners round so that the
  /// north face looks most nearly north, and not toward the west it turns to.
  @Test
  void aNorthFaceTurnedAboutAnOffCenterOriginKeepsNorthWhereTheGameDoes() {
    ModelElement element = cubeTurnedAbout("y", "45", true);

    assertEquals("DUNESN", letters(new Orientation(0, 0, false), element));
  }

  /// The game reads the axis without regard to case, so `Y` turns the element as `y` does.
  @Test
  void anUppercaseAxisTakesTheGamesSidesOfItsLowercase() {
    ModelElement element = cubeTurnedAbout("Y", "45", true);

    assertEquals("DUNESN", letters(new Orientation(0, 0, false), element));
  }

  /// An angle that is 45 once read as a float is a 45 degree turn to the game, which reads every
  /// angle as a float, so it takes the game's sides.
  @Test
  void anAngleThatReadsAs45AsAFloatTakesTheGamesSides() {
    ModelElement element = cubeTurnedAbout("y", "45.0000001", true);

    assertEquals("DUNESN", letters(new Orientation(0, 0, false), element));
  }

  /// An angle a float away from 45 is not a tie, so each face takes the side it looks most nearly
  /// toward: its own below 45, and the one it turns toward above.
  @Test
  void anAngleAFloatAwayFrom45TakesTheNearestSide() {
    Orientation unturned = new Orientation(0, 0, false);

    assertEquals("DUNSWE", letters(unturned, cubeTurnedAbout("y", "44.9", true)));
    assertEquals("DUWESN", letters(unturned, cubeTurnedAbout("y", "45.1", true)));
    assertEquals("DUNSWE", letters(unturned, cubeTurnedAbout("y", "-44.9", true)));
    assertEquals("DUEWNS", letters(unturned, cubeTurnedAbout("y", "-45.1", true)));
  }

  /// A variant's `x` and `y` of any multiple of 90 count as the turn they come to in a full turn:
  /// Asset selection allows any multiple of 90, such as -90 and 450, which the game reads as 270
  /// and 90.
  @Test
  void aVariantTurnOutsideAFullTurnCountsAsTheTurnItComesTo() {
    ModelElement element = cubeTurnedAbout("z", "-45", false);

    assertEquals(
        letters(new Orientation(270, 90, false), element),
        letters(new Orientation(-90, 450, false), element));
    assertEquals(
        letters(new Orientation(180, 270, false), element),
        letters(new Orientation(-180, -90, false), element));
  }

  // JOML's `Math.cosFromSin` for a half angle in float radians, from its sine.
  private static float cosineFromSine(float sine, float halfAngle) {
    float cosine = (float) StrictMath.sqrt(1.0f - sine * sine);
    float shifted = halfAngle + (float) (Math.PI / 2);
    float fullTurn = (float) (Math.PI * 2);
    float turns = shifted - ((int) (shifted / fullTurn)) * fullTurn;

    if (turns < 0) {
      turns = fullTurn + turns;
    }

    return turns >= (float) Math.PI ? -cosine : cosine;
  }

  /// The constants are the floats the game's formulas give: a quaternion's sine of half the float
  /// angle (the angle times 0.017453292) and the cosine from it, and one over the cosine of the
  /// float angle less one for `rescale`. `StrictMath` stands for the `Math` the game calls, which
  /// rounds the same to a float.
  @Test
  void theConstantsAreTheFloatsTheGamesFormulasGive() {
    float degree = 0.017453292f;
    float half = 45f * degree / 2.0f;
    float sine = (float) StrictMath.sin(half);

    assertEquals(sine, GameSides.HALF_TURN_SIN, 0f);
    assertEquals(cosineFromSine(sine, half), GameSides.HALF_TURN_COS, 0f);
    assertEquals(
        1.0f / (float) StrictMath.cos((double) (45f * degree)) - 1.0f, GameSides.RESCALE, 0f);

    for (int quarter = 0; quarter < QUARTERS; quarter++) {
      float quarterHalf = (float) -(quarter * 90) * degree * 0.5f;
      float quarterSine = (float) StrictMath.sin(quarterHalf);

      assertEquals(quarterSine, GameSides.HALF_QUARTER_SIN[quarter], 0f);
      assertEquals(
          cosineFromSine(quarterSine, quarterHalf), GameSides.HALF_QUARTER_COS[quarter], 0f);
    }
  }
}
