package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MemberNameRuleTest {
  private static final Name SOURCE = new Name("source");
  private static final Name BELL = new Name("bell");
  private static final Name CHIME = new Name("chime");

  @Test
  void aRequirementIsCopiedInDeclarationOrderAndSurvivesOptionality() {
    var original = Member.elements(SOURCE);
    var kinds = new Name[] {CHIME, BELL};
    var required = original.acceptingKinds(kinds);
    kinds[0] = BELL;
    assertEquals(Optional.empty(), original.elementKinds());
    assertEquals(Optional.of(List.of(CHIME, BELL)), Member.optional(required).elementKinds());
    assertEquals(Optional.of(List.of()), original.requiringElement().elementKinds());
    assertThrows(IllegalArgumentException.class, required::requiringElement);
    assertThrows(IllegalArgumentException.class, () -> required.acceptingKinds(BELL));
    assertThrows(IllegalArgumentException.class, () -> original.acceptingKinds());
    assertThrows(IllegalArgumentException.class, () -> original.acceptingKinds(BELL, BELL));
    assertThrows(NullPointerException.class, () -> original.acceptingKinds(BELL, null));
    assertThrows(IllegalArgumentException.class, () -> Member.number(SOURCE).requiringElement());
  }

  @Test
  void onlyOpenNamesMayRequestAWarningOnce() {
    var open = Member.openName(SOURCE, BELL);
    var warned = open.warningOnUnmatchedName();
    assertFalse(open.warnOnUnmatchedName());
    assertTrue(Member.optional(warned).warnOnUnmatchedName());
    assertThrows(IllegalArgumentException.class, warned::warningOnUnmatchedName);
    assertThrows(
        IllegalArgumentException.class,
        () -> Member.definesName(SOURCE, BELL).warningOnUnmatchedName());
    assertThrows(
        IllegalArgumentException.class,
        () -> Member.refersToName(SOURCE, BELL).warningOnUnmatchedName());
    assertThrows(
        IllegalArgumentException.class, () -> Member.elements(SOURCE).warningOnUnmatchedName());
    assertThrows(IllegalArgumentException.class, () -> open.acceptingKinds(CHIME));
  }
}
