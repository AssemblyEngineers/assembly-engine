package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;

/// Exercise the declaration rules for element requirements and open-name warnings.
class FieldRequirementsTest {
  private static final Name SOURCE = new Name("source");
  private static final Name BELL = new Name("bell");
  private static final Name CHIME = new Name("chime");

  @Test
  void aRequirementCopiesTheAlternativesInOrderAndSurvivesOptionalityAndPresentation() {
    var voices = Member.elements(new Name("voices"));
    var kinds = new Name[] {BELL, CHIME};
    var constrained = voices.acceptingKinds(kinds);
    kinds[0] = SOURCE;
    assertEquals(voices.acceptingKinds(BELL, CHIME), constrained);
    assertNotEquals(voices.acceptingKinds(CHIME, BELL), constrained);
    assertNotEquals(voices, constrained);
    assertEquals(Member.Presence.REQUIRED, voices.presence());
    assertEquals(Member.optional(voices).acceptingKinds(BELL, CHIME), Member.optional(constrained));
    var shown = constrained.withPresentation(MemberPresentation.builder().label("Voices").build());
    assertEquals(constrained, shown.member());
    var open = Member.openName(SOURCE, BELL);
    assertEquals(
        Member.optional(open).warningOnUnmatchedName(),
        Member.optional(open.warningOnUnmatchedName()));
    assertNotEquals(open, open.warningOnUnmatchedName());
  }

  @Test
  void onlyOneRequirementMayBeAppliedAndEveryAlternativeMustBeDistinctAndPresent() {
    var one = new Member(SOURCE, Member.Type.ELEMENT);
    var many = Member.elements(SOURCE);
    for (var member : List.of(one, many)) {
      assertThrows(IllegalArgumentException.class, member::acceptingKinds);
      assertThrows(IllegalArgumentException.class, () -> member.acceptingKinds(BELL, BELL));
      assertThrows(NullPointerException.class, () -> member.acceptingKinds((Name[]) null));
      assertThrows(NullPointerException.class, () -> member.acceptingKinds(BELL, null));
      for (var required : List.of(member.requiringElement(), member.acceptingKinds(BELL))) {
        assertThrows(IllegalArgumentException.class, required::requiringElement);
        assertThrows(IllegalArgumentException.class, () -> required.acceptingKinds(CHIME));
        assertThrows(IllegalArgumentException.class, required::warningOnUnmatchedName);
      }
    }
  }

  @Test
  void otherFieldsCannotDemandATargetAndOnlyOpenNamesCanRequestWarnings() {
    for (var type : Member.Type.values()) {
      if (type == Member.Type.ELEMENT || type == Member.Type.ELEMENTS) continue;
      var member =
          type == Member.Type.NAME ? Member.openName(SOURCE, BELL) : new Member(SOURCE, type);
      assertThrows(IllegalArgumentException.class, member::requiringElement);
      assertThrows(IllegalArgumentException.class, () -> member.acceptingKinds(BELL));
      if (type != Member.Type.NAME) {
        assertThrows(IllegalArgumentException.class, member::warningOnUnmatchedName);
      }
    }
    assertThrows(
        IllegalArgumentException.class, Member.definesName(SOURCE, BELL)::warningOnUnmatchedName);
    assertThrows(
        IllegalArgumentException.class, Member.refersToName(SOURCE, BELL)::warningOnUnmatchedName);
    var warned = Member.openName(SOURCE, BELL).warningOnUnmatchedName();
    assertThrows(IllegalArgumentException.class, warned::warningOnUnmatchedName);
  }

  @Test
  void registrationAllowsAnUninstalledAlternativeButRefusesARequirementOnAFeature() {
    var required = new Member(SOURCE, Member.Type.ELEMENT).acceptingKinds(BELL, CHIME);
    var recorder = new Recorder("sounds");
    recorder.elementKind(ElementKind.dataOnly(new Name("song"), List.of(required)));
    recorder.close();
    assertTrue(recorder.refused().isEmpty(), recorder.refused().toString());
    assertEquals(List.of(required), recorder.accepted().get("song").members());

    var invalid = new Recorder("sounds");
    invalid.elementKind(
        new ElementKind(new Name("song"), List.of(), List.of(required), List.of(), _ -> List.of()));
    invalid.close();
    assertEquals(1, invalid.refused().size());
    assertTrue(invalid.accepted().isEmpty());
  }
}
