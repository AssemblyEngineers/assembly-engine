package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// What the registry makes of a feature of type `NUMBER`: it refuses the kind whichever place the
/// feature has among the others, with a finding of its own code, and only after every rule about
/// the shape of a member or a feature.
class RecorderNumberFeatureTest {
  private static final Member NUMBER = new Member(new Name("share"), Member.Type.NUMBER);
  private static final Member INTEGER = new Member(new Name("size"), Member.Type.INTEGER);

  private static ElementKind kind(List<Member> members, List<Member> features) {
    return new ElementKind(new Name("route"), members, features, List.of(), _ -> List.of());
  }

  private static Set<Recorder.Refusal> refusalsOf(List<Member> members, List<Member> features) {
    var recorder = new Recorder("shapes");
    recorder.elementKind(kind(members, features));
    return recorder.refused();
  }

  @Test
  void aNumberFeatureIsRefusedWhateverPlaceItHasAmongTheFeatures() {
    Set<Recorder.Refusal> expected = Set.of(new Recorder.Refusal(Cause.NUMBER_FEATURE, "route"));

    assertEquals(expected, refusalsOf(List.of(), List.of(NUMBER)));
    assertEquals(expected, refusalsOf(List.of(), List.of(INTEGER, NUMBER)));
    assertEquals(expected, refusalsOf(List.of(), List.of(NUMBER, INTEGER)));
  }

  @Test
  void aKindWhoseFeaturesAreNoNumberIsAccepted() {
    var recorder = new Recorder("shapes");

    recorder.elementKind(kind(List.of(NUMBER), List.of(INTEGER)));

    assertEquals(Set.of(), recorder.refused());
    assertEquals(List.of("route"), List.copyOf(recorder.accepted().keySet()));
  }

  @Test
  void theRefusalIsAFindingOfTheCodeForANumberFeature() {
    var refusal = new Recorder.Refusal(Cause.NUMBER_FEATURE, "route");

    assertEquals(Code.NUMBER_REGISTRATION, refusal.code());
    assertEquals("AE8015", refusal.code().text());
  }

  @Test
  void theRulesAboutRecordsAndElementListsComeBeforeTheRuleForANumberFeature() {
    var noField = Member.records(new Name("rows"));
    var twice =
        Member.records(
            new Name("rows"),
            new Member(new Name("from"), Member.Type.INTEGER),
            new Member(new Name("from"), Member.Type.INTEGER));
    var list = Member.elements(new Name("arms"));

    assertEquals(
        Set.of(new Recorder.Refusal(Cause.EMPTY_RECORD, "route")),
        refusalsOf(List.of(noField), List.of(NUMBER)));
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.DUPLICATE_FIELD, "route")),
        refusalsOf(List.of(twice), List.of(NUMBER)));
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.ELEMENTS_FEATURE, "route")),
        refusalsOf(List.of(), List.of(NUMBER, list)));
  }

  @Test
  void aFieldOfARecordMayBeANumberButAFeatureNeverIs() {
    var rows = Member.records(new Name("rows"), new Member(new Name("share"), Member.Type.NUMBER));

    assertEquals(Set.of(), refusalsOf(List.of(rows), List.of()));
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.NUMBER_FEATURE, "route")),
        refusalsOf(List.of(rows), List.of(NUMBER)));
  }

  @Test
  void theRulesAboutTheShapeOfAMemberComeBeforeTheRuleForANumberFeature() {
    var empty = Member.choice(new Name("mode"));
    var malformed = Member.choice(new Name("mode"), "Not A Name");
    var optional = Member.optional(new Name("level"), Member.Type.INTEGER);

    assertEquals(
        Set.of(new Recorder.Refusal(Cause.EMPTY_CHOICE, "route")),
        refusalsOf(List.of(empty), List.of(INTEGER, NUMBER)));
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.MALFORMED_CHOICE, "route")),
        refusalsOf(List.of(malformed), List.of(NUMBER, INTEGER)));
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.OPTIONAL_FEATURE, "route")),
        refusalsOf(List.of(), List.of(NUMBER, optional)));
  }
}
