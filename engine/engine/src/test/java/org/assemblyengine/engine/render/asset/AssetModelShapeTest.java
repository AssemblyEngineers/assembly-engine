package org.assemblyengine.engine.render.asset;

import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.FACE;
import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.NONE;
import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.archive;
import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.assertNoAssets;
import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.element;
import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.only;
import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.rotated;
import static org.assemblyengine.engine.render.asset.AssetModelTestSupport.textureEntry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins the accepted and refused shapes of a selected asset model, its elements and its faces.
class AssetModelShapeTest {
  private static String model(String... elements) {
    return "{'elements':[" + String.join(",", elements) + "]}";
  }

  private static void assertAssets(String model) {
    assertInstanceOf(
        StateAssets.Found.class,
        archive().model("block/m", model).resolve("minecraft:stone"),
        model);
  }

  @Test
  void anElementsMemberThatIsNotAnArrayHasNoAssets() {
    assertEquals(NONE, archive().model("block/m", "{'elements':{}}").resolve("minecraft:stone"));
  }

  @Test
  void everyFaceOfEveryElementMustNameATextureTheArchiveHolds() {
    String elements =
        "[{'from':[0,0,0],'to':[8,8,8],'faces':{'down':{'texture':'block/t'}}},"
            + "{'from':[8,8,8],'to':[16,16,16],'faces':{'up':{'texture':'block/t'},'north':{'texture':'block/gone'}}}]";
    Archive archive = archive().model("block/m", "{'elements':" + elements + "}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aFaceWithNoTextureHasNoAssets() {
    Archive archive =
        archive()
            .model(
                "block/m", "{'elements':[{'from':[0,0,0],'to':[16,16,16],'faces':{'down':{}}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void anElementKeepsItsCornersRotationAndFaces() {
    Archive archive =
        archive()
            .model(
                "block/m",
                """
                {'elements':[{
                  'from':[0.5,0,2],'to':[15.5,8,14],
                  'rotation':{'origin':[8,0,8],'axis':'y','angle':22.5,'rescale':true},
                  'faces':{
                    'up':{'texture':'block/t','uv':[0,0,16,8.5],'cullface':'up','rotation':90,'tintindex':0},
                    'north':{'texture':'block/t'}}}]}
                """);

    ModelElement element = only(archive.resolve("minecraft:stone")).elements().getFirst();

    assertEquals(
        List.of(new AssetJson.Num("0.5"), new AssetJson.Num("0"), new AssetJson.Num("2")),
        element.from());
    assertEquals(
        List.of(new AssetJson.Num("15.5"), new AssetJson.Num("8"), new AssetJson.Num("14")),
        element.to());
    assertEquals(
        new ModelElement.About(
            List.of(new AssetJson.Num("8"), new AssetJson.Num("0"), new AssetJson.Num("8")),
            "y",
            new AssetJson.Num("22.5"),
            true),
        element.rotation());
    assertEquals(List.of("up", "north"), List.copyOf(element.faces().keySet()));
    assertEquals(
        new ModelElement.Face(
            textureEntry("block/t"),
            "minecraft:block/t",
            List.of(
                new AssetJson.Num("0"),
                new AssetJson.Num("0"),
                new AssetJson.Num("16"),
                new AssetJson.Num("8.5")),
            "up",
            90,
            0),
        element.faces().get("up"));
    assertEquals(
        new ModelElement.Face(textureEntry("block/t"), "minecraft:block/t", List.of(), "", 0, -1),
        element.faces().get("north"));
  }

  @Test
  void aFaceWhoseTintindexHasAnExponentBeyondAnIntHasNoAssets() {
    for (String tintindex : List.of("1e2147483647", "-1e2147483647", "1e-2147483647")) {
      Archive archive =
          archive()
              .model(
                  "block/m",
                  "{'elements':[{'from':[0,0,0],'to':[16,16,16],"
                      + "'faces':{'down':{'texture':'block/t','tintindex':"
                      + tintindex
                      + "}}}]}");

      assertEquals(NONE, archive.resolve("minecraft:stone"), tintindex);
    }
  }

  @Test
  void anElementWithoutARotationHasNone() {
    Archive archive = archive().model("block/m", Archive.cubeModel("block/t"));

    assertEquals(
        new ModelElement.None(),
        only(archive.resolve("minecraft:stone")).elements().getFirst().rotation());
  }

  @Test
  void anElementWhoseCornerIsNotThreeNumbersHasNoAssets() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'elements':[{'from':[0,0],'to':[16,16,16],'faces':{'up':" + FACE + "}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aCornerOrOriginOfMoreThanThreeNumbersHasNoAssets() {
    assertNoAssets("{'elements':[{'from':[0,0,0,0],'to':[16,16,16],'faces':{'up':" + FACE + "}}]}");
    assertNoAssets(
        "{'elements':[{'from':[0,0,0],'to':[16,16,16,16],'faces':{'up':" + FACE + "}}]}");
    assertNoAssets(
        model(
            element(
                ",'rotation':{'origin':[8,8,8,8],'axis':'y','angle':0},'faces':{'up':"
                    + FACE
                    + "}")));
  }

  @Test
  void aUvOfMoreThanFourNumbersHasNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':{'texture':'block/t','uv':[0,0,16,16,16]}}")));
  }

  @Test
  void aMemberThatIsNullIsOfTheWrongShape() {
    String cube = Archive.cube("block/t");
    List<String> models =
        List.of(
            "{'parent':null,'elements':[" + cube + "]}",
            "{'textures':null,'elements':[" + cube + "]}",
            "{'elements':null}",
            "{'elements':[{'from':[0,0,0],'to':[16,16,16],'rotation':null,'faces':{'down':{'texture':'block/t'}}}]}");

    for (String model : models) {
      assertEquals(NONE, archive().model("block/m", model).resolve("minecraft:stone"), model);
    }
  }

  @Test
  void aModelWithEveryOptionalMemberInItsShapeHasAssets() {
    Archive archive =
        archive()
            .blockstate(
                "stone", "{'variants':{'':{'model':'block/m','x':90.0,'y':9e1,'uvlock':true}}}")
            .model(
                "block/m",
                model(
                    element(
                        ",'rotation':{'origin':[8,8,8],'axis':'y','angle':22.5,'rescale':false},"
                            + "'faces':{'up':{'texture':'block/t','uv':[0.5,0,16,16],"
                            + "'cullface':'up','rotation':-0,'tintindex':0}}")));

    SelectedModel selected = only(archive.resolve("minecraft:stone"));
    ModelElement.Face face = selected.elements().getFirst().faces().get("up");

    assertEquals(new Orientation(90, 90, true), selected.orientation());
    assertEquals(0, face.rotation());
    assertEquals(0, face.tintindex());
  }

  @Test
  void aFaceNamedForNoDirectionGivesNoAssets() {
    for (String name : List.of("top", "UP", "North", "", "bottom")) {
      assertNoAssets(model(element(",'faces':{'up':" + FACE + ",'" + name + "':" + FACE + "}")));
    }
  }

  @Test
  void aFaceNamedForNoDirectionGivesNoAssetsInAnyElement() {
    assertNoAssets(
        model(element(",'faces':{'up':" + FACE + "}"), element(",'faces':{'top':" + FACE + "}")));
  }

  @Test
  void everyDirectionNamesAFace() {
    String faces =
        String.join(
            ",",
            List.of("down", "up", "north", "south", "west", "east").stream()
                .map(name -> "'" + name + "':" + FACE)
                .toList());

    SelectedModel selected =
        only(
            archive()
                .model("block/m", model(element(",'faces':{" + faces + "}")))
                .resolve("minecraft:stone"));

    assertEquals(
        List.of("down", "up", "north", "south", "west", "east"),
        List.copyOf(selected.elements().getFirst().faces().keySet()));
  }

  @Test
  void facesWithNoMemberGiveNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':" + FACE + "}"), element(",'faces':{}")));
  }

  @Test
  void anAxisOtherThanXYOrZGivesNoAssets() {
    for (String axis : List.of("'w'", "''", "'xy'", "'xx'", "' x'")) {
      assertNoAssets(model(rotated(axis, "0")));
    }
  }

  @Test
  void anAxisInEitherCaseHasAssets() {
    for (String axis : List.of("x", "y", "z", "X", "Y", "Z")) {
      SelectedModel selected =
          only(
              archive()
                  .model("block/m", model(rotated("'" + axis + "'", "0")))
                  .resolve("minecraft:stone"));

      assertInstanceOf(ModelElement.About.class, selected.elements().getFirst().rotation(), axis);
    }
  }

  @Test
  void anAngleTheGameHasNoTurnForGivesNoAssets() {
    for (String angle : List.of("30", "22.6", "90", "-90", "67.5", "22.5000001", "1e-30")) {
      assertNoAssets(model(rotated("'y'", angle)));
    }
  }

  @Test
  void anAngleTheGameTurnsByHasAssetsHoweverItIsWritten() {
    for (String angle : List.of("-45", "-2.25e1", "0", "-0", "0.0", "22.50", "4.5e1", "45.0")) {
      SelectedModel selected =
          only(archive().model("block/m", model(rotated("'y'", angle))).resolve("minecraft:stone"));

      var about =
          assertInstanceOf(
              ModelElement.About.class, selected.elements().getFirst().rotation(), angle);
      assertEquals(0, about.angle().compareTo(new BigDecimal(angle)), angle);
    }
  }

  @Test
  void anElementThatIsNotAnObjectGivesNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':" + FACE + "}"), "1"));
  }

  @Test
  void anElementWithoutToGivesNoAssets() {
    assertNoAssets(model("{'from':[0,0,0],'faces':{'up':" + FACE + "}}"));
  }

  @Test
  void anElementWithoutFacesGivesNoAssets() {
    assertNoAssets(model(element("")));
  }

  @Test
  void facesThatAreNotAnObjectGiveNoAssets() {
    assertNoAssets(model(element(",'faces':[]")));
  }

  @Test
  void aFaceThatIsNotAnObjectGivesNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':1}")));
  }

  @Test
  void aFaceWithOnlyAUvGivesNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':{'uv':[0,0,16,16]}}")));
  }

  @Test
  void anElementRotationWithoutAnAngleGivesNoAssets() {
    assertNoAssets(
        model(element(",'rotation':{'origin':[8,8,8],'axis':'y'},'faces':{'up':" + FACE + "}")));
  }

  @Test
  void anElementRotationOriginThatIsNotThreeNumbersGivesNoAssets() {
    assertNoAssets(
        model(
            element(
                ",'rotation':{'origin':[8,8],'axis':'y','angle':0},'faces':{'up':" + FACE + "}")));
  }

  @Test
  void anElementRotationWithoutAnAxisGivesNoAssets() {
    assertNoAssets(
        model(element(",'rotation':{'origin':[8,8,8],'angle':0},'faces':{'up':" + FACE + "}")));
  }

  @Test
  void anElementRotationRescaleThatIsNotABooleanGivesNoAssets() {
    assertNoAssets(
        model(
            element(
                ",'rotation':{'origin':[8,8,8],'axis':'y','angle':0,'rescale':'false'},"
                    + "'faces':{'up':"
                    + FACE
                    + "}")));
  }

  @Test
  void aUvThatIsNotFourNumbersGivesNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':{'texture':'block/t','uv':[0,0,16]}}")));
  }

  @Test
  void aCullfaceThatIsNotAStringGivesNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':{'texture':'block/t','cullface':1}}")));
  }

  @Test
  void aFaceRotationThatIsAFractionGivesNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':{'texture':'block/t','rotation':90.5}}")));
  }

  @Test
  void aTintindexThatIsNullGivesNoAssets() {
    assertNoAssets(model(element(",'faces':{'up':{'texture':'block/t','tintindex':null}}")));
  }

  @Test
  void texturesThatAreNotAnObjectGiveNoAssetsInTheSelectedModel() {
    assertNoAssets("{'textures':1,'elements':[" + Archive.cube("block/t") + "]}");
  }

  @Test
  void aNumberWhoseExponentNoIntScaleHoldsIsStillANumber() {
    // The file is accepted, since any number RFC 8259 allows is, and then each use of the number
    // is judged by its shape alone: a uv takes it, a tint index does not unless it is zero.
    String element = "{'from':[0,0,0],'to':[16,16,16],";
    String face =
        "'faces':{'down':{'texture':'block/t','uv':[1e2147483648,0,-1e-2147483649,16],'tintindex':";

    assertEquals(
        1,
        only(archive()
                .model("block/m", "{'elements':[" + element + face + "0e2147483648}}}]}")
                .resolve("minecraft:stone"))
            .elements()
            .size());

    assertEquals(
        NONE,
        archive()
            .model("block/m", "{'elements':[" + element + face + "1e2147483648}}}]}")
            .resolve("minecraft:stone"));
  }

  // A model that draws its one face with `block/t` through `#all`, with these members besides.
  private static String drawnWith(String members) {
    return "{"
        + members
        + ",'textures':{'all':'block/t'},'elements':["
        + Archive.cube("#all")
        + "]}";
  }

  // A model like the one `drawnWith` gives whose textures hold the entry `x` too.
  private static String withEntry(String entry) {
    return "{'textures':{'all':'block/t','x':"
        + entry
        + "},'elements':["
        + Archive.cube("#all")
        + "]}";
  }

  // A model drawn with `block/t` whose one element has these members besides its corners.
  private static String drawnElement(String members) {
    return model(element(members + ",'faces':{'up':" + FACE + "}"));
  }

  // A model whose one element, from `from` to `to`, draws `block/t`.
  private static String spanning(String from, String to) {
    return model("{'from':" + from + ",'to':" + to + ",'faces':{'up':" + FACE + "}}");
  }

  @Test
  void aTextureEntryWithNoTextGivesNoAssets() {
    for (String entry :
        List.of("{}", "null", "[]", "['a','b']", "['a','b','c']", "[null]", "[{}]", "[[]]")) {
      assertNoAssets(withEntry(entry));
    }
  }

  @Test
  void aTextureEntryWhoseTextIsEmptyOrNoResourceLocationGivesNoAssets() {
    for (String entry :
        List.of(
            "''",
            "'minecraft:block/Upper'",
            "'a:b:c'",
            "'UP:x'",
            "'a b'",
            "'blä'",
            "'a/b:c'",
            "['Upper']",
            "[['Upper']]",
            "['']",
            "1E2",
            "1e+2",
            "1.5E-3",
            "[1E2]")) {
      assertNoAssets(withEntry(entry));
    }
  }

  @Test
  void aTextureEntryTheGameReadsHasAssetsThoughNoFaceNeedsIt() {
    for (String entry :
        List.of(
            "5",
            "-0",
            "-1.5e-3",
            "1e2",
            "true",
            "false",
            "'#'",
            "'#Up per!'",
            "['a']",
            "[['a']]",
            "[5]",
            "['#a']",
            "':block/x'",
            "':'",
            "'../x'",
            "'my-mod.x_y:c'",
            "'mymod:'",
            "'z9:z9/z9'")) {
      assertAssets(withEntry(entry));
    }
  }

  @Test
  void aFaceRotationOtherThanARightAngleOfOneTurnGivesNoAssets() {
    for (String rotation : List.of("45", "-90", "360", "450", "2147483647", "-2147483648")) {
      assertNoAssets(
          model(element(",'faces':{'up':{'texture':'block/t','rotation':" + rotation + "}}")));
    }
  }

  @Test
  void aFaceRotationOfARightAngleOfOneTurnHasAssetsHoweverItIsWritten() {
    for (String rotation : List.of("0", "90", "180", "270", "-0", "90.0", "9e1")) {
      ModelElement.Face face =
          only(archive()
                  .model(
                      "block/m",
                      model(
                          element(
                              ",'faces':{'up':{'texture':'block/t','rotation':" + rotation + "}}")))
                  .resolve("minecraft:stone"))
              .elements()
              .getFirst()
              .faces()
              .get("up");

      assertEquals(new BigDecimal(rotation).intValueExact(), face.rotation(), rotation);
    }
  }

  @Test
  void aCornerPastTheBoundsGivesNoAssets() {
    List<List<String>> corners =
        List.of(
            List.of("[-16.5,0,0]", "[16,16,16]"),
            List.of("[0,-20,0]", "[16,16,16]"),
            List.of("[0,0,33]", "[16,16,16]"),
            List.of("[-16.0000001,0,0]", "[16,16,16]"),
            List.of("[-1e2147483648,0,0]", "[16,16,16]"),
            List.of("[0,0,0]", "[-17,16,16]"),
            List.of("[0,0,0]", "[16,16,33]"),
            List.of("[0,0,0]", "[3.21e1,16,16]"),
            List.of("[0,0,0]", "[16,32.0000001,16]"),
            List.of("[0,0,0]", "[16,16,1e2147483648]"),
            List.of("[0,0,0]", "[16,16,1e2147483649]"));

    for (List<String> corner : corners) {
      assertNoAssets(spanning(corner.get(0), corner.get(1)));
    }
  }

  @Test
  void aCornerAtOrWithinTheBoundsHasAssets() {
    List<List<String>> corners =
        List.of(
            List.of("[-16,-1.6e1,-16.0]", "[32,3.2e1,32.000]"),
            List.of("[-1e-2147483649,0,1e-2147483649]", "[16,16,16]"),
            List.of("[0,0,0]", "[-16,16,16]"));

    for (List<String> corner : corners) {
      assertAssets(spanning(corner.get(0), corner.get(1)));
    }
  }

  @Test
  void aGuiLightOtherThanFrontOrSideGivesNoAssets() {
    for (String light :
        List.of("'x'", "'FRONT'", "'Side'", "''", "5", "true", "null", "['front']", "{}")) {
      assertNoAssets(drawnWith("'gui_light':" + light));
    }
  }

  @Test
  void aGuiLightOfFrontOrSideHasAssets() {
    assertAssets(drawnWith("'gui_light':'front'"));
    assertAssets(drawnWith("'gui_light':'side'"));
  }

  @Test
  void aParentThatIsNoResourceLocationGivesNoAssets() {
    for (String parent :
        List.of("'block/Upper'", "'a:b:c'", "'#a'", "'block/a b'", "'A:block/x'")) {
      assertNoAssets(drawnWith("'parent':" + parent));
    }
  }

  @Test
  void anOverrideTheGameRefusesGivesNoAssets() {
    for (String overrides :
        List.of(
            "5",
            "null",
            "{}",
            "[5]",
            "[null]",
            "[{}]",
            "[{'model':'block/a'}]",
            "[{'predicate':{}}]",
            "[{'model':null,'predicate':{}}]",
            "[{'model':{},'predicate':{}}]",
            "[{'model':['a'],'predicate':{}}]",
            "[{'model':'#a','predicate':{}}]",
            "[{'model':1E2,'predicate':{}}]",
            "[{'model':'block/Upper','predicate':{}}]",
            "[{'model':'a','predicate':5}]",
            "[{'model':'a','predicate':{'Up':1}}]",
            "[{'model':'a','predicate':{'p':'1'}}]",
            "[{'model':'a','predicate':{'p':null}}]",
            "[{'model':'a','predicate':{'p':[1]}}]",
            "[{'model':'a','predicate':{}},{'model':'a','predicate':{'Up':1}}]")) {
      assertNoAssets(drawnWith("'overrides':" + overrides));
    }
  }

  @Test
  void overridesTheGameReadsHaveAssets() {
    for (String overrides :
        List.of(
            "[]",
            "[{'model':'block/a','predicate':{}}]",
            "[{'model':'','predicate':{}}]",
            "[{'model':5,'predicate':{}}]",
            "[{'model':true,'predicate':{'p':1.5,'':1,':':0}}]",
            "[{'model':'block/m','predicate':{}}]")) {
      assertAssets(drawnWith("'overrides':" + overrides));
    }
  }

  @Test
  void aDisplayTheGameRefusesGivesNoAssets() {
    var displays =
        new ArrayList<>(
            List.of(
                "5",
                "[]",
                "null",
                "'x'",
                "{'gui':[]}",
                "{'gui':{'rotation':[1,2]}}",
                "{'gui':{'rotation':[1,2,3,4]}}",
                "{'gui':{'rotation':null}}",
                "{'gui':{'rotation':5}}",
                "{'gui':{'rotation':['1',2,3]}}",
                "{'gui':{'rotation':[[1],2,3]}}",
                "{'gui':{'translation':[1,2]}}",
                "{'gui':{'translation':[null,0,0]}}",
                "{'gui':{'scale':[1]}}"));
    for (String context :
        List.of(
            "thirdperson_righthand",
            "thirdperson_lefthand",
            "firstperson_righthand",
            "firstperson_lefthand",
            "head",
            "gui",
            "ground",
            "fixed")) {
      displays.add("{'" + context + "':5}");
    }

    for (String display : displays) {
      assertNoAssets(drawnWith("'display':" + display));
    }
  }

  @Test
  void aDisplayTheGameReadsHasAssets() {
    for (String display :
        List.of(
            "{}",
            "{'gui':null}",
            "{'gui':{}}",
            "{'gui':{'extra':5}}",
            "{'other':5,'none':[]}",
            "{'head':{'rotation':[30,225,0],'translation':[100,0,0],'scale':[10,10,10]}}")) {
      assertAssets(drawnWith("'display':" + display));
    }
  }

  @Test
  void anAmbientOcclusionThatIsNoStringNumberOrBooleanGivesNoAssets() {
    for (String occlusion : List.of("null", "[]", "{}", "[true]")) {
      assertNoAssets(drawnWith("'ambientocclusion':" + occlusion));
    }

    for (String occlusion : List.of("'no'", "0", "1.5", "true")) {
      assertAssets(drawnWith("'ambientocclusion':" + occlusion));
    }
  }

  @Test
  void aShadeThatIsNotABooleanGivesNoAssets() {
    for (String shade : List.of("'yes'", "1", "null", "{}", "[]", "'true'")) {
      assertNoAssets(drawnElement(",'shade':" + shade));
    }

    assertAssets(drawnElement(",'shade':true"));
    assertAssets(drawnElement(",'shade':false"));
  }

  // The one element of the model `drawnElement` gives with these members.
  private static ModelElement elementWith(String members) {
    return only(archive().model("block/m", drawnElement(members)).resolve("minecraft:stone"))
        .elements()
        .getFirst();
  }

  @Test
  void anElementKeepsItsShadeAndIsShadedWithoutOne() {
    assertTrue(elementWith("").shade());
    assertTrue(elementWith(",'shade':true").shade());
    assertFalse(elementWith(",'shade':false").shade());
  }
}
