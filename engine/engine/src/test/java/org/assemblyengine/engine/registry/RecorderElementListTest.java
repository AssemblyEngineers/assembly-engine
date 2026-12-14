package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// What the registry makes of a member that names a list of elements: a read goes through it as
/// through a member that names one element, required or optional, a feature of that type is
/// refused, and the refusal comes after those of a choice and a list of records.
class RecorderElementListTest {
  private static final Name ARMS = new Name("arms");
  private static final Name SIZE = new Name("size");

  private static Recorder.Refusal refusal(Cause cause, String kind) {
    return new Recorder.Refusal(cause, kind);
  }

  private static ElementKind kind(
      String name, List<Member> members, List<Member> features, List<Read> reads) {
    return new ElementKind(new Name(name), members, features, reads, _ -> List.of());
  }

  @Test
  void aReadThroughARequiredOrAnOptionalElementListIsAccepted() {
    var recorder = new Recorder("shapes");
    var facet = new Read.OfFacet(ARMS, new RoleName("shapes:frame"));
    var feature = new Read.OfFeature(ARMS, SIZE);

    recorder.elementKind(
        kind("required", List.of(Member.elements(ARMS)), List.of(), List.of(facet)));
    recorder.elementKind(
        kind(
            "optional",
            List.of(Member.optional(Member.elements(ARMS))),
            List.of(),
            List.of(facet, feature)));

    assertEquals(List.of("optional", "required"), List.copyOf(recorder.accepted().keySet()));
    assertEquals(Set.of(), recorder.refused());
  }

  @Test
  void aReadThroughAnotherTypeOfListIsRefusedAsOneThroughAMemberThatNamesNoElement() {
    var recorder = new Recorder("shapes");
    var rows = Member.records(ARMS, new Member(SIZE, Member.Type.INTEGER));

    recorder.elementKind(
        kind("rows", List.of(rows), List.of(), List.of(new Read.OfFeature(ARMS, SIZE))));

    assertEquals(Set.of(refusal(Cause.NOT_ELEMENT_MEMBER, "rows")), recorder.refused());
  }

  @Test
  void aFeatureThatIsAListOfElementsIsRefusedForItsOwnCause() {
    var recorder = new Recorder("shapes");

    recorder.elementKind(kind("arms", List.of(), List.of(Member.elements(ARMS)), List.of()));

    assertEquals(Set.of(refusal(Cause.ELEMENTS_FEATURE, "arms")), recorder.refused());
    assertEquals(List.of(), List.copyOf(recorder.accepted().keySet()));
  }

  @Test
  void aFeatureOfAListOfElementsIsRefusedAfterAChoiceAndRecordsAndBeforeAnOptionalFeature() {
    var recorder = new Recorder("shapes");
    var optionalList = Member.optional(Member.elements(ARMS));
    var records = Member.records(new Name("rows"), new Member(SIZE, Member.Type.INTEGER));
    var choice = Member.choice(new Name("mode"), "a");

    recorder.elementKind(kind("list_and_optional", List.of(), List.of(optionalList), List.of()));
    recorder.elementKind(
        kind("list_and_records", List.of(), List.of(Member.elements(ARMS), records), List.of()));
    recorder.elementKind(
        kind("list_and_choice", List.of(), List.of(Member.elements(ARMS), choice), List.of()));

    assertEquals(
        Set.of(
            refusal(Cause.ELEMENTS_FEATURE, "list_and_optional"),
            refusal(Cause.RECORDS_FEATURE, "list_and_records"),
            refusal(Cause.CHOICE_FEATURE, "list_and_choice")),
        recorder.refused());
  }

  @Test
  void aFieldOfARecordIsNeverAListOfElements() {
    var recorder = new Recorder("shapes");
    var rows = Member.records(new Name("rows"), Member.elements(ARMS));

    recorder.elementKind(kind("rows", List.of(rows), List.of(), List.of()));

    assertEquals(Set.of(refusal(Cause.FIELD_TYPE, "rows")), recorder.refused());
  }
}
