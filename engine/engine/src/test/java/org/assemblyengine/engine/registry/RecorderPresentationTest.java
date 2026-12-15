package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// What the registry makes of the presentation a kind attaches to its members: it accepts facts
/// that describe a member the kind declares, and refuses any other with a message naming the
/// member.
class RecorderPresentationTest {
  private static final Name STYLE = new Name("style");
  private static final Member DEPTH = Member.optional(new Name("depth"), Member.Type.INTEGER);
  private static final Member FILE = Member.optional(new Name("file"), Member.Type.DATA_FILE);
  private static final Member MODE =
      Member.optional(Member.choice(new Name("mode"), "hold", "change"));
  private static final Member RISE = Member.optional(new Name("rise"), Member.Type.INTEGER);
  private static final Member ROWS = Member.records(new Name("rows"), RISE);

  private static ElementKind kind(MemberPresentation.Kind presentation, Member... members) {
    return new ElementKind(
            new Name("route"), List.of(members), List.of(), List.of(), _ -> List.of())
        .withPresentation(presentation);
  }

  private static MemberPresentation.Kind of(MemberPresentation.Declaration... declarations) {
    return new MemberPresentation.Kind(List.of(declarations), List.of());
  }

  private static Recorder.Refusal only(Recorder recorder) {
    assertEquals(1, recorder.refused().size());
    return recorder.refused().first();
  }

  @Test
  void factsOfDeclaredMembersAndFieldsAreAcceptedAndKept() {
    var recorder = new Recorder("shapes");
    var facts =
        MemberPresentation.builder()
            .label("Depth")
            .unit("blocks")
            .group(STYLE)
            .defaultValue(4L)
            .minimum(0L)
            .maximum(9L)
            .build();
    var rows =
        ROWS.withPresentation(MemberPresentation.builder().singular("Row").build())
            .withFields(
                RISE.withPresentation(MemberPresentation.builder().defaultValue(1L).build()));
    var presentation =
        new MemberPresentation.Kind(
            List.of(DEPTH.withPresentation(facts), rows),
            List.of(new MemberPresentation.Group(STYLE, "Style")));

    recorder.elementKind(kind(presentation, DEPTH, ROWS));
    recorder.close();

    assertEquals(Set.of(), recorder.refused());
    assertEquals(presentation, recorder.accepted().get("route").presentation());
  }

  @Test
  void aPresentationOfAMemberTheKindDoesNotDeclareIsRefusedByName() {
    var recorder = new Recorder("shapes");
    var stray = MODE.withPresentation(MemberPresentation.builder().label("Mode").build());

    recorder.elementKind(kind(of(stray), DEPTH));
    recorder.close();

    Recorder.Refusal refusal = only(recorder);
    assertEquals(Cause.INVALID_MEMBER_PRESENTATION, refusal.cause());
    assertEquals("route.mode", refusal.kind());
  }

  @Test
  void aPresentationOfAFieldTheMemberDoesNotDeclareIsRefusedByName() {
    var recorder = new Recorder("shapes");
    var stray = Member.optional(new Name("fall"), Member.Type.INTEGER);
    var rows =
        ROWS.withPresentation(MemberPresentation.builder().label("Rows").build())
            .withFields(stray.withPresentation(MemberPresentation.builder().label("Fall").build()));

    recorder.elementKind(kind(of(rows), ROWS));
    recorder.close();

    assertEquals("route.rows.fall", only(recorder).kind());
  }

  @Test
  void aDefaultIsRefusedForAnyTypeButAnOptionalIntegerNumberOrChoice() {
    var recorder = new Recorder("shapes");
    var onFile = FILE.withPresentation(MemberPresentation.builder().defaultValue("a").build());
    var required = Member.required(new Name("size"), Member.Type.INTEGER);
    var onRequired =
        required.withPresentation(MemberPresentation.builder().defaultValue(1L).build());

    recorder.elementKind(kind(of(onFile), FILE));
    recorder.partKind(
        new PartKind(new Name("pier"), List.of(required), _ -> java.util.Map.of())
            .withPresentation(of(onRequired)));
    recorder.close();

    assertEquals(
        Set.of(
            new Recorder.Refusal(Cause.INVALID_MEMBER_DEFAULT, "route.file"),
            new Recorder.Refusal(Cause.INVALID_MEMBER_DEFAULT, "pier.size")),
        recorder.refused());
  }

  @Test
  void aDefaultOfAnotherTypeOrAWordTheChoiceLacksIsRefused() {
    var recorder = new Recorder("shapes");
    var wrongType =
        DEPTH.withPresentation(MemberPresentation.builder().defaultValue("hold").build());
    var wrongNumber =
        DEPTH.withPresentation(
            MemberPresentation.builder().defaultValue(new Rational(1, 2)).build());
    var wrongWord =
        MODE.withPresentation(MemberPresentation.builder().defaultValue("other").build());

    recorder.elementKind(kind(of(wrongType), DEPTH));
    recorder.elementKind(
        new ElementKind(new Name("number"), List.of(DEPTH), List.of(), List.of(), _ -> List.of())
            .withPresentation(of(wrongNumber)));
    recorder.elementKind(
        new ElementKind(new Name("word"), List.of(MODE), List.of(), List.of(), _ -> List.of())
            .withPresentation(of(wrongWord)));
    recorder.close();

    assertEquals(
        List.of("number.depth", "route.depth", "word.mode"),
        recorder.refused().stream().map(Recorder.Refusal::kind).toList());
  }

  @Test
  void aGroupThatIsNotDeclaredALimitOfAnotherTypeOrInvertedLimitsAreRefused() {
    var recorder = new Recorder("shapes");
    var noGroup = DEPTH.withPresentation(MemberPresentation.builder().group(STYLE).build());
    var inverted =
        DEPTH.withPresentation(MemberPresentation.builder().minimum(5L).maximum(2L).build());
    var wrongLimit =
        DEPTH.withPresentation(MemberPresentation.builder().maximum(new Rational(1, 2)).build());
    var unit = MODE.withPresentation(MemberPresentation.builder().unit("blocks").build());

    int nextKind = 0;
    for (var declaration : List.of(noGroup, inverted, wrongLimit)) {
      recorder.partKind(
          new PartKind(new Name("p" + nextKind++), List.of(DEPTH), _ -> Map.of())
              .withPresentation(of(declaration)));
    }
    recorder.partKind(
        new PartKind(new Name("unit"), List.of(MODE), _ -> java.util.Map.of())
            .withPresentation(of(unit)));
    recorder.close();

    assertEquals(4, recorder.refused().size());
    for (var refusal : recorder.refused()) {
      assertEquals(Cause.INVALID_MEMBER_PRESENTATION, refusal.cause());
    }
  }

  @Test
  void aPresentedChoiceWordTheMemberLacksOrPresentsTwiceIsRefused() {
    var recorder = new Recorder("shapes");
    var unknown =
        MODE.withPresentation(MemberPresentation.builder().choice("other", "Other", "x").build());
    var twice =
        MODE.withPresentation(
            MemberPresentation.builder()
                .choice("hold", "Hold", "a")
                .choice("hold", "Hold", "b")
                .build());

    recorder.elementKind(kind(of(unknown), MODE));
    recorder.elementKind(
        new ElementKind(new Name("twice"), List.of(MODE), List.of(), List.of(), _ -> List.of())
            .withPresentation(of(twice)));
    recorder.close();

    assertEquals(
        List.of("route.mode", "twice.mode"),
        recorder.refused().stream().map(Recorder.Refusal::kind).toList());
  }

  @Test
  void aKindWithBrokenMembersGetsItsOwnRefusalBeforeAnyPresentationOne() {
    var recorder = new Recorder("shapes");
    var stray = MODE.withPresentation(MemberPresentation.builder().label("Mode").build());

    recorder.elementKind(kind(of(stray), Member.choice(new Name("mode")), DEPTH));
    recorder.close();

    assertEquals(Cause.EMPTY_CHOICE, only(recorder).cause());
    assertEquals("route", only(recorder).kind());
  }

  @Test
  void textThatBeginsOrEndsWithASpaceSeparatorIsRefused() {
    var recorder = new Recorder("shapes");
    List<String> texts =
        List.of(" Height", "Height ", "\u00A0Height", "Height\u00A0", "\u00A0", "\u3000Height");

    for (int index = 0; index < texts.size(); index++) {
      recorder.elementKind(
          new ElementKind(
                  new Name("text" + index), List.of(DEPTH), List.of(), List.of(), _ -> List.of())
              .withPresentation(
                  of(
                      DEPTH.withPresentation(
                          MemberPresentation.builder().label(texts.get(index)).build()))));
    }
    recorder.close();

    assertEquals(
        texts.size(),
        recorder.refused().stream()
            .filter(refusal -> refusal.cause() == Cause.INVALID_MEMBER_PRESENTATION)
            .count());
  }

  @Test
  void equalBoundsAreAccepted() {
    var recorder = new Recorder("shapes");
    var equal =
        DEPTH.withPresentation(MemberPresentation.builder().minimum(5L).maximum(5L).build());

    recorder.elementKind(kind(of(equal), DEPTH));
    recorder.close();

    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void aLabelOfEightyCodePointsIsAcceptedWithAnAstralCharacter() {
    var recorder = new Recorder("shapes");
    String label = "a".repeat(79) + "\uD83D\uDE00";
    var accepted = DEPTH.withPresentation(MemberPresentation.builder().label(label).build());
    var tooLong = DEPTH.withPresentation(MemberPresentation.builder().label(label + "a").build());

    recorder.elementKind(kind(of(accepted), DEPTH));
    recorder.elementKind(
        new ElementKind(new Name("long"), List.of(DEPTH), List.of(), List.of(), _ -> List.of())
            .withPresentation(of(tooLong)));
    recorder.close();

    assertEquals(
        List.of("long.depth"), recorder.refused().stream().map(Recorder.Refusal::kind).toList());
  }

  @Test
  void invertedNumberBoundsWhoseProductsOverflowAreRefused() {
    var recorder = new Recorder("shapes");
    var grade = Member.optional(new Name("grade"), Member.Type.NUMBER);
    var inverted =
        grade.withPresentation(
            MemberPresentation.builder()
                .minimum(new Rational(4611686018427387904L, 1))
                .maximum(new Rational(4611686018427387905L, 3))
                .build());

    recorder.elementKind(kind(of(inverted), grade));
    recorder.close();

    assertEquals(Cause.INVALID_MEMBER_PRESENTATION, only(recorder).cause());
    assertEquals("route.grade", only(recorder).kind());
  }

  @Test
  void equalNumberBoundsAreAccepted() {
    var recorder = new Recorder("shapes");
    var grade = Member.optional(new Name("grade"), Member.Type.NUMBER);
    var third = new Rational(1, 3);
    var equal =
        grade.withPresentation(MemberPresentation.builder().minimum(third).maximum(third).build());

    recorder.elementKind(kind(of(equal), grade));
    recorder.close();

    assertEquals(Set.of(), recorder.refused());
    assertEquals(Set.of("route"), recorder.accepted().keySet());
  }

  @Test
  void anInvalidDefaultPrecedesAnInvalidConditionOnTheSameDeclaration() {
    var recorder = new Recorder("shapes");
    var facts =
        MemberPresentation.builder()
            .defaultValue("hold")
            .appliesWhen(new Name("missing"), "hold")
            .build();

    recorder.elementKind(kind(of(DEPTH.withPresentation(facts)), DEPTH));
    recorder.close();

    assertEquals(new Recorder.Refusal(Cause.INVALID_MEMBER_DEFAULT, "route.depth"), only(recorder));
  }

  @Test
  void aPartFootprintCanUseAClosureConditionOnAnUnmarkedChoice() {
    var recorder = new Recorder("shapes");
    var points = Member.required(new Name("points"), Member.Type.POSITIONS);
    var facts = MemberPresentation.builder().closedWhen(MODE.name(), "hold").footprint().build();
    var part = new PartKind(new Name("part"), List.of(points, MODE), _ -> Map.of());
    var presentation = of(points.withPresentation(facts));

    recorder.partKind(part.withPresentation(presentation));
    recorder.close();

    assertEquals(Set.of(), recorder.refused());
    assertEquals(Set.of("part"), recorder.accepted().keySet());
    assertEquals(presentation, recorder.accepted().get("part").presentation());
  }

  @Test
  void coordinatesAreNumericAtEitherDepth() {
    var recorder = new Recorder("shapes");
    var coordinate =
        MemberPresentation.builder().coordinate(MemberPresentation.Coordinate.Y).build();
    var slope = Member.optional(Member.number(new Name("slope")));
    var rows = Member.records(new Name("rows"), slope);
    var presentedRows =
        rows.withPresentation(MemberPresentation.builder().build())
            .withFields(slope.withPresentation(coordinate));

    recorder.elementKind(kind(of(DEPTH.withPresentation(coordinate), presentedRows), DEPTH, rows));
    recorder.partKind(
        new PartKind(new Name("part"), List.of(MODE), _ -> Map.of())
            .withPresentation(of(MODE.withPresentation(coordinate))));
    recorder.close();

    assertEquals(Cause.INVALID_MEMBER_PRESENTATION, only(recorder).cause());
    assertEquals("part.mode", only(recorder).kind());
    assertEquals(Set.of("route"), recorder.accepted().keySet());
  }

  @Test
  void settingInheritanceResolvesAfterRegisterAndRefusesWrongType() {
    var inherits = MemberPresentation.builder().inherits(DEPTH.name()).build();
    var accepted = new Recorder("shapes");
    accepted.elementKind(kind(of(RISE.withPresentation(inherits)), RISE));
    accepted.settings(new SettingsDeclaration(STYLE, List.of(DEPTH)));

    accepted.close();

    assertEquals(Set.of(), accepted.refused());
    assertEquals(Set.of("route"), accepted.accepted().keySet());

    var wrongType = new Recorder("shapes");
    wrongType.elementKind(kind(of(RISE.withPresentation(inherits)), RISE));
    wrongType.settings(new SettingsDeclaration(STYLE, List.of(Member.number(DEPTH.name()))));
    wrongType.close();

    assertEquals(Cause.INVALID_MEMBER_PRESENTATION, only(wrongType).cause());
    assertEquals("route.rise", only(wrongType).kind());
    assertEquals(Set.of(), wrongType.accepted().keySet());
  }

  @Test
  void anInvalidInheritancePrecedesALaterInvalidChoiceDefault() {
    var recorder = new Recorder("shapes");
    var depth =
        DEPTH.withPresentation(MemberPresentation.builder().inherits(new Name("missing")).build());
    var mode = MODE.withPresentation(MemberPresentation.builder().defaultValue("other").build());

    recorder.elementKind(kind(of(depth, mode), MODE, DEPTH));
    recorder.settings(new SettingsDeclaration(STYLE, List.of(RISE)));
    recorder.close();

    assertEquals(
        new Recorder.Refusal(Code.MEMBER_SHAPE, Cause.INVALID_MEMBER_PRESENTATION, "route.depth"),
        only(recorder));
    assertEquals(Set.of(), recorder.accepted().keySet());
  }

  @Test
  void aValidInheritanceLeavesTheNextInvalidDefaultAsTheFirstRefusal() {
    var recorder = new Recorder("shapes");
    var depth = DEPTH.withPresentation(MemberPresentation.builder().inherits(RISE.name()).build());
    var mode = MODE.withPresentation(MemberPresentation.builder().defaultValue("other").build());

    recorder.elementKind(kind(of(depth, mode), DEPTH, MODE));
    recorder.settings(new SettingsDeclaration(STYLE, List.of(RISE)));
    recorder.close();

    assertEquals(new Recorder.Refusal(Cause.INVALID_MEMBER_DEFAULT, "route.mode"), only(recorder));
    assertEquals(Set.of(), recorder.accepted().keySet());
  }

  @Test
  void anInvalidFieldInheritancePrecedesTheNextMembersInvalidDefault() {
    var recorder = new Recorder("shapes");
    var rise = RISE.withPresentation(MemberPresentation.builder().inherits(DEPTH.name()).build());
    var rows = ROWS.withPresentation(MemberPresentation.builder().build()).withFields(rise);
    var mode = MODE.withPresentation(MemberPresentation.builder().defaultValue("other").build());
    var part = new PartKind(new Name("pier"), List.of(MODE, ROWS), _ -> Map.of());

    recorder.partKind(part.withPresentation(of(rows, mode)));
    recorder.close();

    assertEquals(
        new Recorder.Refusal(Cause.INVALID_MEMBER_PRESENTATION, "pier.rows.rise"), only(recorder));
    assertEquals(Set.of(), recorder.accepted().keySet());
  }

  @Test
  void inheritanceCannotUseARefusedSettingsGroup() {
    var recorder = new Recorder("shapes");
    var depth = DEPTH.withPresentation(MemberPresentation.builder().inherits(RISE.name()).build());
    var coordinate =
        MemberPresentation.builder().coordinate(MemberPresentation.Coordinate.Y).build();
    var group = new SettingsDeclaration(STYLE, List.of(RISE));

    recorder.settings(group.withPresentation(of(RISE.withPresentation(coordinate))));
    recorder.elementKind(kind(of(depth), DEPTH));
    recorder.settings(new SettingsDeclaration(new Name("replacement"), List.of(RISE)));
    recorder.close();

    assertEquals(
        Set.of(
            new Recorder.Refusal(Cause.INVALID_MEMBER_PRESENTATION, "route.depth"),
            Recorder.Refusal.ofGroup(Cause.INVALID_MEMBER_PRESENTATION, "style.rise"),
            Recorder.Refusal.ofGroup(Cause.DUPLICATE_GROUP, "replacement")),
        recorder.refused());
    assertEquals(Set.of(), recorder.accepted().keySet());
  }

  @Test
  void siteSettingsDoNotAcceptCoordinateFacts() {
    var coordinate =
        MemberPresentation.builder().coordinate(MemberPresentation.Coordinate.Y).build();
    var recorder = new Recorder("shapes");

    recorder.settings(
        new SettingsDeclaration(STYLE, List.of(DEPTH))
            .withPresentation(of(DEPTH.withPresentation(coordinate))));

    assertEquals(Cause.INVALID_MEMBER_PRESENTATION, only(recorder).cause());
    assertEquals("style.depth", only(recorder).kind());
  }

  @ParameterizedTest
  @EnumSource(names = {"BOX", "POSITIONS"})
  void siteSettingsDoNotAcceptFootprintFacts(Member.Type type) {
    var setting = Member.required(new Name("area"), type);
    var footprint = MemberPresentation.builder().footprint().build();
    var recorder = new Recorder("shapes");

    recorder.settings(
        new SettingsDeclaration(STYLE, List.of(setting))
            .withPresentation(of(setting.withPresentation(footprint))));

    assertEquals(
        new Recorder.Refusal(Cause.INVALID_MEMBER_PRESENTATION, "style.area"), only(recorder));
  }

  @Test
  void siteSettingsDoNotAcceptConditionFacts() {
    var conditional = MemberPresentation.builder().appliesWhen(MODE.name(), "hold").build();
    var recorder = new Recorder("shapes");
    recorder.settings(
        new SettingsDeclaration(new Name("conditional"), List.of(DEPTH, MODE))
            .withPresentation(of(DEPTH.withPresentation(conditional))));

    assertEquals(
        new Recorder.Refusal(Cause.INVALID_MEMBER_PRESENTATION, "conditional.depth"),
        only(recorder));
  }
}
