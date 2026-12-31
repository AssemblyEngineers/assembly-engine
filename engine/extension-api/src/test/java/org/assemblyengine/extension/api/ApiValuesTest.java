package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.tools.ToolProvider;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what the API's records check of what they are given.
class ApiValuesTest {
  private static final Member.DataFileKind NO_DATA_FILE_KIND = null;
  private static final Name AREA = new Name("area");
  private static final Name BEAM = new Name("beam");
  private static final Position ORIGIN = new Position(0, 0, 0);
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final Part PART = Part.of(BODY, "a", STONE);
  private static final Lowerer NO_FORMS = _ -> List.of();
  private static final PartLowerer NO_PARTS = _ -> Map.of();
  private static final Rule PASSES = (_, _) -> List.of();
  private static final ReportContributor EMPTY = (_, _) -> new Report.Obj(Map.of());

  // Texts that are not a `Name`: one starts with no lower-case letter, or holds a character that is
  // no lower-case letter, digit or underscore.
  private static final List<String> NOT_NAMES =
      List.of("", "Area", "1area", "_area", "ar-ea", "area ", "área", "ar:ea");

  @Test
  void aNameRefusesANullAndATextThatIsNotAName() {
    assertThrows(NullPointerException.class, () -> new Name(null));
    for (String text : NOT_NAMES) {
      assertThrows(IllegalArgumentException.class, () -> new Name(text), text);
    }

    assertEquals("a_1", new Name("a_1").text());
    assertEquals("z", new Name("z").text());
  }

  @Test
  void aRoleNameRefusesANullAndATextThatIsNotTwoNamesJoinedByAColon() {
    assertThrows(NullPointerException.class, () -> new RoleName(null));
    for (String text :
        List.of("body", "shapes:", ":body", "shapes:body:x", "Shapes:body", "shapes:Body", "")) {
      assertThrows(IllegalArgumentException.class, () -> new RoleName(text), text);
    }

    assertEquals("shapes_2:body_1", new RoleName("shapes_2:body_1").text());
  }

  @Test
  void aMemberRefusesANull() {
    assertThrows(NullPointerException.class, () -> new Member(null, Member.Type.BOX));
    assertThrows(NullPointerException.class, () -> new Member(AREA, null));

    assertEquals(AREA, new Member(AREA, Member.Type.INTEGER).name());
  }

  @Test
  void aKitMemberIsARequiredDataFileUnlessItIsMadeOptional() {
    Member kit = Member.kitFile(AREA);
    assertEquals(Member.Type.DATA_FILE, kit.type());
    assertEquals(Member.Presence.REQUIRED, kit.presence());
    assertEquals(Member.DataFileKind.KIT, kit.dataFileKind());
    Member optional = Member.optional(kit);
    assertEquals(Member.Presence.OPTIONAL, optional.presence());
    assertEquals(Member.DataFileKind.KIT, optional.dataFileKind());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Member(
                AREA,
                Member.Type.INTEGER,
                Member.Presence.REQUIRED,
                List.of(),
                List.of(),
                Member.DataFileKind.KIT));
  }

  @Test
  void anOrdinaryKitInheritsTheSurfaceDefaults(@TempDir java.nio.file.Path output)
      throws Exception {
    var block = new BlockState("demo:solid", Map.of());
    // Compile against the earlier descriptors, then let the parent loader supply the running API.
    var original =
        Files.writeString(
            output.resolve("Kit.java"),
            """
            package org.assemblyengine.extension.api.kit;
            import org.assemblyengine.extension.api.Name;
            import org.assemblyengine.extension.api.space.BlockState;
            public interface Kit {
              Name name();
              BlockState role(Name role);
            }
            """);
    var implementation =
        Files.writeString(
            output.resolve("Legacy.java"),
            """
            import org.assemblyengine.extension.api.Name;
            import org.assemblyengine.extension.api.kit.Kit;
            import org.assemblyengine.extension.api.space.BlockState;
            public final class Legacy implements Kit {
              public Name name() { return new Name("sample"); }
              public BlockState role(Name role) {
                if (!role.text().equals("area")) throw new IllegalStateException("no such role");
                return new BlockState("demo:solid", java.util.Map.of());
              }
            }
            """);
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-proc:none",
                "-classpath",
                System.getProperty("java.class.path"),
                "-d",
                output.toString(),
                original.toString(),
                implementation.toString()));
    try (var loader =
        new URLClassLoader(new URL[] {output.toUri().toURL()}, Kit.class.getClassLoader())) {
      Kit kit = (Kit) loader.loadClass("Legacy").getConstructor().newInstance();
      assertEquals(List.of(), kit.surfaces());
      assertFalse(kit.hasSurface(AREA));
      assertThrows(NullPointerException.class, () -> kit.hasSurface(null));
      assertThrows(IllegalStateException.class, () -> kit.surface(AREA));
      assertEquals(
          List.of(block, block), kit.wholeSurface(AREA).nearest(new Rational(3, 2)).stack());
      assertThrows(IllegalStateException.class, () -> kit.wholeSurface(new Name("missing")));
    }
  }

  @Test
  void aHeadingTurnsAKitFromEastAndNoVerticalSideDoes() {
    assertEquals(0, Kit.turns(Side.EAST));
    assertEquals(1, Kit.turns(Side.SOUTH));
    assertEquals(2, Kit.turns(Side.WEST));
    assertEquals(3, Kit.turns(Side.NORTH));
    assertThrows(IllegalArgumentException.class, () -> Kit.turns(Side.UP));
    assertThrows(IllegalArgumentException.class, () -> Kit.turns(Side.DOWN));
  }

  @Test
  void solvedDataRequiresAnOptionalDataFileAndPreservesTheRawConstructor() throws Exception {
    Member solved = Member.solvedDataFile(AREA);
    assertEquals(Member.Type.DATA_FILE, solved.type());
    assertEquals(Member.Presence.OPTIONAL, solved.presence());
    assertEquals(Member.DataFileKind.SOLVED, solved.dataFileKind());
    assertEquals(solved, Member.optional(solved));
    assertEquals(List.of(), solved.choices());
    assertEquals(List.of(), solved.fields());
    assertEquals(
        List.of(Member.DataFileKind.RAW, Member.DataFileKind.SOLVED, Member.DataFileKind.KIT),
        List.of(Member.DataFileKind.values()));

    Constructor<Member> previous =
        Member.class.getConstructor(
            Name.class, Member.Type.class, Member.Presence.class, List.class, List.class);
    assertEquals(
        Member.DataFileKind.RAW,
        previous
            .newInstance(
                AREA, Member.Type.DATA_FILE, Member.Presence.OPTIONAL, List.of(), List.of())
            .dataFileKind());
    assertThrows(
        NullPointerException.class,
        () ->
            new Member(
                AREA,
                Member.Type.DATA_FILE,
                Member.Presence.OPTIONAL,
                List.of(),
                List.of(),
                NO_DATA_FILE_KIND));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Member(
                AREA,
                Member.Type.INTEGER,
                Member.Presence.OPTIONAL,
                List.of(),
                List.of(),
                Member.DataFileKind.SOLVED));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Member(
                AREA,
                Member.Type.DATA_FILE,
                Member.Presence.REQUIRED,
                List.of(),
                List.of(),
                Member.DataFileKind.SOLVED));
  }

  @Test
  void peerAreasAreOptInBoxesAndCanBeMadeOptional() throws ReflectiveOperationException {
    var marked = Member.peerArea(AREA);
    var optional = Member.optional(marked);
    assertEquals(Member.Type.BOX, marked.type());
    assertEquals(Member.Presence.REQUIRED, marked.presence());
    assertEquals(Member.Presence.OPTIONAL, optional.presence());
    assertTrue(marked.peerArea());
    assertTrue(optional.peerArea());
    assertFalse(Member.optional(AREA, Member.Type.BOX).peerArea());

    var previous =
        Member.class.getConstructor(
            Name.class,
            Member.Type.class,
            Member.Presence.class,
            List.class,
            List.class,
            Member.DataFileKind.class);
    var legacy =
        previous.newInstance(
            AREA,
            Member.Type.BOX,
            Member.Presence.REQUIRED,
            List.of(),
            List.of(),
            Member.DataFileKind.RAW);
    assertFalse(legacy.peerArea());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Member(
                AREA,
                Member.Type.INTEGER,
                Member.Presence.REQUIRED,
                List.of(),
                List.of(),
                Member.DataFileKind.RAW,
                true));
  }

  @Test
  void aRoleRefusesANullNameClassOrScope() {
    var name = new RoleName("shapes:body");

    assertThrows(
        NullPointerException.class, () -> new Role(null, SpatialClass.BODY, Scope.UNSCOPED));
    assertThrows(NullPointerException.class, () -> new Role(name, null, Scope.UNSCOPED));
    assertThrows(NullPointerException.class, () -> new Role(name, SpatialClass.BODY, null));
  }

  @Test
  void aKindAndARoleDeclarationRefuseANullAndAListHoldingOne() {
    Member member = new Member(AREA, Member.Type.BOX);
    List<Member> withNull = Arrays.asList(member, null);
    List<Read> readsWithNull = Arrays.asList((Read) null);

    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(null, List.of(), List.of(), List.of(), NO_FORMS));
    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(BEAM, null, List.of(), List.of(), NO_FORMS));
    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(BEAM, List.of(), null, List.of(), NO_FORMS));
    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(BEAM, List.of(), List.of(), null, NO_FORMS));
    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(BEAM, List.of(), List.of(), List.of(), null));

    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(BEAM, withNull, List.of(), List.of(), NO_FORMS));
    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(BEAM, List.of(), withNull, List.of(), NO_FORMS));
    assertThrows(
        NullPointerException.class,
        () -> new ElementKind(BEAM, List.of(), List.of(), readsWithNull, NO_FORMS));

    assertThrows(NullPointerException.class, () -> new ElementKind(null));
    assertThrows(NullPointerException.class, () -> new PartKind(null, List.of(), NO_PARTS));
    assertThrows(NullPointerException.class, () -> new PartKind(BEAM, null, NO_PARTS));
    assertThrows(NullPointerException.class, () -> new PartKind(BEAM, withNull, NO_PARTS));
    assertThrows(NullPointerException.class, () -> new PartKind(BEAM, List.of(), null));
    assertThrows(
        NullPointerException.class,
        () -> new RoleDeclaration(null, SpatialClass.BODY, Scope.SCOPED));
    assertThrows(NullPointerException.class, () -> new RoleDeclaration(BEAM, null, Scope.SCOPED));
    assertThrows(
        NullPointerException.class, () -> new RoleDeclaration(BEAM, SpatialClass.BODY, null));
  }

  @Test
  void aKindHoldsCopiesOfItsLists() {
    var members = new ArrayList<>(List.of(new Member(AREA, Member.Type.BOX)));
    var features = new ArrayList<>(List.of(new Member(new Name("level"), Member.Type.INTEGER)));
    var reads = new ArrayList<Read>(List.of(new Read.OfFeature(new Name("on"), AREA)));
    var kind = new ElementKind(BEAM, members, features, reads, NO_FORMS);
    var part = new PartKind(BEAM, members, NO_PARTS);

    members.add(new Member(new Name("size"), Member.Type.INTEGER));
    features.clear();
    reads.clear();

    assertEquals(List.of(new Member(AREA, Member.Type.BOX)), kind.members());
    assertEquals(List.of(new Member(new Name("level"), Member.Type.INTEGER)), kind.features());
    assertEquals(List.of(new Read.OfFeature(new Name("on"), AREA)), kind.reads());
    assertEquals(List.of(new Member(AREA, Member.Type.BOX)), part.members());
  }

  @Test
  void aGroupOfSettingsRefusesANullGroupANullListAndAListHoldingANull() {
    Member member = Member.optional(new Name("min_radius"), Member.Type.INTEGER);
    List<Member> withNull = Arrays.asList(member, null);

    assertThrows(NullPointerException.class, () -> new SettingsDeclaration(null, List.of()));
    assertThrows(NullPointerException.class, () -> new SettingsDeclaration(BEAM, null));
    assertThrows(NullPointerException.class, () -> new SettingsDeclaration(BEAM, withNull));

    assertEquals(BEAM, new SettingsDeclaration(BEAM, List.of(member)).group());
  }

  @Test
  void aGroupOfSettingsHoldsAnUnmodifiableCopyOfItsMembersInTheOrderGiven() {
    var radius = Member.optional(new Name("min_radius"), Member.Type.INTEGER);
    var grade = Member.number(new Name("max_grade_percent"));
    var members = new ArrayList<>(List.of(radius, grade));
    var group = new SettingsDeclaration(BEAM, members);

    members.clear();
    members.add(radius);

    assertEquals(List.of(radius, grade), group.members());
    assertThrows(UnsupportedOperationException.class, () -> group.members().add(radius));
    assertThrows(UnsupportedOperationException.class, () -> group.members().clear());
  }

  @Test
  void aKindByItsNameAloneHasNothingAndLowersToNoForms() throws LoweringRefusal {
    var kind = new ElementKind(BEAM);

    assertEquals(BEAM, kind.name());
    assertEquals(List.of(), kind.members());
    assertEquals(List.of(), kind.features());
    assertEquals(List.of(), kind.reads());
    assertEquals(List.of(), kind.lowerer().lower(null));
  }

  @Test
  void aKindThatSetsNoCellsKeepsItsReadsAndItsLowererWhenRebuilt() {
    var source = new Member(new Name("source"), Member.Type.ELEMENT);
    var digest = new Read.OfDigest(source.name());
    var members = new ArrayList<>(List.of(source));
    var reads = new ArrayList<Read>(List.of(digest));
    Lowerer check =
        _ -> {
          throw new LoweringRefusal("Recheck.");
        };
    var kind = ElementKind.noCells(BEAM, members, reads, check);
    members.clear();
    reads.clear();

    assertFalse(kind.dataOnly());
    assertTrue(kind.requiresEmptyForms());
    assertEquals(List.of(source), kind.members());
    assertEquals(List.of(digest), kind.reads());
    assertEquals(List.of(), kind.features());
    assertEquals(
        "Recheck.",
        assertThrows(LoweringRefusal.class, () -> kind.lowerer().lower(null)).getMessage());
    var rebuilt = new ElementKind(BEAM, kind.members(), List.of(), kind.reads(), kind.lowerer());
    assertEquals(kind, rebuilt);
    assertEquals(kind, ElementKind.noCells(BEAM, kind.members(), kind.reads(), kind.lowerer()));
    assertTrue(
        kind.withPresentation(new MemberPresentation.Kind(List.of(), List.of()))
            .requiresEmptyForms());
    assertFalse(
        new ElementKind(BEAM, kind.members(), List.of(), kind.reads(), check).requiresEmptyForms());
    assertFalse(ElementKind.dataOnly(BEAM, List.of()).requiresEmptyForms());
  }

  @Test
  void aKindThatSetsNoCellsNeedsARealLowererAndCannotPublishFeatures() {
    var marker = ElementKind.dataOnly(BEAM, List.of()).lowerer();
    var check = ElementKind.noCells(BEAM, List.of(), List.of(), NO_FORMS);
    var feature = new Member(new Name("level"), Member.Type.INTEGER);
    assertThrows(
        NullPointerException.class, () -> ElementKind.noCells(BEAM, List.of(), List.of(), null));
    assertThrows(
        IllegalArgumentException.class,
        () -> ElementKind.noCells(BEAM, List.of(), List.of(), marker));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ElementKind(BEAM, List.of(), List.of(feature), List.of(), check.lowerer()));
  }

  @Test
  void aDataOnlyKindHoldsACopyOfItsMembersAndNoFeatureOrRead() {
    var members = new ArrayList<>(List.of(new Member(AREA, Member.Type.BOX)));
    var kind = ElementKind.dataOnly(BEAM, members);

    members.clear();

    assertTrue(kind.dataOnly());
    assertEquals(BEAM, kind.name());
    assertEquals(List.of(new Member(AREA, Member.Type.BOX)), kind.members());
    assertEquals(List.of(), kind.features());
    assertEquals(List.of(), kind.reads());
  }

  @Test
  void aKindWithAnyOtherLowererIsNotDataOnlyEvenWhenItGivesNoForms() {
    assertFalse(new ElementKind(BEAM).dataOnly());
    assertFalse(new ElementKind(BEAM, List.of(), List.of(), List.of(), NO_FORMS).dataOnly());
    assertNotEquals(ElementKind.dataOnly(BEAM, List.of()), new ElementKind(BEAM));
  }

  @Test
  void aKindMadeFromTheComponentsOfADataOnlyKindIsEqualToItAndDataOnlyToo() {
    var declared = ElementKind.dataOnly(BEAM, List.of(new Member(AREA, Member.Type.BOX)));
    var rebuilt =
        new ElementKind(
            declared.name(),
            declared.members(),
            declared.features(),
            declared.reads(),
            declared.lowerer());

    assertTrue(rebuilt.dataOnly());
    assertEquals(declared, rebuilt);
  }

  @Test
  void aDataOnlyKindsLowererGivesNoForms() throws LoweringRefusal {
    var kind = ElementKind.dataOnly(BEAM, List.of());

    assertEquals(List.of(), kind.lowerer().lower(null));
  }

  @Test
  void aDataOnlyKindRefusesANullAndAListHoldingOne() {
    Member member = new Member(AREA, Member.Type.BOX);
    List<Member> withNull = Arrays.asList(member, null);

    assertThrows(NullPointerException.class, () -> ElementKind.dataOnly(null, List.of()));
    assertThrows(NullPointerException.class, () -> ElementKind.dataOnly(BEAM, null));
    assertThrows(NullPointerException.class, () -> ElementKind.dataOnly(BEAM, withNull));
  }

  @Test
  void aConditionRefusesANullAndAListHoldingOneAndHoldsCopies() {
    List<Name> kindsWithNull = Arrays.asList(BEAM, null);
    List<String> blocksWithNull = Arrays.asList("minecraft:stone", null);
    var kinds = new ArrayList<>(List.of(BEAM));
    var blocks = new ArrayList<>(List.of("minecraft:stone"));
    var seam = new SeamCondition(BEAM, kinds, blocks);
    var support =
        new SupportCondition(BEAM, BODY, Side.DOWN, blocks, SupportCondition.SturdyFace.MEETS);

    kinds.add(AREA);
    blocks.add("minecraft:dirt");

    assertThrows(NullPointerException.class, () -> new SeamCondition(null, List.of(), List.of()));
    assertThrows(NullPointerException.class, () -> new SeamCondition(BEAM, null, List.of()));
    assertThrows(NullPointerException.class, () -> new SeamCondition(BEAM, List.of(), null));
    assertThrows(
        NullPointerException.class, () -> new SeamCondition(BEAM, kindsWithNull, List.of()));
    assertThrows(
        NullPointerException.class, () -> new SeamCondition(BEAM, List.of(), blocksWithNull));

    for (int missing = 0; missing < 5; missing++) {
      int at = missing;
      assertThrows(
          NullPointerException.class,
          () ->
              new SupportCondition(
                  at == 0 ? null : BEAM,
                  at == 1 ? null : BODY,
                  at == 2 ? null : Side.DOWN,
                  at == 3 ? null : List.of(),
                  at == 4 ? null : SupportCondition.SturdyFace.MEETS),
          "argument " + at);
    }

    assertThrows(
        NullPointerException.class,
        () ->
            new SupportCondition(
                BEAM, BODY, Side.UP, blocksWithNull, SupportCondition.SturdyFace.MEETS));

    assertEquals(List.of(BEAM), seam.kinds());
    assertEquals(List.of("minecraft:stone"), seam.blocks());
    assertEquals(List.of("minecraft:stone"), support.blocks());
  }

  @Test
  void finishedRuleHeightsAndNulls() {
    assertThrows(
        NullPointerException.class, () -> new FinishedRuleDeclaration(null, AREA, 1, PASSES));
    assertThrows(
        NullPointerException.class, () -> new FinishedRuleDeclaration(BEAM, null, 1, PASSES));
    assertThrows(
        NullPointerException.class, () -> new FinishedRuleDeclaration(BEAM, AREA, 1, null));
    for (int height : List.of(-1, 0, 65, Integer.MAX_VALUE)) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new FinishedRuleDeclaration(BEAM, AREA, height, PASSES));
    }
    assertEquals(1, new FinishedRuleDeclaration(BEAM, AREA, 1, PASSES).height());
    assertEquals(64, new FinishedRuleDeclaration(BEAM, AREA, 64, PASSES).height());
  }

  @Test
  void aRuleDeclarationRefusesANullAndAMarginOutsideOneToSixteen() {
    assertThrows(NullPointerException.class, () -> new RuleDeclaration(null, AREA, 1, PASSES));
    assertThrows(NullPointerException.class, () -> new RuleDeclaration(BEAM, null, 1, PASSES));
    assertThrows(NullPointerException.class, () -> new RuleDeclaration(BEAM, AREA, 1, null));

    for (int margin : new int[] {0, 17, -1, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new RuleDeclaration(BEAM, AREA, margin, PASSES),
          "margin " + margin);
    }

    assertEquals(1, new RuleDeclaration(BEAM, AREA, 1, PASSES).margin());
    assertEquals(16, new RuleDeclaration(BEAM, AREA, 16, PASSES).margin());
  }

  @Test
  void aReportDeclarationRefusesANull() {
    assertThrows(NullPointerException.class, () -> new ReportDeclaration(null, AREA, EMPTY));
    assertThrows(NullPointerException.class, () -> new ReportDeclaration(BEAM, null, EMPTY));
    assertThrows(NullPointerException.class, () -> new ReportDeclaration(BEAM, AREA, null));
  }

  @Test
  void aProblemRefusesANullAndKeepsItsPositionsInOrderAsAnUnmodifiableList() {
    assertThrows(NullPointerException.class, () -> new PositionedRule.Problem(null, List.of()));
    assertThrows(NullPointerException.class, () -> new PositionedRule.Problem("a", null));
    assertThrows(
        NullPointerException.class,
        () -> new PositionedRule.Problem("a", Arrays.asList(ORIGIN, null)));

    var given = new ArrayList<>(List.of(new Position(2, 0, 0), ORIGIN, new Position(2, 0, 0)));
    var problem = new PositionedRule.Problem("a", given);
    given.clear();

    // Neither sorted nor made distinct: the plan does both, and the record keeps what it is given.
    assertEquals(
        List.of(new Position(2, 0, 0), ORIGIN, new Position(2, 0, 0)), problem.positions());
    assertThrows(UnsupportedOperationException.class, () -> problem.positions().add(ORIGIN));
  }

  @Test
  void aProblemChecksNeitherTheLengthNorTheCharactersOfItsText() {
    assertEquals("x".repeat(201), new PositionedRule.Problem("x".repeat(201), List.of()).text());
    assertEquals("a\nb\r", new PositionedRule.Problem("a\nb\r", List.of()).text());
    assertEquals("", new PositionedRule.Problem("", List.of()).text());
  }

  @Test
  void aPositionedRuleIsARuleAndItsCheckGivesTheTextsOfItsProblemsInOrder() {
    PositionedRule rule =
        (_, _) ->
            List.of(
                new PositionedRule.Problem("b", List.of(ORIGIN)),
                new PositionedRule.Problem("a", List.of()));

    Rule asRule = rule;
    var declaration = new RuleDeclaration(BEAM, AREA, 1, rule);

    assertEquals(List.of("b", "a"), asRule.check(null, null));
    assertEquals(rule, declaration.rule());
  }

  @Test
  void aRefusalWithoutAMessageHasNoneAndOneWithAMessageGivesIt() {
    assertNull(new LoweringRefusal().getMessage());
    assertEquals(
        "span must be at least 2 cells",
        new LoweringRefusal("span must be at least 2 cells").getMessage());
    assertEquals("", new LoweringRefusal("").getMessage());
  }

  @Test
  void aRefusalRefusesANullMessageOneOverTwoHundredCodePointsAndALineBreak() {
    assertThrows(NullPointerException.class, () -> new LoweringRefusal(null));
    assertThrows(IllegalArgumentException.class, () -> new LoweringRefusal("x".repeat(201)));
    assertThrows(IllegalArgumentException.class, () -> new LoweringRefusal("a\nb"));
    assertThrows(IllegalArgumentException.class, () -> new LoweringRefusal("a\rb"));
    assertThrows(IllegalArgumentException.class, () -> new LoweringRefusal("\n"));
    assertThrows(IllegalArgumentException.class, () -> new LoweringRefusal("\r"));

    // The limit counts code points: 200 characters outside the basic plane are 400 chars.
    String supplementary = "😀";
    assertEquals(400, supplementary.repeat(200).length());
    assertEquals(
        supplementary.repeat(200), new LoweringRefusal(supplementary.repeat(200)).getMessage());
    assertThrows(
        IllegalArgumentException.class, () -> new LoweringRefusal(supplementary.repeat(201)));
    assertEquals("x".repeat(200), new LoweringRefusal("x".repeat(200)).getMessage());
  }

  @Test
  void aSpatialClassGivesItsNameInLowerCaseAndTheClassesAreInRankOrder() {
    var texts = new ArrayList<String>();
    for (SpatialClass spatialClass : SpatialClass.values()) {
      texts.add(spatialClass.text());
    }

    // The constants come in the order the contract gives.
    assertEquals(
        List.of("earth", "envelope", "body", "surface", "overlay", "edge", "fixture"), texts);

    assertEquals(
        List.of("FIRM", "YIELDING"), Arrays.stream(Firmness.values()).map(Firmness::name).toList());
    assertEquals(
        List.of("UNSCOPED", "SCOPED"), Arrays.stream(Scope.values()).map(Scope::name).toList());
  }

  @Test
  void theMemberTypesAddChoiceAndRecordsAfterPositionsThenNumberElementsIntegersAndName() {
    // The list keeps the existing types in place, since a component stores their ordinals.
    assertEquals(
        List.of(
            "BOX",
            "INTEGER",
            "RESOURCE_ID",
            "ELEMENT",
            "DATA_FILE",
            "POSITIONS",
            "CHOICE",
            "RECORDS",
            "NUMBER",
            "ELEMENTS",
            "INTEGERS",
            "NAME"),
        Arrays.stream(Member.Type.values()).map(Member.Type::name).toList());
    assertEquals(
        List.of("REQUIRED", "OPTIONAL"),
        Arrays.stream(Member.Presence.values()).map(Member.Presence::name).toList());
  }

  @Test
  void anElementListMemberIsRequiredAndHoldsNeitherChoicesNorFields() {
    Member list = Member.elements(BEAM);

    assertEquals(Member.Type.ELEMENTS, list.type());
    assertEquals(Member.Presence.REQUIRED, list.presence());
    assertEquals(BEAM, list.name());
    assertEquals(List.of(), list.choices());
    assertEquals(List.of(), list.fields());
    assertEquals(new Member(BEAM, Member.Type.ELEMENTS), list);
    assertThrows(NullPointerException.class, () -> Member.elements(null));
  }

  @Test
  void anIntegerListMemberIsRequiredAndHoldsNeitherChoicesNorFields() {
    Member list = Member.integers(BEAM);

    assertEquals(Member.Type.INTEGERS, list.type());
    assertEquals(Member.Presence.REQUIRED, list.presence());
    assertEquals(BEAM, list.name());
    assertEquals(List.of(), list.choices());
    assertEquals(List.of(), list.fields());
    assertEquals(new Member(BEAM, Member.Type.INTEGERS), list);
    assertEquals(Member.optional(BEAM, Member.Type.INTEGERS), Member.optional(list));
    assertThrows(NullPointerException.class, () -> Member.integers(null));
  }

  @Test
  void anOptionalElementListKeepsItsTypeAndNoOtherTypeHoldsFieldsOrChoicesForIt() {
    Member optional = Member.optional(Member.elements(BEAM));

    assertEquals(Member.Presence.OPTIONAL, optional.presence());
    assertEquals(Member.Type.ELEMENTS, optional.type());
    assertEquals(Member.optional(BEAM, Member.Type.ELEMENTS), optional);
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Member(
                BEAM, Member.Type.ELEMENTS, Member.Presence.REQUIRED, List.of("a"), List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Member(
                BEAM,
                Member.Type.ELEMENTS,
                Member.Presence.REQUIRED,
                List.of(),
                List.of(Member.required(AREA, Member.Type.BOX))));
  }

  @Test
  void aMemberMadeByTwoPartsIsRequiredWithNoChoices() {
    Member member = new Member(AREA, Member.Type.BOX);

    assertEquals(Member.Presence.REQUIRED, member.presence());
    assertEquals(List.of(), member.choices());
    assertEquals(member, Member.required(AREA, Member.Type.BOX));
    assertEquals(new Member(AREA, Member.Type.BOX, Member.Presence.REQUIRED, List.of()), member);
  }

  // A jar built against level 0.5.3 links to this constructor by its descriptor, so it stays a
  // public constructor of `Member` even when the record gains components later.
  @Test
  void aMemberHasAPublicConstructorOfNameTypePresenceAndChoices()
      throws ReflectiveOperationException {
    Constructor<Member> constructor =
        Member.class.getConstructor(
            Name.class, Member.Type.class, Member.Presence.class, List.class);

    Member made =
        constructor.newInstance(
            AREA, Member.Type.CHOICE, Member.Presence.OPTIONAL, List.of("tunnel", "surface"));

    assertEquals(true, Modifier.isPublic(constructor.getModifiers()));
    assertEquals(Member.optional(Member.choice(AREA, "tunnel", "surface")), made);
  }

  // A jar built against level 0.5.23 links to these constructors by their descriptors, so each
  // stays
  // public and gives a member that holds no local name.
  @Test
  void aComponentBuiltBeforeLocalNamesStillLinksToEveryConstructor()
      throws ReflectiveOperationException {
    List<Class<?>> all =
        List.of(
            Name.class,
            Member.Type.class,
            Member.Presence.class,
            List.class,
            List.class,
            Member.DataFileKind.class,
            boolean.class);
    var arguments =
        List.<Object>of(
            AREA,
            Member.Type.BOX,
            Member.Presence.REQUIRED,
            List.of(),
            List.of(),
            Member.DataFileKind.RAW,
            false);

    // The constructors of level 0.5.23 took two parts, or the first four to seven of them.
    for (int parts : List.of(2, 4, 5, 6, 7)) {
      List<Class<?>> types = new ArrayList<>(all.subList(0, parts));
      List<Object> values = new ArrayList<>(arguments.subList(0, parts));

      Member made =
          Member.class.getConstructor(types.toArray(Class<?>[]::new)).newInstance(values.toArray());

      assertEquals(Optional.empty(), made.names(), "of " + parts);
    }
  }

  @Test
  void aNameMemberHoldsItsScopeAndUseAndNoOtherMemberDoes() {
    var scope = new Name("guide");
    Member defines = Member.definesName(AREA, scope);

    assertEquals(Member.Type.NAME, defines.type());
    assertEquals(Member.Presence.REQUIRED, defines.presence());
    assertEquals(
        Optional.of(new Member.LocalNames(scope, Member.LocalNames.Use.DEFINES)), defines.names());
    assertEquals(
        Optional.of(new Member.LocalNames(scope, Member.LocalNames.Use.REFERS)),
        Member.refersToName(AREA, scope).names());
    assertEquals(
        Optional.of(new Member.LocalNames(scope, Member.LocalNames.Use.OPEN)),
        Member.openName(AREA, scope).names());
    assertEquals(defines.names(), Member.optional(defines).names());
    assertEquals(Member.Presence.OPTIONAL, Member.optional(defines).presence());

    assertThrows(IllegalArgumentException.class, () -> new Member(AREA, Member.Type.NAME));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Member(
                AREA,
                Member.Type.ELEMENT,
                Member.Presence.REQUIRED,
                List.of(),
                List.of(),
                Member.DataFileKind.RAW,
                false,
                defines.names()));
    assertThrows(NullPointerException.class, () -> Member.definesName(AREA, null));
  }

  @Test
  void anOptionalMemberDiffersFromTheRequiredOneInItsPresenceAlone() {
    Member required = Member.required(AREA, Member.Type.INTEGER);
    Member optional = Member.optional(AREA, Member.Type.INTEGER);

    assertEquals(Member.Presence.OPTIONAL, optional.presence());
    assertEquals(optional, Member.optional(required));
    assertEquals(required.name(), optional.name());
    assertEquals(required.type(), optional.type());
    assertEquals(false, required.equals(optional));
  }

  @Test
  void anOptionalChoiceKeepsItsValuesInTheOrderGiven() {
    Member choice = Member.optional(Member.choice(AREA, "tunnel", "surface", "viaduct"));

    assertEquals(Member.Type.CHOICE, choice.type());
    assertEquals(Member.Presence.OPTIONAL, choice.presence());
    assertEquals(List.of("tunnel", "surface", "viaduct"), choice.choices());
    assertEquals(Member.Presence.REQUIRED, Member.choice(AREA, "a").presence());
  }

  @Test
  void aMemberRefusesANullPartAndANullChoice() {
    var choices = new ArrayList<String>();
    choices.add(null);

    assertThrows(
        NullPointerException.class, () -> new Member(AREA, Member.Type.BOX, null, List.of()));
    assertThrows(
        NullPointerException.class,
        () -> new Member(AREA, Member.Type.BOX, Member.Presence.REQUIRED, null));
    assertThrows(
        NullPointerException.class,
        () -> new Member(AREA, Member.Type.CHOICE, Member.Presence.REQUIRED, choices));
    assertThrows(NullPointerException.class, () -> Member.choice(null, "a"));
    assertThrows(NullPointerException.class, () -> Member.choice(AREA, (String[]) null));
    assertThrows(NullPointerException.class, () -> Member.choice(AREA, "a", null));
    assertThrows(NullPointerException.class, () -> Member.optional(null, Member.Type.BOX));
    assertThrows(NullPointerException.class, () -> Member.optional(AREA, null));
    assertThrows(NullPointerException.class, () -> Member.optional((Member) null));
    assertThrows(NullPointerException.class, () -> Member.required(null, Member.Type.BOX));
  }

  @Test
  void onlyAMemberOfTypeChoiceHasChoices() {
    for (Member.Type type : Member.Type.values()) {
      if (type == Member.Type.CHOICE) {
        continue;
      }
      assertThrows(
          IllegalArgumentException.class,
          () -> new Member(AREA, type, Member.Presence.REQUIRED, List.of("a")),
          type.name());
    }

    assertEquals(
        List.of(),
        new Member(AREA, Member.Type.CHOICE, Member.Presence.REQUIRED, List.of()).choices());
  }

  // A jar built against level 0.5.3 links to the four-part constructor by its descriptor, and the
  // five-part one is the record's canonical constructor.
  @Test
  void aMemberKeepsItsFourPartConstructorBesideTheCanonicalOneWithFields()
      throws ReflectiveOperationException {
    Constructor<Member> fourParts =
        Member.class.getConstructor(
            Name.class, Member.Type.class, Member.Presence.class, List.class);
    Constructor<Member> fiveParts =
        Member.class.getConstructor(
            Name.class, Member.Type.class, Member.Presence.class, List.class, List.class);
    Member field = Member.required(BEAM, Member.Type.INTEGER);

    Member four =
        fourParts.newInstance(AREA, Member.Type.RECORDS, Member.Presence.OPTIONAL, List.of());
    Member five =
        fiveParts.newInstance(
            AREA, Member.Type.RECORDS, Member.Presence.OPTIONAL, List.of(), List.of(field));

    assertEquals(List.of(), four.fields());
    assertEquals(List.of(field), five.fields());
    assertEquals(Member.optional(AREA, Member.Type.RECORDS), four);
    assertEquals(Member.optional(Member.records(AREA, field)), five);
  }

  @Test
  void aRecordsMemberIsRequiredAndKeepsItsFieldsInTheOrderGiven() {
    Member from = Member.required(new Name("from"), Member.Type.INTEGER);
    Member mode = Member.choice(new Name("mode"), "tunnel", "surface");
    Member area = Member.required(AREA, Member.Type.BOX);

    Member rows = Member.records(BEAM, from, mode, area);

    assertEquals(Member.Type.RECORDS, rows.type());
    assertEquals(Member.Presence.REQUIRED, rows.presence());
    assertEquals(BEAM, rows.name());
    assertEquals(List.of(), rows.choices());
    assertEquals(List.of(from, mode, area), rows.fields());
    assertEquals(List.of(), Member.records(BEAM).fields());
    assertEquals(Member.Type.RECORDS, Member.records(BEAM).type());
  }

  @Test
  void anOptionalRecordsMemberKeepsItsFields() {
    Member from = Member.required(new Name("from"), Member.Type.INTEGER);

    Member optional = Member.optional(Member.records(BEAM, from));

    assertEquals(Member.Presence.OPTIONAL, optional.presence());
    assertEquals(List.of(from), optional.fields());
    assertEquals(Member.Type.RECORDS, optional.type());
  }

  @Test
  void aMemberRefusesANullField() {
    var fields = new ArrayList<Member>();
    fields.add(null);

    assertThrows(NullPointerException.class, () -> Member.records(null));
    assertThrows(NullPointerException.class, () -> Member.records(BEAM, (Member[]) null));
    assertThrows(
        NullPointerException.class,
        () -> Member.records(BEAM, Member.required(AREA, Member.Type.BOX), null));
    assertThrows(
        NullPointerException.class,
        () -> new Member(BEAM, Member.Type.RECORDS, Member.Presence.REQUIRED, List.of(), fields));
    assertThrows(
        NullPointerException.class,
        () -> new Member(BEAM, Member.Type.RECORDS, Member.Presence.REQUIRED, List.of(), null));
  }

  @Test
  void onlyAMemberOfTypeRecordsHasFields() {
    Member field = Member.required(AREA, Member.Type.BOX);
    for (Member.Type type : Member.Type.values()) {
      if (type == Member.Type.RECORDS) {
        continue;
      }
      assertThrows(
          IllegalArgumentException.class,
          () -> new Member(BEAM, type, Member.Presence.REQUIRED, List.of(), List.of(field)),
          type.name());
    }
  }

  @Test
  void aMemberHoldsACopyOfItsFields() {
    var fields = new ArrayList<>(List.of(Member.required(AREA, Member.Type.BOX)));
    Member member =
        new Member(BEAM, Member.Type.RECORDS, Member.Presence.REQUIRED, List.of(), fields);
    fields.add(Member.required(BEAM, Member.Type.BOX));

    assertEquals(List.of(Member.required(AREA, Member.Type.BOX)), member.fields());
    assertThrows(
        UnsupportedOperationException.class,
        () -> member.fields().add(Member.required(BEAM, Member.Type.BOX)));
  }

  @Test
  void aMemberHoldsACopyOfItsChoices() {
    var values = new ArrayList<>(List.of("a", "b"));
    Member member = new Member(AREA, Member.Type.CHOICE, Member.Presence.REQUIRED, values);
    values.add("c");

    assertEquals(List.of("a", "b"), member.choices());
    assertThrows(UnsupportedOperationException.class, () -> member.choices().add("c"));
  }

  @Test
  void aReadAValueAndAFeatureRefuseANull() {
    var on = new Name("on");
    var level = new Name("level");
    var body = new RoleName("shapes:body");

    assertThrows(NullPointerException.class, () -> new Read.OfFeature(null, level));
    assertThrows(NullPointerException.class, () -> new Read.OfFeature(on, null));
    assertThrows(NullPointerException.class, () -> new Read.OfFacet(null, body));
    assertThrows(NullPointerException.class, () -> new Read.OfFacet(on, null));

    assertThrows(NullPointerException.class, () -> new Value.OfBox(null));
    assertThrows(NullPointerException.class, () -> new Value.OfResourceId(null));
    assertThrows(NullPointerException.class, () -> new Form.Feature(null, new Value.OfInteger(1)));
    assertThrows(NullPointerException.class, () -> new Form.Feature(level, null));

    assertThrows(NullPointerException.class, () -> new Read.OfComposedFacet(null, body));
    assertThrows(NullPointerException.class, () -> new Read.OfComposedFacet(on, null));

    assertEquals(on, new Read.OfComposedFacet(on, body).member());
  }

  @Test
  void aDigestReadRefusesANullMemberAndKeepsTheMemberItIsGiven() {
    var on = new Name("on");

    var thrown = assertThrows(NullPointerException.class, () -> new Read.OfDigest(null));
    assertEquals("a digest read needs a member", thrown.getMessage());

    assertEquals(on, new Read.OfDigest(on).member());
    assertEquals(new Read.OfDigest(on), new Read.OfDigest(new Name("on")));
    assertNotEquals(new Read.OfDigest(on), new Read.OfDigest(new Name("after")));
    // A read of a digest is equal to no read of a feature, a facet or a composed facet.
    assertNotEquals(new Read.OfDigest(on), new Read.OfFeature(on, new Name("level")));
  }

  @Test
  void aTerminalRefusesANullPositionAndANullSide() {
    assertThrows(NullPointerException.class, () -> new Form.Terminal(null, Side.EAST));
    assertThrows(NullPointerException.class, () -> new Form.Terminal(ORIGIN, null));

    var terminal = new Form.Terminal(ORIGIN, Side.EAST);

    assertEquals(ORIGIN, terminal.at());
    assertEquals(Side.EAST, terminal.facing());
  }

  @Test
  void aSpanAndACarrierRefuseANull() {
    var box = new Box(ORIGIN, ORIGIN);

    assertThrows(NullPointerException.class, () -> new Form.Span(null, "the middle"));
    assertThrows(NullPointerException.class, () -> new Form.Span(box, null));
    assertThrows(NullPointerException.class, () -> new Form.Carrier(null, box));
    assertThrows(NullPointerException.class, () -> new Form.Carrier(BEAM, null));
  }

  @Test
  void aSpansLabelHasOneToTwoHundredCodePointsAndNoLineBreak() {
    var box = new Box(ORIGIN, ORIGIN);
    for (String refused : List.of("", "x".repeat(201), "a\nb", "a\rb", "\n", "\r")) {
      assertThrows(IllegalArgumentException.class, () -> new Form.Span(box, refused));
    }

    // The limit counts code points: 200 characters outside the basic plane are 400 chars.
    String supplementary = "😀";
    for (String label : List.of("x", "x".repeat(200), supplementary.repeat(200))) {
      assertEquals(label, new Form.Span(box, label).label());
    }
    assertThrows(
        IllegalArgumentException.class, () -> new Form.Span(box, supplementary.repeat(201)));
  }

  @Test
  void copiesDoNotHandTheirStorageToAnInputMapCallback() {
    var properties = new CallbackRetainingMap<String, String>();
    properties.put("face", "floor");
    var parts = new CallbackRetainingMap<Position, Part>();
    parts.put(ORIGIN, PART);
    var members = new CallbackRetainingMap<String, Report>();
    members.put("a", new Report.Int(1));

    var state = new BlockState("minecraft:lever", properties);
    var cells = new Form.Cells(parts);
    var object = new Report.Obj(members);

    properties.replay("face", "wall");
    parts.replay(new Position(1, 0, 0), PART);
    members.replay("b", new Report.Int(2));

    assertEquals(Map.of("face", "floor"), state.properties());
    assertEquals(Map.of(ORIGIN, PART), cells.parts());
    assertEquals(Map.of("a", new Report.Int(1)), object.members());
    assertThrows(UnsupportedOperationException.class, () -> state.properties().clear());
    assertThrows(UnsupportedOperationException.class, () -> cells.parts().clear());
    assertThrows(UnsupportedOperationException.class, () -> object.members().clear());
  }

  @Test
  void aBlockStateGivesAPropertyItHoldsAndTheOtherValueForOneItDoesNot() {
    var slab = new BlockState("minecraft:oak_slab", Map.of("waterlogged", "true"));

    assertEquals("true", slab.property("waterlogged", "false"));
    assertEquals("bottom", slab.property("type", "bottom"));
    assertEquals("", STONE.property("waterlogged", ""));
  }

  @Test
  void aBlockStateRefusesANullPropertyNameAndANullOtherValue() {
    var slab = new BlockState("minecraft:oak_slab", Map.of("waterlogged", "true"));

    assertThrows(NullPointerException.class, () -> slab.property(null, "false"));
    assertThrows(NullPointerException.class, () -> slab.property("waterlogged", null));
    assertThrows(NullPointerException.class, () -> STONE.property("waterlogged", null));
  }

  @Test
  void aRationalRefusesADenominatorThatIsNotPositive() {
    assertThrows(IllegalArgumentException.class, () -> new Rational(1, 0));
    assertThrows(IllegalArgumentException.class, () -> new Rational(1, -2));
    assertThrows(IllegalArgumentException.class, () -> new Rational(0, 0));
    assertThrows(IllegalArgumentException.class, () -> new Rational(1, Long.MIN_VALUE));
  }

  @Test
  void aRationalRefusesPartsWithACommonDivisorSoZeroIsOnlyZeroOverOne() {
    assertThrows(IllegalArgumentException.class, () -> new Rational(2, 4));
    assertThrows(IllegalArgumentException.class, () -> new Rational(-4, 6));
    assertThrows(IllegalArgumentException.class, () -> new Rational(0, 5));
    assertThrows(IllegalArgumentException.class, () -> new Rational(Long.MIN_VALUE, 2));
    assertThrows(
        IllegalArgumentException.class, () -> new Rational(Long.MAX_VALUE, Long.MAX_VALUE));
    assertThrows(IllegalArgumentException.class, () -> new Rational(Long.MIN_VALUE, 1L << 62));

    assertEquals(0, new Rational(0, 1).numerator());
    assertEquals(1, new Rational(0, 1).denominator());
    assertEquals(Long.MIN_VALUE, new Rational(Long.MIN_VALUE, 1).numerator());
    assertEquals(Long.MIN_VALUE, new Rational(Long.MIN_VALUE, Long.MAX_VALUE).numerator());
    assertEquals(-1, new Rational(-1, Long.MAX_VALUE).numerator());
  }

  @Test
  void twoRationalsAreEqualExactlyWhenBothPartsAre() {
    assertEquals(new Rational(1, 2), new Rational(1, 2));
    assertEquals(new Rational(1, 2).hashCode(), new Rational(1, 2).hashCode());
    assertEquals(false, new Rational(1, 2).equals(new Rational(-1, 2)));
    assertEquals(false, new Rational(1, 2).equals(new Rational(1, 3)));
    assertEquals(false, new Rational(0, 1).equals(new Rational(1, 1)));
  }

  @Test
  void theRoundingHelpersGiveTheTableOfValues() {
    long[][] table = {
      // numerator, denominator, floor, ceil, round
      {5, 2, 2, 3, 3},
      {7, 3, 2, 3, 2},
      {1, 2, 0, 1, 1},
      {3, 1, 3, 3, 3},
      {-1, 2, -1, 0, 0},
      {-5, 2, -3, -2, -2},
      {-7, 3, -3, -2, -2},
      {-1, 3, -1, 0, 0},
      {0, 1, 0, 0, 0},
      {2, 3, 0, 1, 1},
      {-2, 3, -1, 0, -1},
    };

    for (long[] row : table) {
      var value = new Rational(row[0], row[1]);
      String text = row[0] + "/" + row[1];
      assertEquals(row[2], value.floor(), "floor of " + text);
      assertEquals(row[3], value.ceil(), "ceil of " + text);
      assertEquals(row[4], value.round(), "round of " + text);
    }
  }

  @Test
  void theRoundingHelpersDoNotOverflowNearTheEndsOfTheRange() {
    var top = new Rational(Long.MAX_VALUE, 1);
    var bottom = new Rational(Long.MIN_VALUE, 1);
    var nearTop = new Rational(Long.MAX_VALUE, 2);
    var nearBottom = new Rational(Long.MIN_VALUE + 1, 2);
    var tiny = new Rational(1, Long.MAX_VALUE);
    var negativeTiny = new Rational(-1, Long.MAX_VALUE);

    assertEquals(
        List.of(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE),
        List.of(top.floor(), top.ceil(), top.round()));
    assertEquals(
        List.of(Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE),
        List.of(bottom.floor(), bottom.ceil(), bottom.round()));
    assertEquals(
        List.of(Long.MAX_VALUE / 2, Long.MAX_VALUE / 2 + 1, Long.MAX_VALUE / 2 + 1),
        List.of(nearTop.floor(), nearTop.ceil(), nearTop.round()));
    assertEquals(
        List.of(Long.MIN_VALUE / 2, Long.MIN_VALUE / 2 + 1, Long.MIN_VALUE / 2 + 1),
        List.of(nearBottom.floor(), nearBottom.ceil(), nearBottom.round()));
    assertEquals(List.of(0L, 1L, 0L), List.of(tiny.floor(), tiny.ceil(), tiny.round()));
    assertEquals(
        List.of(-1L, 0L, 0L),
        List.of(negativeTiny.floor(), negativeTiny.ceil(), negativeTiny.round()));
  }

  @Test
  void roundSendsAHalfTowardPositiveInfinityForEitherSign() {
    assertEquals(3, new Rational(5, 2).round());
    assertEquals(-2, new Rational(-5, 2).round());
    assertEquals(0, new Rational(-1, 2).round());
    assertEquals(1, new Rational(1, 2).round());
    // A half past the first that a doubled numerator would not hold.
    assertEquals(Long.MAX_VALUE / 2 + 1, new Rational(Long.MAX_VALUE, 2).round());
  }

  @Test
  void aNumberMemberIsRequiredAndOfTypeNumber() {
    Member member = Member.number(AREA);

    assertEquals(new Member(AREA, Member.Type.NUMBER), member);
    assertEquals(Member.Type.NUMBER, member.type());
    assertEquals(Member.Presence.REQUIRED, member.presence());
    assertEquals(AREA, member.name());
    assertEquals(List.of(), member.choices());
    assertEquals(Member.Presence.OPTIONAL, Member.optional(member).presence());
    assertEquals(Member.Type.NUMBER, Member.optional(member).type());
    assertThrows(NullPointerException.class, () -> Member.number(null));
  }

  @Test
  void aPartMadeWithoutAPayloadTextHasNone() {
    Role ground = new Role(new RoleName("shapes:ground"), SpatialClass.EARTH, Scope.UNSCOPED);

    assertEquals(Optional.empty(), PART.payload());
    assertEquals(Optional.empty(), new Part(BODY, "a", STONE, Optional.empty()).payload());
    assertEquals(Optional.empty(), Part.earth(ground, "a", STONE, Firmness.YIELDING).payload());
    assertEquals(PART, new Part(BODY, "a", STONE, Optional.empty(), Optional.empty()));
  }

  @Test
  void aPartMadeWithAPayloadTextHasThatTextAndNoFirmness() {
    Part made = Part.withPayload(BODY, "sign", STONE, "{\"text\":\"a\"}");

    assertEquals(Optional.of("{\"text\":\"a\"}"), made.payload());
    assertEquals(Optional.empty(), made.firmness());
    assertEquals(BODY, made.role());
    assertEquals("sign", made.tag());
    assertEquals(STONE, made.content());
    assertNotEquals(PART, Part.withPayload(BODY, "a", STONE, "{}"));
    assertEquals(
        Part.withPayload(BODY, "a", STONE, "{}"), Part.withPayload(BODY, "a", STONE, "{}"));
  }

  @Test
  void aPartKeepsItsFourArgumentConstructorBesideTheCanonicalOne()
      throws ReflectiveOperationException {
    Constructor<Part> four =
        Part.class.getConstructor(Role.class, String.class, BlockState.class, Optional.class);
    Constructor<Part> five =
        Part.class.getConstructor(
            Role.class, String.class, BlockState.class, Optional.class, Optional.class);

    assertEquals(true, Modifier.isPublic(four.getModifiers()));
    assertEquals(PART, four.newInstance(BODY, "a", STONE, Optional.empty()));
    assertEquals(
        Part.withPayload(BODY, "a", STONE, "{}"),
        five.newInstance(BODY, "a", STONE, Optional.empty(), Optional.of("{}")));
  }

  @Test
  void aPartRefusesANullPayloadAndANullPayloadText() {
    assertThrows(
        NullPointerException.class, () -> new Part(BODY, "a", STONE, Optional.empty(), null));
    assertThrows(NullPointerException.class, () -> Part.withPayload(BODY, "a", STONE, null));
    assertThrows(NullPointerException.class, () -> Part.withPayload(null, "a", STONE, "{}"));
    assertThrows(NullPointerException.class, () -> Part.withPayload(BODY, null, STONE, "{}"));
    assertThrows(NullPointerException.class, () -> Part.withPayload(BODY, "a", null, "{}"));
  }

  @Test
  void aPartWithAPayloadTextOfAnEarthRoleIsRefusedForWantingAFirmness() {
    Role ground = new Role(new RoleName("shapes:ground"), SpatialClass.EARTH, Scope.UNSCOPED);

    assertThrows(IllegalArgumentException.class, () -> Part.withPayload(ground, "a", STONE, "{}"));
    assertEquals(
        Optional.of("{}"),
        new Part(ground, "a", STONE, Optional.of(Firmness.FIRM), Optional.of("{}")).payload());
  }

  @Test
  void theRecordsOfAVaryingProfileRefuseANullAndAKeyHoldsACopyOfItsSections() {
    Name rib = new Name("rib");
    assertThrows(NullPointerException.class, () -> new Section(0, 0, 0, null, Optional.empty()));
    assertThrows(NullPointerException.class, () -> new Section(0, 0, 0, PART, null));
    assertThrows(NullPointerException.class, () -> new Slot(BEAM, 0, 0, 1, null));
    assertThrows(NullPointerException.class, () -> new Key(null, List.of()));
    assertThrows(NullPointerException.class, () -> new Key(new Place.Station(0), null));
    assertThrows(
        NullPointerException.class,
        () -> new Key(new Place.Station(0), Arrays.asList((Section) null)));
    assertThrows(NullPointerException.class, () -> new Place.Fraction(null));
    assertThrows(NullPointerException.class, () -> new Brace.End(null));
    assertThrows(NullPointerException.class, () -> new Brace.Parts(null));
    assertThrows(
        NullPointerException.class,
        () -> new Brace(null, new Brace.End(rib), 0, 1, 0, new Brace.Parts(PART)));
    assertThrows(
        NullPointerException.class,
        () -> new Brace(new Brace.End(rib), new Brace.End(rib), 0, 1, 0, null));
    assertThrows(
        NullPointerException.class,
        () ->
            new Brace(
                new Brace.End(rib), new Brace.End(rib), 0, 1, 0, new Brace.Parts(PART), null));

    var sections = new ArrayList<Section>(List.of(new Section(0, 0, PART)));
    var key = new Key(new Place.Station(0), sections);
    sections.add(new Section(1, 0, PART));
    assertEquals(1, key.sections().size());
    assertThrows(
        UnsupportedOperationException.class, () -> key.sections().add(new Section(0, 0, PART)));
  }

  @Test
  void aPlaceRefusesAStationBelow0AndAFractionOutside0To1() {
    assertThrows(IllegalArgumentException.class, () -> new Place.Station(-1));
    assertThrows(IllegalArgumentException.class, () -> new Place.Fraction(new Rational(-1, 2)));
    assertThrows(IllegalArgumentException.class, () -> new Place.Fraction(new Rational(3, 2)));
    assertEquals(0, new Place.Station(0).index());
    assertEquals(new Rational(1, 1), new Place.Fraction(new Rational(1, 1)).fraction());
  }

  @Test
  void aBraceRefusesAnEveryBelow1AndAStartBelow0() {
    var end = new Brace.End(new Name("rib"));
    var parts = new Brace.Parts(PART);
    assertThrows(IllegalArgumentException.class, () -> new Brace(end, end, 0, 0, 0, parts));
    assertThrows(IllegalArgumentException.class, () -> new Brace(end, end, 0, 1, -1, parts));
    assertEquals(-3, new Brace(end, end, -3, 1, 0, parts).step());
    assertEquals(Optional.empty(), new Brace(end, end, -3, 1, 0, parts).joints());
  }

  @Test
  void aSweepRefusesBothAProfileAndKeysAndCopiesItsKeysAndBraces() {
    List<Anchor> path = List.of(new Anchor.At(ORIGIN), new Anchor.At(new Position(4, 0, 0)));
    List<Section> profile = List.of(new Section(0, 0, PART));
    List<Key> keys = List.of(new Key(new Place.Station(0), profile));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Form.Sweep(
                path, List.of(0L, 0L), Path.Laying.SEGMENTED, profile, List.of(), keys, List.of()));

    var braces = new ArrayList<Brace>();
    var sweep =
        new Form.Sweep(
            path, List.of(0L, 0L), Path.Laying.SEGMENTED, List.of(), List.of(), keys, braces);
    braces.add(
        new Brace(
            new Brace.End(new Name("rib")),
            new Brace.End(new Name("rib")),
            1,
            1,
            0,
            new Brace.Parts(PART)));
    assertTrue(sweep.braces().isEmpty());
    assertThrows(
        NullPointerException.class,
        () ->
            new Form.Sweep(
                path,
                List.of(0L, 0L),
                Path.Laying.SEGMENTED,
                List.of(),
                List.of(),
                Arrays.asList((Key) null),
                List.of()));
  }

  @Test
  void theConstructorsWithoutTheNewValuesGiveTheirDefaults() {
    Section one = new Section(2, 3, PART);
    assertEquals(3, one.toUp());
    assertEquals(Optional.empty(), one.name());

    Section run = Section.run(2, 1, 4, PART);
    assertEquals(List.of(2L, 1L, 4L), List.of(run.across(), run.up(), run.toUp()));
    assertEquals(Optional.empty(), run.name());
    assertEquals(Optional.empty(), new Slot(BEAM, 0, 0, 1).follows());

    Brace.End end = new Brace.End(new Name("rib"));
    assertEquals(List.of(0L, 0L), List.of(end.across(), end.up()));
    Brace.Parts parts = new Brace.Parts(PART);
    assertEquals(
        List.of(PART, PART, PART, PART),
        List.of(parts.flat(), parts.gentle(), parts.diagonal(), parts.steep()));

    List<Anchor> path = List.of(new Anchor.At(ORIGIN), new Anchor.At(new Position(4, 0, 0)));
    var sweep =
        new Form.Sweep(
            path,
            List.of(0L, 0L),
            Path.Laying.SEGMENTED,
            List.of(new Section(0, 0, PART)),
            List.of());
    assertTrue(sweep.keys().isEmpty());
    assertTrue(sweep.braces().isEmpty());
    assertTrue(new Form.Sweep(path, List.of(new Section(0, 0, PART))).keys().isEmpty());
  }

  /// Keeps a callback so the test can attempt mutation after construction.
  private static final class CallbackRetainingMap<K, V> extends LinkedHashMap<K, V> {
    private static final long serialVersionUID = 1L;
    private transient java.util.function.BiConsumer<? super K, ? super V> callback;

    @Override
    public void forEach(java.util.function.BiConsumer<? super K, ? super V> action) {
      callback = action;
      super.forEach(action);
    }

    void replay(K key, V value) {
      if (callback != null) {
        callback.accept(key, value);
      }
    }
  }
}
