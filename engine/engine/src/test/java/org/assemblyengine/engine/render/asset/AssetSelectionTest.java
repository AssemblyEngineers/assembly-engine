package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins steps 1 and 2 of the asset resolution: which models a block state file selects for the
/// properties of a content, under `variants` and under `multipart`. A content with no selection has
/// no assets and so is drawn as a fallback, and one with a selection is drawn from the models it
/// selects. A `when` or a rotation the game refuses gives no assets.
class AssetSelectionTest {
  private static final StateAssets NONE = new StateAssets.None();

  /// An archive with the models `block/a`, `block/b` and `block/c`, each a cube drawn with the
  /// texture `block/t`, so a test tells them apart by the selected model's name.
  private static Archive archive() {
    return new Archive()
        .model("block/a", Archive.cubeModel("block/t"))
        .model("block/b", Archive.cubeModel("block/t"))
        .model("block/c", Archive.cubeModel("block/t"))
        .texture("block/t");
  }

  private static List<String> models(StateAssets assets) {
    var found = assertInstanceOf(StateAssets.Found.class, assets);
    return found.models().stream().map(SelectedModel::model).toList();
  }

  @Test
  void aBlockWithNoBlockStateFileHasNoAssets() {
    assertEquals(NONE, archive().resolve("minecraft:stone"));
  }

  @Test
  void aBlockStateFileWithBothVariantsAndMultipartHasNoAssets() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'':{'model':'block/a'}},'multipart':[{'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aBlockStateFileWithNeitherVariantsNorMultipartHasNoAssets() {
    assertEquals(NONE, archive().blockstate("stone", "{}").resolve("minecraft:stone"));
  }

  @Test
  void aBlockStateFileWhoseVariantsAreNotAnObjectHasNoAssets() {
    assertEquals(NONE, archive().blockstate("stone", "{'variants':[]}").resolve("minecraft:stone"));
  }

  @Test
  void aBlockStateFileWhoseMultipartIsNotAnArrayHasNoAssets() {
    assertEquals(
        NONE, archive().blockstate("stone", "{'multipart':{}}").resolve("minecraft:stone"));
  }

  @Test
  void aBlockStateFileOfAnotherNamespaceIsFoundUnderThatNamespace() {
    Archive archive = archive().blockstate("mymod:lamp", "{'variants':{'':{'model':'block/c'}}}");

    assertEquals(List.of("minecraft:block/c"), models(archive.resolve("mymod:lamp")));
    assertEquals(NONE, archive.resolve("minecraft:lamp"));
  }

  @Test
  void aVariantNamedByTheSecondMemberIsSelectedWhenTheFirstDoesNotMatch() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'facing=south':{'model':'block/a'},'facing=north':{'model':'block/b'}}}");

    assertEquals(
        List.of("minecraft:block/b"),
        models(archive.resolve("minecraft:stone", "facing", "north")));
  }

  @Test
  void whenTwoVariantsMatchTheFirstMemberInTheFileIsSelected() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'facing=north':{'model':'block/a'},'':{'model':'block/b'}}}");
    Archive reversed =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'':{'model':'block/b'},'facing=north':{'model':'block/a'}}}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "facing", "north")));
    assertEquals(
        List.of("minecraft:block/b"),
        models(reversed.resolve("minecraft:stone", "facing", "north")));
  }

  @Test
  void anEmptyVariantNameMatchesAnyProperties() {
    Archive archive = archive().blockstate("stone", "{'variants':{'':{'model':'block/a'}}}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
    assertEquals(
        List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone", "facing", "east")));
  }

  @Test
  void aVariantNameMatchesOnlyWhenEveryPairIsHeld() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'facing=north,half=top':{'model':'block/a'},'facing=north':{'model':'block/b'}}}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "facing", "north", "half", "top")));
    assertEquals(
        List.of("minecraft:block/b"),
        models(archive.resolve("minecraft:stone", "facing", "north", "half", "bottom")));
  }

  @Test
  void aVariantNameOfAPropertyTheContentLacksDoesNotMatch() {
    Archive archive =
        archive().blockstate("stone", "{'variants':{'facing=north':{'model':'block/a'}}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
    assertEquals(NONE, archive.resolve("minecraft:stone", "half", "top"));
  }

  @Test
  void aVariantNameThatIsNotNameEqualsValuePairsDoesNotMatch() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'facing':{'model':'block/a'},'facing=north,':{'model':'block/a'}}}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "north"));
  }

  @Test
  void aVariantValueThatIsAnArraySelectsItsFirstItem() {
    Archive archive =
        archive()
            .blockstate("stone", "{'variants':{'':[{'model':'block/b'},{'model':'block/a'}]}}");

    assertEquals(List.of("minecraft:block/b"), models(archive.resolve("minecraft:stone")));
  }

  @Test
  void aVariantValueThatIsAnEmptyArrayHasNoAssets() {
    assertEquals(
        NONE, archive().blockstate("stone", "{'variants':{'':[]}}").resolve("minecraft:stone"));
  }

  @Test
  void theVariantsRotationAndUvlockTravelWithTheModel() {
    Archive archive =
        archive()
            .blockstate(
                "stone", "{'variants':{'':{'model':'block/a','x':90,'y':270,'uvlock':true}}}");

    var found = assertInstanceOf(StateAssets.Found.class, archive.resolve("minecraft:stone"));

    assertEquals(new Orientation(90, 270, true), found.models().getFirst().orientation());
  }

  @Test
  void aVariantThatGivesNoRotationOrUvlockTurnsNothing() {
    Archive archive = archive().blockstate("stone", "{'variants':{'':{'model':'block/a'}}}");

    var found = assertInstanceOf(StateAssets.Found.class, archive.resolve("minecraft:stone"));

    assertEquals(new Orientation(0, 0, false), found.models().getFirst().orientation());
  }

  @Test
  void aVariantWhoseRotationIsNotAWholeNumberHasNoAssets() {
    Archive archive =
        archive().blockstate("stone", "{'variants':{'':{'model':'block/a','x':'90'}}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aVariantWhoseRotationHasAnExponentBeyondAnIntHasNoAssets() {
    for (String rotation : List.of("1e2147483647", "-1e2147483647", "1e-2147483647")) {
      Archive archive =
          archive()
              .blockstate("stone", "{'variants':{'':{'model':'block/a','x':" + rotation + "}}}");

      assertEquals(NONE, archive.resolve("minecraft:stone"), rotation);
    }
  }

  @Test
  void aVariantWithoutAModelHasNoAssetsEvenWhenALaterVariantMatches() {
    Archive archive =
        archive()
            .blockstate("stone", "{'variants':{'':{'x':90},'facing=north':{'model':'block/a'}}}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "north"));
  }

  @Test
  void aPartWithoutWhenIsAlwaysSelected() {
    Archive archive =
        archive().blockstate("stone", "{'multipart':[{'apply':{'model':'block/a'}}]}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
  }

  @Test
  void everyPartWhoseWhenIsMetIsSelectedInFileOrder() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                """
                {'multipart':[
                  {'apply':{'model':'block/a'}},
                  {'when':{'north':'true'},'apply':{'model':'block/b'}},
                  {'when':{'south':'true'},'apply':{'model':'block/c'}}]}
                """);

    assertEquals(
        List.of("minecraft:block/a", "minecraft:block/b"),
        models(archive.resolve("minecraft:stone", "north", "true", "south", "false")));
  }

  @Test
  void aMultipartWithNoPartSelectedHasNoAssets() {
    Archive archive =
        archive()
            .blockstate(
                "stone", "{'multipart':[{'when':{'north':'true'},'apply':{'model':'block/b'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "north", "false"));
  }

  @Test
  void aPartsApplyThatIsAnArraySelectsItsFirstItemWithItsRotation() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'apply':[{'model':'block/c','y':180},{'model':'block/a'}]}]}");

    var found = assertInstanceOf(StateAssets.Found.class, archive.resolve("minecraft:stone"));

    assertEquals("minecraft:block/c", found.models().getFirst().model());
    assertEquals(new Orientation(0, 180, false), found.models().getFirst().orientation());
  }

  @Test
  void aSelectedPartWithoutAnApplyHasNoAssets() {
    Archive archive =
        archive().blockstate("stone", "{'multipart':[{'apply':{'model':'block/a'}},{}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aWhenWithSeveralMembersIsMetWhenEachMemberIs() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'north':'true','east':'true'},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "north", "true", "east", "true")));
    assertEquals(NONE, archive.resolve("minecraft:stone", "north", "true", "east", "false"));
  }

  @Test
  void anEmptyWhenGivesNoAssets() {
    Archive archive =
        archive().blockstate("stone", "{'multipart':[{'when':{},'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aWhenOfOrIsMetWhenOneOfItsItemsIs() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'OR':[{'north':'true'},{'east':'true'}]},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "north", "false", "east", "true")));
    assertEquals(NONE, archive.resolve("minecraft:stone", "north", "false", "east", "false"));
  }

  @Test
  void aWhenOfAndIsMetWhenEveryItemIs() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'AND':[{'north':'true'},{'east':'true'}]},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "north", "true", "east", "true")));
    assertEquals(NONE, archive.resolve("minecraft:stone", "north", "true", "east", "false"));
  }

  @Test
  void orAndAndNestInsideEachOther() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'OR':[{'AND':[{'a':'1'},{'b':'1'}]},{'c':'1'}]},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "a", "1", "b", "1", "c", "0")));

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "a", "0", "b", "0", "c", "1")));

    assertEquals(NONE, archive.resolve("minecraft:stone", "a", "1", "b", "0", "c", "0"));
  }

  @Test
  void anOrNextToAnotherMemberIsAPropertyNamedOrAndIsNotMet() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'OR':[{'north':'true'}],'east':'true'},'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "north", "true", "east", "true"));
  }

  @Test
  void aValueJoinedByBarsIsMetWhenTheContentHasOneOfThem() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'facing':'north|south'},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "facing", "south")));
    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "east"));
    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aValueMustBeTheWholeValueNotAPartOfIt() {
    Archive archive =
        archive()
            .blockstate(
                "stone", "{'multipart':[{'when':{'facing':'north'},'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "northeast"));
  }

  @Test
  void aNegatedValueIsMetWhenTheContentHasTheNameWithAnotherValue() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'facing':'!north'},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "facing", "south")));
    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "north"));
  }

  @Test
  void aNegatedValueIsNotMetWhenTheContentLacksTheName() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'facing':'!north'},'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
    assertEquals(NONE, archive.resolve("minecraft:stone", "half", "top"));
  }

  @Test
  void aNegatedListIsMetWhenTheValueIsNoneOfThem() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'facing':'!north|south'},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone", "facing", "east")));
    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "south"));
    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "north"));
  }

  @Test
  void aMemberWhoseValueIsNotAStringIsNotMet() {
    Archive archive =
        archive()
            .blockstate(
                "stone", "{'multipart':[{'when':{'north':true},'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "north", "true"));
  }

  @Test
  void anEmptyAndIsMetAndAnEmptyOrIsNot() {
    Archive and =
        archive()
            .blockstate("stone", "{'multipart':[{'when':{'AND':[]},'apply':{'model':'block/a'}}]}");
    Archive or =
        archive()
            .blockstate("stone", "{'multipart':[{'when':{'OR':[]},'apply':{'model':'block/a'}}]}");

    assertEquals(List.of("minecraft:block/a"), models(and.resolve("minecraft:stone")));
    assertEquals(NONE, or.resolve("minecraft:stone"));
  }

  // The cases below repeat the cases of the renders fixture gate that concern resolving
  // (`RendersFixturesGateTest`), so that the resolver and the gate give the same answer.

  private static final String PART_A = "{'apply':{'model':'block/a'}}";

  /// A block state with a part that always applies and a second part, whose `apply` has no shape
  /// that a step reads unless the part is selected.
  private static Archive withUnreadableSecondPart(String when) {
    return archive()
        .blockstate("stone", "{'multipart':[" + PART_A + ",{'when':" + when + ",'apply':1}]}");
  }

  @Test
  void aWhenMemberThatIsNotAStringIsNotMetAndItsApplyIsNotRead() {
    Archive archive = withUnreadableSecondPart("{'facing':true}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
    assertEquals(
        List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone", "facing", "true")));
  }

  @Test
  void aWhenThatIsNotAnObjectGivesNoAssetsInAPartThatIsNotSelected() {
    for (String when :
        List.of("'facing=north'", "1", "true", "null", "[]", "[{'facing':'north'}]")) {
      assertEquals(
          NONE, withUnreadableSecondPart(when).resolve("minecraft:stone", "facing", "north"), when);
    }
  }

  @Test
  void anOrOrAndItemThatIsNotAnObjectGivesNoAssets() {
    for (String when : List.of("{'OR':[1]}", "{'AND':[1]}", "{'OR':[null]}", "{'AND':[[]]}")) {
      assertEquals(NONE, withUnreadableSecondPart(when).resolve("minecraft:stone"), when);
    }
  }

  @Test
  void anOrOrAndItemThatIsEmptyGivesNoAssets() {
    // The part's `apply` is readable, so only the empty item can give the cell no assets.
    for (String when : List.of("{'OR':[{}]}", "{'AND':[{}]}", "{'OR':[{'AND':[{}]}]}")) {
      Archive archive =
          archive()
              .blockstate(
                  "stone",
                  "{'multipart':["
                      + PART_A
                      + ",{'when':"
                      + when
                      + ",'apply':{'model':'block/b'}}]}");

      assertEquals(NONE, archive.resolve("minecraft:stone"), when);
    }
  }

  @Test
  void anItemOfAnOrIsReadAfterAnEarlierItemIsMet() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'OR':[{'facing':'north'},1]},'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "north"));
  }

  @Test
  void anItemOfAnAndIsReadAfterAnEarlierItemIsNotMet() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':["
                    + PART_A
                    + ",{'when':{'AND':[{'facing':'south'},{}]},'apply':{'model':'block/b'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "north"));
  }

  @Test
  void aWhenThatIsNotReadableGivesNoAssetsWhateverItsPlace() {
    Archive archive =
        archive().blockstate("stone", "{'multipart':[{'when':{},'apply':1}," + PART_A + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aLoneOrOrAndThatIsNotAnArrayGivesNoAssets() {
    for (String when :
        List.of(
            "{'OR':{'facing':'north'}}",
            "{'AND':'facing=north'}",
            "{'OR':null}",
            "{'AND':[{'OR':{}}]}")) {
      assertEquals(NONE, withUnreadableSecondPart(when).resolve("minecraft:stone"), when);
    }
  }

  @Test
  void anOrNextToAnotherMemberThatIsNotAnArrayIsAPropertyNamedOr() {
    Archive archive = withUnreadableSecondPart("{'OR':1,'facing':'north'}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
  }

  @Test
  void aWhenMemberThatIsNotAStringIsNotReadAsItsWord() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'waterlogged':false},'apply':{'model':'block/a'}}]}");

    assertEquals(NONE, archive.resolve("minecraft:stone", "waterlogged", "false"));
    assertEquals(NONE, archive.resolve("minecraft:stone", "waterlogged", "true"));
  }

  @Test
  void aWhenMemberThatIsTheStringIsMet() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'waterlogged':'false'},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "waterlogged", "false")));
  }

  @Test
  void aNegatedConditionMeetsTheValuesItDoesNotList() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'multipart':[{'when':{'facing':'!east|south'},'apply':{'model':'block/a'}}]}");

    assertEquals(
        List.of("minecraft:block/a"),
        models(archive.resolve("minecraft:stone", "facing", "north")));
  }

  @Test
  void theApplyOfAPartThatIsNotSelectedHasNoShape() {
    Archive archive = withUnreadableSecondPart("{'facing':'north'}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
  }

  @Test
  void aPartThatIsNotAnObjectGivesNoAssets() {
    Archive archive = archive().blockstate("stone", "{'multipart':[" + PART_A + ",1]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aPartThatIsNotAnObjectGivesNoAssetsWhateverItsPlace() {
    Archive archive = archive().blockstate("stone", "{'multipart':[1," + PART_A + "]}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  private static Archive withRotation(String members) {
    return archive().blockstate("stone", "{'variants':{'':{'model':'block/a'" + members + "}}}");
  }

  @Test
  void anXThatIsAStringGivesNoAssets() {
    assertEquals(NONE, withRotation(",'x':'90'").resolve("minecraft:stone"));
  }

  @Test
  void anXOutsideTheIntegerRangeGivesNoAssets() {
    assertEquals(NONE, withRotation(",'x':3e9").resolve("minecraft:stone"));
  }

  @Test
  void aYThatIsAFractionGivesNoAssets() {
    assertEquals(NONE, withRotation(",'y':22.5").resolve("minecraft:stone"));
  }

  @Test
  void anXOrYAtTheEndsOfTheIntegerRangeIsNoRightAngleAndGivesNoAssets() {
    assertEquals(NONE, withRotation(",'x':2147483647").resolve("minecraft:stone"));
    assertEquals(NONE, withRotation(",'y':-2147483648").resolve("minecraft:stone"));
  }

  @Test
  void theFarthestRightAnglesInTheIntegerRangeHaveAssets() {
    var found =
        assertInstanceOf(
            StateAssets.Found.class,
            withRotation(",'x':2147483610,'y':-2147483610").resolve("minecraft:stone"));

    assertEquals(
        new Orientation(2147483610, -2147483610, false), found.models().getFirst().orientation());
  }

  @Test
  void anXOrYThatIsNotAMultipleOfNinetyGivesNoAssets() {
    for (String rotation : List.of(",'x':45", ",'y':45", ",'x':1", ",'y':-270.0,'x':315")) {
      assertEquals(NONE, withRotation(rotation).resolve("minecraft:stone"), rotation);
    }
  }

  @Test
  void anXOrYThatIsAMultipleOfNinetyOutsideOneTurnHasAssets() {
    var found =
        assertInstanceOf(
            StateAssets.Found.class, withRotation(",'x':-90,'y':4.5e2").resolve("minecraft:stone"));

    assertEquals(new Orientation(-90, 450, false), found.models().getFirst().orientation());
  }

  @Test
  void aRotationOfAPartThatIsNotSelectedGivesNoAssets() {
    for (String apply : List.of("{'model':'block/b','x':45}", "[{'model':'block/b','y':45}]")) {
      Archive archive =
          archive()
              .blockstate(
                  "stone",
                  "{'multipart':["
                      + PART_A
                      + ",{'when':{'facing':'south'},'apply':"
                      + apply
                      + "}]}");

      assertEquals(NONE, archive.resolve("minecraft:stone", "facing", "north"), apply);
    }
  }

  @Test
  void aRotationOfAVariantThatIsNotSelectedGivesNoAssetsWhateverItsPlace() {
    for (String variants :
        List.of(
            "'':{'model':'block/a'},'lit=true':{'model':'block/b','x':45}",
            "'lit=true':{'model':'block/b','y':45},'':{'model':'block/a'}")) {
      Archive archive = archive().blockstate("stone", "{'variants':{" + variants + "}}");

      assertEquals(NONE, archive.resolve("minecraft:stone", "lit", "false"), variants);
    }
  }

  @Test
  void aRotationOfAnItemAfterTheFirstGivesNoAssets() {
    Archive archive =
        archive()
            .blockstate(
                "stone", "{'variants':{'':[{'model':'block/a'},{'model':'block/b','x':45}]}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void rightAnglesOfValuesThatAreNotSelectedHaveAssets() {
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'':[{'model':'block/a'},{'model':'block/b','x':90}],"
                    + "'lit=true':{'model':'block/b','y':-270}}}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
  }

  @Test
  void aValueThatIsNotSelectedIsReadOnlyForTheTurnsItHolds() {
    // A turn that is not an integer, or an item that is not an object, is a shape no step reads.
    Archive archive =
        archive()
            .blockstate(
                "stone",
                "{'variants':{'':[{'model':'block/a'},{'x':'45'},1],'lit=true':{'y':22.5}}}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
  }

  @Test
  void anXJustPastTheIntegerRangeGivesNoAssets() {
    assertEquals(NONE, withRotation(",'x':2147483648").resolve("minecraft:stone"));
    assertEquals(NONE, withRotation(",'y':-2147483649").resolve("minecraft:stone"));
  }

  @Test
  void aRotationThatIsAWholeNumberWrittenOtherwiseIsAnInteger() {
    var found =
        assertInstanceOf(
            StateAssets.Found.class, withRotation(",'x':90.0,'y':9e1").resolve("minecraft:stone"));

    assertEquals(new Orientation(90, 90, false), found.models().getFirst().orientation());
  }

  @Test
  void aRotationOfZeroWithAnyExponentIsTheIntegerZero() {
    for (String zero : List.of("0e50", "-0e50", "0e2147483647", "0e2147483648", "-0", "0.00")) {
      var found =
          assertInstanceOf(
              StateAssets.Found.class,
              withRotation(",'x':" + zero + ",'y':" + zero).resolve("minecraft:stone"),
              zero);

      assertEquals(new Orientation(0, 0, false), found.models().getFirst().orientation(), zero);
    }
  }

  @Test
  void aUvlockThatIsNotABooleanGivesNoAssets() {
    assertEquals(NONE, withRotation(",'uvlock':'true'").resolve("minecraft:stone"));
  }

  @Test
  void aUvlockThatIsNullGivesNoAssets() {
    assertEquals(NONE, withRotation(",'uvlock':null").resolve("minecraft:stone"));
  }

  @Test
  void aModelThatIsNotAStringGivesNoAssets() {
    for (String model : List.of("null", "7", "['block/a']")) {
      Archive archive = archive().blockstate("stone", "{'variants':{'':{'model':" + model + "}}}");

      assertEquals(NONE, archive.resolve("minecraft:stone"), model);
    }
  }

  @Test
  void aSelectedArrayWhoseFirstItemIsNotAnObjectGivesNoAssets() {
    // The last item names a model, so taking any item but the first would give assets.
    Archive archive = archive().blockstate("stone", "{'variants':{'':[1,{'model':'block/a'}]}}");

    assertEquals(NONE, archive.resolve("minecraft:stone"));
  }

  @Test
  void aSelectedArrayTakesItsFirstItemWhateverTheOthersHold() {
    Archive archive =
        archive().blockstate("stone", "{'variants':{'':[{'model':'block/a'},1,null]}}");

    assertEquals(List.of("minecraft:block/a"), models(archive.resolve("minecraft:stone")));
  }
}
