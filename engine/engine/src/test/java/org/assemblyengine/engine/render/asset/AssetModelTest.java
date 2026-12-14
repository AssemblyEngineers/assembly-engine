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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Pins steps 3 to 5 of the asset resolution: the chain of a selected model's parents, the elements
/// it draws, and the texture of every face, with the files the steps read accepted only as an
/// object with no member name twice. A cell is drawn from those elements, and a step that fails
/// gives the cell no assets, so it is drawn as a fallback. A face, a `faces`, an axis or an angle
/// the game refuses gives no assets, and so does a texture entry, a face rotation, a corner, a
/// `gui_light` or a resource location the game refuses, and each makes a parent unreadable, so the
/// missing model takes its place as a parent the archive lacks does. An element keeps its `shade`,
/// which says how its faces are lit.
class AssetModelTest {
  private static String textureOfFirstFace(StateAssets assets) {
    return only(assets).elements().getFirst().faces().firstEntry().getValue().texture();
  }

  @Test
  void aModelWithNoParentDrawsItsOwnElements() {
    Archive archive = archive().model("block/m", Archive.cubeModel("block/t"));

    SelectedModel model = only(archive.resolve("minecraft:stone"));

    assertEquals("minecraft:block/m", model.model());
    assertEquals(1, model.elements().size());
  }

  @Test
  void aModelMissingFromTheArchiveHasNoAssets() {
    assertEquals(NONE, archive().resolve("minecraft:stone"));
  }

  @Test
  void aParentChainEndingAtNoParentGivesTheParentsElements() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/mid'}")
            .model("block/mid", "{'parent':'minecraft:block/top'}")
            .model("block/top", Archive.cubeModel("block/t"));

    assertEquals(
        "assets/minecraft/textures/block/t.png",
        textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aParentChainEndingAtABuiltinParentIsComplete() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'parent':'builtin/generated','elements':[" + Archive.cube("block/t") + "]}");

    assertEquals(1, only(archive.resolve("minecraft:stone")).elements().size());
  }

  @Test
  void aBuiltinParentIsNotLookedUpInTheArchive() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'parent':'minecraft:builtin/entity','elements':["
                    + Archive.cube("block/t")
                    + "]}")
            .model("builtin/entity", "{'elements':[]}");

    assertEquals(1, only(archive.resolve("minecraft:stone")).elements().size());
  }

  @Test
  void aBuiltinParentGivesNoElementsOfItsOwn() {
    // An entry `missingno` would give the missing model's faces a texture.
    List<String> parents =
        List.of(
            "builtin/generated",
            "minecraft:builtin/entity",
            "mymod:builtin/generated",
            "mymod:builtin/entity");

    for (String parent : parents) {
      Archive archive =
          archive()
              .model("block/m", "{'parent':'" + parent + "','textures':{'missingno':'block/t'}}");

      assertEquals(NONE, archive.resolve("minecraft:stone"), parent);
    }
  }

  @Test
  void anotherBuiltinParentIsTheMissingModel() {
    for (String parent : List.of("minecraft:builtin/foo", "builtin/missing", "mymod:builtin/foo")) {
      Archive archive =
          archive()
              .model("block/m", "{'parent':'" + parent + "','textures':{'missingno':'block/t'}}");

      List<ModelElement> elements = only(archive.resolve("minecraft:stone")).elements();

      assertEquals(1, elements.size(), parent);
      assertEquals(6, elements.getFirst().faces().size(), parent);
    }
  }

  @Test
  void anotherBuiltinParentIsNotLookedUpInTheArchive() {
    // Read from the archive, the parent would give the elements and their texture; the missing
    // model's faces find no entry `missingno`.
    for (String parent : List.of("builtin/foo", "mymod:builtin/foo")) {
      Archive archive =
          archive()
              .model("block/m", "{'parent':'" + parent + "'}")
              .model(parent, Archive.cubeModel("block/t"));

      assertEquals(NONE, archive.resolve("minecraft:stone"), parent);
    }
  }

  @Test
  void anEmptyParentIsNoParent() {
    // As the missing model in its place, the parent would give six faces whose `#missingno` the
    // entry resolves.
    Archive archive =
        archive().model("block/m", "{'parent':'','textures':{'missingno':'block/t'}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void anEmptyParentIsNotTheModelOfTheEmptyPath() {
    // Read as a reference, the parent would name `minecraft:`, whose file names itself.
    Archive archive =
        archive()
            .model("block/m", "{'parent':'','elements':[" + Archive.cube("block/t") + "]}")
            .model("minecraft:", "{'parent':''}");

    assertEquals(1, only(archive.resolve("minecraft:stone")).elements().size());
  }

  @Test
  void aParentOfANamespaceAloneNamesTheModelOfTheEmptyPath() {
    // The archive lacks `minecraft:`, so the missing model's six faces take the entry.
    Archive archive =
        archive().model("block/m", "{'parent':'minecraft:','textures':{'missingno':'block/t'}}");

    assertEquals(6, only(archive.resolve("minecraft:stone")).elements().getFirst().faces().size());
  }

  @Test
  void aParentMissingFromTheArchiveIsTheMissingModel() {
    Archive archive =
        archive()
            .model(
                "block/m", "{'parent':'block/gone','elements':[" + Archive.cube("block/t") + "]}");

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aParentThatIsNotJsonIsTheMissingModel() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','elements':[" + Archive.cube("block/t") + "]}")
            .entry("assets/minecraft/models/block/p.json", new byte[] {'{'});

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aParentWhoseParentIsNotAStringIsTheMissingModel() {
    // The parent's own element would draw one face; the missing model's draws six.
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','textures':{'missingno':'block/t'}}")
            .model("block/p", "{'parent':7,'elements':[" + Archive.cube("block/t") + "]}");

    assertEquals(6, only(archive.resolve("minecraft:stone")).elements().getFirst().faces().size());
  }

  @Test
  void theMissingModelGivesItsElementsWhenNoNearerModelHasThem() {
    Archive archive =
        archive().model("block/m", "{'parent':'block/gone','textures':{'missingno':'block/t'}}");

    List<ModelElement> elements = only(archive.resolve("minecraft:stone")).elements();

    var corner = List.of(new AssetJson.Num("0"), new AssetJson.Num("0"), new AssetJson.Num("0"));
    var far = List.of(new AssetJson.Num("16"), new AssetJson.Num("16"), new AssetJson.Num("16"));
    var uv =
        List.of(
            new AssetJson.Num("0"),
            new AssetJson.Num("0"),
            new AssetJson.Num("16"),
            new AssetJson.Num("16"));

    assertEquals(1, elements.size());
    ModelElement element = elements.getFirst();
    assertEquals(corner, element.from());
    assertEquals(far, element.to());
    assertEquals(new ModelElement.None(), element.rotation());
    List<String> sides = List.of("down", "up", "north", "south", "west", "east");
    assertEquals(sides, List.copyOf(element.faces().keySet()));

    for (String side : sides) {
      assertEquals(
          new ModelElement.Face(textureEntry("block/t"), "minecraft:block/t", uv, side, 0, -1),
          element.faces().get(side),
          side);
    }
  }

  @Test
  void theMissingTextureIsNoTextureOfTheArchive() {
    // Only an entry `missingno` of a nearer model gives the missing model's faces a texture, even
    // when the archive holds a texture of that name.
    List<String> models =
        List.of(
            "{'parent':'block/gone'}", "{'parent':'block/gone','textures':{'particle':'block/t'}}");

    for (String model : models) {
      Archive archive = archive().texture("missingno").model("block/m", model);

      assertEquals(NONE, archive.resolve("minecraft:stone"), model);
    }
  }

  @Test
  void aTextureOnlyAboveABrokenParentIsLost() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','elements':[" + Archive.cube("#all") + "]}")
            .model("block/q", "{'textures':{'all':'block/t'}}");
    String broken =
        "{'parent':'block/q','elements':[{'from':[0,0,0],'to':[16,16],'faces':{'down':"
            + FACE
            + "}}]}";

    assertEquals(
        textureEntry("block/t"),
        textureOfFirstFace(
            archive.model("block/p", "{'parent':'block/q'}").resolve("minecraft:stone")));

    assertEquals(NONE, archive.model("block/p", broken).resolve("minecraft:stone"));
  }

  @Test
  void aParentThatIsNotAStringHasNoAssets() {
    Archive archive =
        archive().model("block/m", "{'parent':7,'elements':[" + Archive.cube("block/t") + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aChainThatNamesAModelTwiceHasNoAssets() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/n','elements':[" + Archive.cube("block/t") + "]}")
            .model("block/n", "{'parent':'block/o'}")
            .model("block/o", "{'parent':'block/n'}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aModelThatIsItsOwnParentHasNoAssets() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'parent':'minecraft:block/m','elements':[" + Archive.cube("block/t") + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void twoSelectedModelsMayShareAParent() {
    Archive archive =
        new Archive()
            .texture("block/t")
            .blockstate(
                "stone",
                "{'multipart':[{'apply':{'model':'block/m'}},{'apply':{'model':'block/n'}}]}")
            .model("block/m", "{'parent':'block/base'}")
            .model("block/n", "{'parent':'block/base'}")
            .model("block/base", Archive.cubeModel("block/t"));

    var found = assertInstanceOf(StateAssets.Found.class, archive.resolve("minecraft:stone"));

    assertEquals(2, found.models().size());
  }

  @Test
  void aModelFileThatIsNotAnObjectHasNoAssets() {
    Archive archive = archive().model("block/m", "[" + Archive.cube("block/t") + "]");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aModelFileWithAMemberNameTwiceHasNoAssets() {
    Archive archive =
        archive().model("block/m", "{'elements':[" + Archive.cube("block/t") + "],'elements':[]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aNestedObjectWithAMemberNameTwiceHasNoAssets() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'elements':[{'from':[0,0,0],'to':[16,16,16],'faces':{'down':{'texture':'block/t'}}}],'textures':{'a':'x','a':'y'}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aParentFileWithAMemberNameTwiceIsTheMissingModel() {
    // `block/q`'s one face is not reached; the missing model's six faces are drawn.
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','textures':{'missingno':'block/t'}}")
            .model("block/p", "{'parent':'block/q','parent':'block/q'}")
            .model("block/q", Archive.cubeModel("block/t"));

    assertEquals(6, only(archive.resolve("minecraft:stone")).elements().getFirst().faces().size());
  }

  @Test
  void aBlockStateFileThatIsNotAnObjectHasNoAssets() {
    Archive archive =
        new Archive()
            .texture("block/t")
            .model("block/m", Archive.cubeModel("block/t"))
            .blockstate("stone", "[]");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aBlockStateFileWithAMemberNameTwiceHasNoAssets() {
    Archive archive =
        new Archive()
            .texture("block/t")
            .model("block/m", Archive.cubeModel("block/t"))
            .blockstate("stone", "{'variants':{'':{'model':'block/m'},'':{'model':'block/m'}}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aModelFileThatIsNotJsonHasNoAssets() {
    Archive archive =
        archive().entry("assets/minecraft/models/block/m.json", new byte[] {'{', '}', '}'});

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void theElementsOfTheSelectedModelAreUsedBeforeItsParents() {
    Archive archive =
        archive()
            .texture("block/u")
            .model("block/m", "{'parent':'block/p','elements':[" + Archive.cube("block/t") + "]}")
            .model("block/p", Archive.cubeModel("block/u"));

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void theElementsOfTheNearestModelWithAnElementsMemberAreUsed() {
    Archive archive =
        archive()
            .texture("block/u")
            .model("block/m", "{'parent':'block/mid'}")
            .model(
                "block/mid", "{'parent':'block/top','elements':[" + Archive.cube("block/u") + "]}")
            .model("block/top", Archive.cubeModel("block/t"));

    assertEquals(textureEntry("block/u"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void anEmptyElementsArrayInTheFirstModelWithTheMemberHasNoAssets() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','elements':[]}")
            .model("block/p", Archive.cubeModel("block/t"));

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aChainWithNoElementsAnywhereHasNoAssets() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p'}")
            .model("block/p", "{'textures':{'a':'block/t'}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aFaceNamesTheArchiveEntryOfItsTexture() {
    Archive archive = archive().model("block/m", Archive.cubeModel("minecraft:block/t"));

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aTextureOfAnotherNamespaceIsLookedUpUnderThatNamespace() {
    Archive archive =
        archive()
            .texture("mymod:block/lamp")
            .model("block/m", Archive.cubeModel("mymod:block/lamp"));

    assertEquals(
        "assets/mymod/textures/block/lamp.png",
        textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aVariableIsReplacedByTheEntryOfThatNameInTheModelsTextures() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'textures':{'all':'block/t'},'elements':[" + Archive.cube("#all") + "]}");

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aVariableIsReplacedUntilTheTextDoesNotStartWithAHash() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'textures':{'a':'#b','b':'#c','c':'block/t'},'elements':["
                    + Archive.cube("#a")
                    + "]}");

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void theNearerModelWinsForAVariable() {
    Archive archive =
        archive()
            .texture("block/near")
            .texture("block/far")
            .model("block/m", "{'parent':'block/p','textures':{'all':'block/near'}}")
            .model(
                "block/p",
                "{'textures':{'all':'block/far'},'elements':[" + Archive.cube("#all") + "]}");

    assertEquals(
        textureEntry("block/near"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aVariableTheNearerModelLacksComesFromAFartherOne() {
    Archive archive =
        archive()
            .texture("block/far")
            .model("block/m", "{'parent':'block/p','textures':{'other':'block/t'}}")
            .model(
                "block/p",
                "{'textures':{'all':'block/far'},'elements':[" + Archive.cube("#all") + "]}");

    assertEquals(textureEntry("block/far"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aChildCanGiveTheVariableAParentsElementsUse() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','textures':{'all':'block/t'}}")
            .model("block/p", "{'elements':[" + Archive.cube("#all") + "]}");

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aVariableTheChainDoesNotDefineHasNoAssets() {
    Archive archive = archive().model("block/m", Archive.cubeModel("#all"));

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  @Timeout(10)
  void aVariableThatNamesItselfHasNoAssets() {
    Archive archive =
        archive()
            .model("block/m", "{'textures':{'a':'#a'},'elements':[" + Archive.cube("#a") + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  @Timeout(10)
  void twoVariablesThatNameEachOtherHaveNoAssets() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'textures':{'a':'#b','b':'#a'},'elements':[" + Archive.cube("#a") + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aVariableWhoseEntryIsNotAStringHasNoAssets() {
    Archive archive =
        archive().model("block/m", "{'textures':{'a':3},'elements':[" + Archive.cube("#a") + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aTextureTheArchiveDoesNotHoldHasNoAssets() {
    Archive archive = archive().model("block/m", Archive.cubeModel("block/gone"));

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aTextureHeldUnderAnotherKindOfEntryDoesNotCount() {
    Archive archive =
        archive()
            .entry("assets/minecraft/textures/block/other.png.mcmeta", new byte[] {1})
            .model("block/m", Archive.cubeModel("block/other"));

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aBuiltinParentOfAnotherNamespaceEndsTheChainToo() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'parent':'mymod:builtin/generated','elements':["
                    + Archive.cube("block/t")
                    + "]}");

    assertEquals(1, only(archive.resolve("minecraft:stone")).elements().size());
  }

  @Test
  void anElementsMemberThatIsNotAnArrayHidesAValidParent() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','elements':{}}")
            .model("block/p", Archive.cubeModel("block/t"));

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  // The cases below repeat the cases of the renders fixture gate that concern resolving
  // (`RendersFixturesGateTest`), so that the resolver and the gate give the same answer.

  @Test
  void aFartherElementTheGameRefusesMakesItsModelTheMissingModel() {
    // Each element breaks one of the element value rules (a face name, a `faces` object, an axis
    // or an angle) in a parent whose elements the nearer model's come before, so the parent's
    // texture entry is lost with it.
    List<String> elements =
        List.of(
            element(",'faces':{'top':" + FACE + "}"),
            element(",'faces':{}"),
            rotated("'w'", "22.5"),
            rotated("'y'", "30"));
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','elements':[" + Archive.cube("#all") + "]}");

    assertEquals(
        textureEntry("block/t"),
        textureOfFirstFace(
            archive
                .model("block/p", definingAll(rotated("'y'", "22.5")))
                .resolve("minecraft:stone")));

    for (String element : elements) {
      assertEquals(
          NONE, archive.model("block/p", definingAll(element)).resolve("minecraft:stone"), element);
    }
  }

  // A model whose `all` texture is `block/t`, holding this element.
  private static String definingAll(String element) {
    return "{'textures':{'all':'block/t'},'elements':[" + element + "]}";
  }

  @Test
  void valuesNoStepReachesHaveNoShape() {
    // The unselected variant member and the unused texture entry. `block/q` is not readable, so the
    // missing model takes its place, and the nearer elements of `block/p` are drawn.
    Archive archive =
        archive()
            .blockstate("stone", "{'variants':{'':{'model':'block/m'},'facing=north':1}}")
            .model("block/m", "{'parent':'block/p','textures':{'all':'block/t','unused':1}}")
            .model("block/p", "{'parent':'block/q','elements':[" + Archive.cube("#all") + "]}")
            .model("block/q", "{'elements':1}");

    assertEquals(textureEntry("block/t"), textureOfFirstFace(archive.resolve("minecraft:stone")));
  }

  @Test
  void aSelectedModelWithoutElementsGivesNoAssetsBesideOneWithThem() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'apply':{'model':'block/m'}},{'apply':{'model':'block/n'}}]}")
            .model("block/m", Archive.cubeModel("block/t"))
            .model("block/n", "{'parent':'builtin/generated'}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void texturesThatAreNotAnObjectMakeAParentTheMissingModel() {
    // The parent's elements would draw one face; the missing model's draws six.
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','textures':{'missingno':'block/t'}}")
            .model("block/p", "{'textures':1,'elements':[" + Archive.cube("block/t") + "]}");

    assertEquals(6, only(archive.resolve("minecraft:stone")).elements().getFirst().faces().size());
  }

  @Test
  void aNearerTextureEntryThatIsNotAStringHidesAFartherString() {
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','textures':{'all':1}}")
            .model(
                "block/p",
                "{'textures':{'all':'block/t'},'elements':[" + Archive.cube("#all") + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aMemberNameTwiceOnceItsEscapesAreReadGivesNoAssets() {
    Archive archive =
        archive()
            .model(
                "block/m",
                "{'textures':{'all':'block/t','\\u0061ll':'block/t'},'elements':["
                    + Archive.cube("#all")
                    + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aFileWithAByteOrderMarkGivesNoAssets() {
    assertNoAssets("\uFEFF" + Archive.cubeModel("block/t"));
  }

  @Test
  void aFileNestedDeeperThan512GivesNoAssetsEvenInAMemberNoStepReads() {
    String deep = "[".repeat(600) + "]".repeat(600);
    String within = "[".repeat(AssetJson.MAX_DEPTH - 1) + "]".repeat(AssetJson.MAX_DEPTH - 1);

    assertNoAssets("{'elements':[" + Archive.cube("block/t") + "],'unused':" + deep + "}");

    assertEquals(
        1,
        only(archive()
                .model(
                    "block/m",
                    "{'elements':[" + Archive.cube("block/t") + "],'unused':" + within + "}")
                .resolve("minecraft:stone"))
            .elements()
            .size());
  }

  @Test
  void aParentTheModelRulesOrShapesRefuseIsTheMissingModel() {
    // Each parent defines `all`, which the nearer model's own element needs, so the texture is
    // lost with a parent the missing model takes the place of.
    List<String> parents =
        List.of(
            "{'textures':{'all':'block/t','x':{}}}",
            "{'textures':{'all':'block/t','x':'block/Upper'}}",
            "{'textures':{'all':'block/t'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
                + "'faces':{'up':{'texture':'#all','rotation':360}}}]}",
            "{'textures':{'all':'block/t'},'elements':[{'from':[-16.5,0,0],'to':[16,16,16],"
                + "'faces':{'up':{'texture':'#all'}}}]}",
            "{'textures':{'all':'block/t'},'gui_light':'x'}",
            "{'textures':{'all':'block/t'},'parent':'a:b:c'}",
            "{'textures':{'all':'block/t'},'overrides':[{'model':'a','predicate':{'Up':1}}]}",
            "{'textures':{'all':'block/t'},'display':{'gui':5}}",
            "{'textures':{'all':'block/t'},'ambientocclusion':null}",
            "{'textures':{'all':'block/t'},'elements':[{'from':[0,0,0],'to':[16,16,16],"
                + "'shade':'yes','faces':{'up':{'texture':'#all'}}}]}");
    Archive archive =
        archive()
            .model("block/m", "{'parent':'block/p','elements':[" + Archive.cube("#all") + "]}");

    assertEquals(
        textureEntry("block/t"),
        textureOfFirstFace(
            archive
                .model(
                    "block/p", "{'textures':{'all':'block/t','x':'block/up'},'gui_light':'side'}")
                .resolve("minecraft:stone")));

    for (String parent : parents) {
      assertEquals(NONE, archive.model("block/p", parent).resolve("minecraft:stone"), parent);
    }
  }
}
