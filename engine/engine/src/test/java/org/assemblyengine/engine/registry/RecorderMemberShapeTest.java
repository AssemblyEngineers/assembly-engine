package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// What the registry makes of optional members and choices: it accepts them, reads through an
/// optional element member included, and refuses a choice or a feature whose shape no design or
/// lowerer could use, with the one cause of the first rule broken.
class RecorderMemberShapeTest {
  private static final Name ROUTE = new Name("route");
  private static final Name MODE = new Name("mode");
  private static final Name PARTNER = new Name("partner");

  private static Recorder.Refusal refusal(Cause cause, String kind) {
    return new Recorder.Refusal(cause, kind);
  }

  private static ElementKind kind(String name, List<Member> members, List<Member> features) {
    return new ElementKind(new Name(name), members, features, List.of(), _ -> List.of());
  }

  @Test
  void optionalMembersAndChoicesAreAccepted() {
    var recorder = new Recorder("shapes");
    var members =
        List.of(
            Member.optional(MODE, Member.Type.DATA_FILE),
            Member.choice(new Name("surface"), "asphalt", "gravel"),
            Member.optional(Member.choice(new Name("grade"), "flat", "steep")));

    recorder.elementKind(kind("route", members, List.of()));
    recorder.partKind(new PartKind(new Name("fitting"), members, _ -> Map.of()));

    assertEquals(List.of("fitting", "route"), List.copyOf(recorder.accepted().keySet()));
    assertEquals(members, recorder.accepted().get("route").members());
    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void aReadThroughAnOptionalElementMemberIsAcceptedAndOneThroughAChoiceIsNot() {
    var recorder = new Recorder("shapes");
    var optional = Member.optional(PARTNER, Member.Type.ELEMENT);
    var read = new Read.OfFeature(PARTNER, new Name("level"));
    var choice = Member.choice(MODE, "a");

    recorder.elementKind(
        new ElementKind(ROUTE, List.of(optional), List.of(), List.of(read), _ -> List.of()));
    recorder.elementKind(
        new ElementKind(
            new Name("other"),
            List.of(choice),
            List.of(),
            List.of(new Read.OfFeature(MODE, new Name("level"))),
            _ -> List.of()));

    assertEquals(List.of("route"), List.copyOf(recorder.accepted().keySet()));
    assertEquals(Set.of(refusal(Cause.NOT_ELEMENT_MEMBER, "other")), recorder.refused());
  }

  @Test
  void aFeatureThatIsAChoiceOrIsOptionalIsRefusedForItsOwnCause() {
    var recorder = new Recorder("shapes");
    var choice = Member.choice(MODE, "a");
    var optional = Member.optional(MODE, Member.Type.INTEGER);

    recorder.elementKind(kind("choice_feature", List.of(), List.of(choice)));
    recorder.elementKind(kind("optional_feature", List.of(), List.of(optional)));
    // A feature that is both is refused for the first cause listed.
    recorder.elementKind(kind("both", List.of(), List.of(Member.optional(choice))));
    recorder.elementKind(kind("fine", List.of(), List.of(new Member(MODE, Member.Type.INTEGER))));

    assertEquals(
        Set.of(
            refusal(Cause.CHOICE_FEATURE, "both"),
            refusal(Cause.CHOICE_FEATURE, "choice_feature"),
            refusal(Cause.OPTIONAL_FEATURE, "optional_feature")),
        recorder.refused());
    assertEquals(List.of("fine"), List.copyOf(recorder.accepted().keySet()));
  }

  @Test
  void aChoiceWithNoValueARepeatedValueOrAValueThatIsNoNameIsRefused() {
    var recorder = new Recorder("shapes");

    recorder.elementKind(kind("none", List.of(Member.choice(MODE)), List.of()));
    recorder.elementKind(kind("twice", List.of(Member.choice(MODE, "a", "b", "a")), List.of()));
    recorder.elementKind(kind("capital", List.of(Member.choice(MODE, "Surface")), List.of()));
    recorder.elementKind(kind("inner_capital", List.of(Member.choice(MODE, "aB")), List.of()));
    recorder.elementKind(kind("digit", List.of(Member.choice(MODE, "1st")), List.of()));
    recorder.elementKind(kind("empty_text", List.of(Member.choice(MODE, "")), List.of()));
    recorder.elementKind(kind("names", List.of(Member.choice(MODE, "a_1", "b2")), List.of()));

    assertEquals(
        Set.of(
            refusal(Cause.EMPTY_CHOICE, "none"),
            refusal(Cause.DUPLICATE_CHOICE, "twice"),
            refusal(Cause.MALFORMED_CHOICE, "capital"),
            refusal(Cause.MALFORMED_CHOICE, "inner_capital"),
            refusal(Cause.MALFORMED_CHOICE, "digit"),
            refusal(Cause.MALFORMED_CHOICE, "empty_text")),
        recorder.refused());
    assertEquals(List.of("names"), List.copyOf(recorder.accepted().keySet()));
  }

  @Test
  void aChoiceOfAnOptionalMemberIsHeldToTheSameRules() {
    var recorder = new Recorder("shapes");

    recorder.elementKind(kind("opt", List.of(Member.optional(Member.choice(MODE))), List.of()));

    assertEquals(Set.of(refusal(Cause.EMPTY_CHOICE, "opt")), recorder.refused());
  }

  @Test
  void aKindGetsTheFirstRuleItBreaksInTheOrderOfTheCauses() {
    var recorder = new Recorder("shapes");
    var empty = Member.choice(new Name("empty"));
    var twice = Member.choice(new Name("twice"), "a", "a");
    var malformed = Member.choice(new Name("malformed"), "A");

    recorder.elementKind(kind("a", List.of(malformed, twice, empty), List.of()));
    recorder.elementKind(kind("b", List.of(malformed, twice), List.of()));
    // A feature rule comes before a rule about a member.
    recorder.elementKind(kind("c", List.of(empty), List.of(Member.choice(MODE, "a"))));
    // A rule of the component contract comes before all of these.
    recorder.elementKind(kind("d", List.of(empty, empty), List.of()));
    // So are the rules about reads: a read through a choice, and a read made twice.
    var throughChoice = new Read.OfFeature(MODE, new Name("level"));
    recorder.elementKind(
        new ElementKind(
            new Name("e"),
            List.of(Member.choice(MODE)),
            List.of(),
            List.of(throughChoice),
            _ -> List.of()));
    var levelOfPartner = new Read.OfFeature(PARTNER, new Name("level"));
    recorder.elementKind(
        new ElementKind(
            new Name("f"),
            List.of(new Member(PARTNER, Member.Type.ELEMENT), empty),
            List.of(),
            List.of(levelOfPartner, levelOfPartner),
            _ -> List.of()));
    // A feature that is optional is refused before a choice with no value.
    recorder.elementKind(
        kind("g", List.of(empty), List.of(Member.optional(MODE, Member.Type.INTEGER))));

    assertEquals(
        Set.of(
            refusal(Cause.EMPTY_CHOICE, "a"),
            refusal(Cause.DUPLICATE_CHOICE, "b"),
            refusal(Cause.CHOICE_FEATURE, "c"),
            refusal(Cause.DUPLICATE_MEMBER, "d"),
            refusal(Cause.NOT_ELEMENT_MEMBER, "e"),
            refusal(Cause.DUPLICATE_READ, "f"),
            refusal(Cause.OPTIONAL_FEATURE, "g")),
        recorder.refused());
  }

  private static Member rows(Member... fields) {
    return Member.records(new Name("rows"), fields);
  }

  private static Member field(String name, Member.Type type) {
    return new Member(new Name(name), type);
  }

  @Test
  void aRecordsMemberWhoseFieldsAreOfTheSixFieldTypesAndMayBeOptionalIsAccepted() {
    var recorder = new Recorder("shapes");
    var members =
        List.of(
            rows(
                field("area", Member.Type.BOX),
                field("from", Member.Type.INTEGER),
                Member.number(new Name("step")),
                field("owner", Member.Type.RESOURCE_ID),
                Member.choice(new Name("mode"), "tunnel", "surface"),
                field("face", Member.Type.ELEMENT),
                Member.optional(Member.number(new Name("slope"))),
                Member.optional(new Name("edge"), Member.Type.ELEMENT),
                Member.optional(Member.choice(new Name("shape"), "contour", "axis"))),
            Member.optional(Member.records(new Name("more"), field("to", Member.Type.INTEGER))));

    recorder.elementKind(kind("route", members, List.of()));
    recorder.partKind(new PartKind(new Name("fitting"), members, _ -> Map.of()));

    assertEquals(Set.of(), recorder.refused());
    assertEquals(List.of("fitting", "route"), List.copyOf(recorder.accepted().keySet()));
    assertEquals(members, recorder.accepted().get("route").members());
  }

  @Test
  void aRecordsMemberWithNoFieldAFieldOfAnotherTypeOrTwoFieldsAlikeIsRefused() {
    var recorder = new Recorder("shapes");

    recorder.elementKind(kind("none", List.of(rows()), List.of()));
    recorder.elementKind(
        kind("data_file", List.of(rows(field("f", Member.Type.DATA_FILE))), List.of()));
    recorder.elementKind(
        kind("positions", List.of(rows(field("f", Member.Type.POSITIONS))), List.of()));
    recorder.elementKind(
        kind("elements", List.of(rows(field("f", Member.Type.ELEMENTS))), List.of()));
    recorder.elementKind(
        kind("records", List.of(rows(rows(field("g", Member.Type.INTEGER)))), List.of()));
    recorder.elementKind(
        kind(
            "twice",
            List.of(rows(field("from", Member.Type.INTEGER), field("from", Member.Type.BOX))),
            List.of()));
    recorder.elementKind(
        kind(
            "optional",
            List.of(rows(Member.optional(new Name("from"), Member.Type.INTEGER))),
            List.of()));
    recorder.elementKind(
        kind("fine", List.of(rows(field("from", Member.Type.INTEGER))), List.of()));

    assertEquals(
        Set.of(
            refusal(Cause.EMPTY_RECORD, "none"),
            refusal(Cause.FIELD_TYPE, "data_file"),
            refusal(Cause.FIELD_TYPE, "positions"),
            refusal(Cause.FIELD_TYPE, "elements"),
            refusal(Cause.FIELD_TYPE, "records"),
            refusal(Cause.DUPLICATE_FIELD, "twice")),
        recorder.refused());
    assertEquals(List.of("fine", "optional"), List.copyOf(recorder.accepted().keySet()));
  }

  @Test
  void aFieldThatIsAChoiceIsHeldToTheRulesAboutChoices() {
    var recorder = new Recorder("shapes");

    recorder.elementKind(kind("none", List.of(rows(Member.choice(MODE))), List.of()));
    recorder.elementKind(kind("twice", List.of(rows(Member.choice(MODE, "a", "a"))), List.of()));
    recorder.elementKind(kind("capital", List.of(rows(Member.choice(MODE, "A"))), List.of()));
    recorder.elementKind(kind("fine", List.of(rows(Member.choice(MODE, "a", "b"))), List.of()));

    assertEquals(
        Set.of(
            refusal(Cause.EMPTY_CHOICE, "none"),
            refusal(Cause.DUPLICATE_CHOICE, "twice"),
            refusal(Cause.MALFORMED_CHOICE, "capital")),
        recorder.refused());
    assertEquals(List.of("fine"), List.copyOf(recorder.accepted().keySet()));
  }

  @Test
  void aFeatureOfTypeRecordsIsRefusedBeforeAnOptionalFeatureAndAfterAChoiceFeature() {
    var recorder = new Recorder("shapes");
    var records = Member.records(MODE, field("from", Member.Type.INTEGER));

    recorder.elementKind(kind("records", List.of(), List.of(records)));
    recorder.elementKind(kind("optional_records", List.of(), List.of(Member.optional(records))));
    recorder.elementKind(
        kind("both", List.of(), List.of(Member.choice(new Name("pick"), "a"), records)));
    recorder.elementKind(
        kind(
            "optional_before",
            List.of(),
            List.of(Member.optional(new Name("size"), Member.Type.INTEGER), records)));

    assertEquals(
        Set.of(
            refusal(Cause.RECORDS_FEATURE, "records"),
            refusal(Cause.RECORDS_FEATURE, "optional_records"),
            refusal(Cause.CHOICE_FEATURE, "both"),
            refusal(Cause.RECORDS_FEATURE, "optional_before")),
        recorder.refused());
  }

  @Test
  void theRulesAboutRecordsComeAfterTheRulesAboutChoicesInTheOrderOfTheirCauses() {
    var recorder = new Recorder("shapes");
    var noFields = Member.records(new Name("empty"));
    var wrongType = Member.records(new Name("wrong"), field("f", Member.Type.DATA_FILE));
    var optionalField =
        Member.records(new Name("opt"), Member.optional(new Name("f"), Member.Type.INTEGER));
    var twice =
        Member.records(
            new Name("twice"), field("f", Member.Type.INTEGER), field("f", Member.Type.INTEGER));

    // A choice with no value comes before a records member with no field.
    recorder.elementKind(kind("a", List.of(noFields, Member.choice(MODE)), List.of()));
    // A field that is not of an allowed type comes before a repeated one.
    recorder.elementKind(kind("b", List.of(twice, optionalField, wrongType), List.of()));
    recorder.elementKind(kind("c", List.of(twice, optionalField), List.of()));
    // Each rule is read over every records member, not the first alone.
    recorder.elementKind(kind("d", List.of(twice, noFields), List.of()));
    // A member with no field comes before a field of a type no record holds, in any member.
    recorder.elementKind(kind("g", List.of(noFields, wrongType), List.of()));
    // A choice value that is no name comes before a records member with no field.
    recorder.elementKind(kind("h", List.of(Member.choice(MODE, "Surface"), noFields), List.of()));
    // The rules of the component contract come first, and so do those about a feature.
    recorder.elementKind(kind("e", List.of(noFields, noFields), List.of()));
    recorder.elementKind(
        kind("f", List.of(noFields), List.of(Member.optional(MODE, Member.Type.INTEGER))));

    assertEquals(
        Set.of(
            refusal(Cause.EMPTY_CHOICE, "a"),
            refusal(Cause.FIELD_TYPE, "b"),
            refusal(Cause.DUPLICATE_FIELD, "c"),
            refusal(Cause.EMPTY_RECORD, "d"),
            refusal(Cause.EMPTY_RECORD, "g"),
            refusal(Cause.MALFORMED_CHOICE, "h"),
            refusal(Cause.DUPLICATE_MEMBER, "e"),
            refusal(Cause.OPTIONAL_FEATURE, "f")),
        recorder.refused());
  }

  @Test
  void aReadThroughARecordsMemberIsRefusedAsOneThroughAMemberThatIsNoElement() {
    var recorder = new Recorder("shapes");
    var read = new Read.OfFeature(new Name("rows"), new Name("level"));

    recorder.elementKind(
        new ElementKind(
            ROUTE,
            List.of(rows(field("from", Member.Type.INTEGER))),
            List.of(),
            List.of(read),
            _ -> List.of()));

    assertEquals(Set.of(refusal(Cause.NOT_ELEMENT_MEMBER, "route")), recorder.refused());
  }

  @Test
  void aPartKindIsHeldToTheRulesAboutRecords() {
    var recorder = new Recorder("shapes");

    recorder.partKind(new PartKind(new Name("fitting"), List.of(rows()), _ -> Map.of()));

    assertEquals(Set.of(refusal(Cause.EMPTY_RECORD, "fitting")), recorder.refused());
  }

  @Test
  void aPartKindIsHeldToTheRulesAboutChoices() {
    var recorder = new Recorder("shapes");

    recorder.partKind(
        new PartKind(new Name("fitting"), List.of(Member.choice(MODE)), _ -> Map.of()));

    assertEquals(Set.of(refusal(Cause.EMPTY_CHOICE, "fitting")), recorder.refused());
  }

  @Test
  void aRefusalOfTheShapeOfAMemberIsAFindingOfItsOwnCode() {
    assertEquals(Code.REGISTRATION, refusal(Cause.DUPLICATE_MEMBER, "a").code());
    assertEquals(Code.REGISTRATION, refusal(Cause.NOT_ELEMENT_MEMBER, "a").code());
    for (Cause cause : Code.MEMBER_SHAPE.causes()) {
      assertEquals(Code.MEMBER_SHAPE, refusal(cause, "a").code(), cause.text());
    }
  }

  @Test
  void refusalsAreOrderedByCodeBeforeCause() {
    var recorder = new Recorder("shapes");

    // `empty_choice` sorts before `not_element_member` as text, and `AE8008` before `AE8014` as a
    // code, which decides.
    recorder.elementKind(kind("a", List.of(Member.choice(MODE)), List.of()));
    recorder.elementKind(
        new ElementKind(
            new Name("b"),
            List.of(Member.choice(MODE, "x")),
            List.of(),
            List.of(new Read.OfFeature(MODE, new Name("level"))),
            _ -> List.of()));

    assertEquals(
        List.of(refusal(Cause.NOT_ELEMENT_MEMBER, "b"), refusal(Cause.EMPTY_CHOICE, "a")),
        List.copyOf(recorder.refused()));
  }
}
