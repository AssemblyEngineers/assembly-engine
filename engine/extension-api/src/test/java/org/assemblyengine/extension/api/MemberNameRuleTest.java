package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// The public record distinguishes an unrestricted declaration from a requirement of any kind.
class MemberNameRuleTest {
  private static final Name SOURCE = new Name("source");
  private static final Name BELL = new Name("bell");
  private static final Name CHIME = new Name("chime");
  private static final Aspect.Id TUNABLE = new Aspect.Id("sample.music", new Name("tunable"));
  private static final Aspect.Id OTHER = new Aspect.Id("sample.echo", new Name("tunable"));

  @Test
  void alternativesKeepTheirIdentityAndOrderThroughCopies() {
    var original = Member.elements(SOURCE);
    Aspect.Id[] ids = {OTHER, TUNABLE};
    var declared = original.needing(ids);
    ids[0] = TUNABLE;
    assertEquals(List.of(), original.requiredAspects());
    assertEquals(List.of(OTHER, TUNABLE), declared.requiredAspects());
    assertThrows(UnsupportedOperationException.class, () -> declared.requiredAspects().clear());
    var optional = Member.optional(declared);
    assertEquals(declared.requiredAspects(), optional.requiredAspects());
    assertEquals(optional, Member.records(BELL, optional).fields().getFirst());
    assertEquals(
        optional, optional.withPresentation(MemberPresentation.builder().build()).member());
    var old =
        new Member(
            SOURCE,
            Member.Type.ELEMENTS,
            Member.Presence.REQUIRED,
            List.of(),
            List.of(),
            Member.DataFileKind.RAW,
            false,
            Optional.empty(),
            Optional.of(List.of(BELL)),
            false);
    assertEquals(original.acceptingKinds(BELL), old);
    assertEquals(List.of(), old.requiredAspects());
  }

  @Test
  void aReferenceCanHaveOnlyOneRequirement() {
    var source = new Member(SOURCE, Member.Type.ELEMENT);
    assertThrows(NullPointerException.class, () -> source.needing((Aspect.Id[]) null));
    assertThrows(NullPointerException.class, () -> source.needing(TUNABLE, null));
    assertThrows(IllegalArgumentException.class, source::needing);
    assertThrows(IllegalArgumentException.class, () -> source.needing(TUNABLE, TUNABLE));
    assertThrows(IllegalArgumentException.class, () -> Member.number(SOURCE).needing(TUNABLE));
    assertThrows(IllegalArgumentException.class, () -> source.requiringElement().needing(TUNABLE));
    assertThrows(
        IllegalArgumentException.class, () -> source.acceptingKinds(BELL).needing(TUNABLE));
    var checked = source.needing(TUNABLE);
    assertThrows(IllegalArgumentException.class, () -> checked.needing(OTHER));
    assertThrows(IllegalArgumentException.class, checked::requiringElement);
    assertThrows(IllegalArgumentException.class, () -> checked.acceptingKinds(BELL));
  }

  @Test
  void thePreviousConstructorLeavesBothRequestsOff() {
    var elements = previous(Member.elements(SOURCE));
    var open = previous(Member.openName(SOURCE, BELL));
    assertEquals(Optional.empty(), elements.elementKinds());
    assertFalse(open.warnOnUnmatchedName());
    assertEquals(Optional.of(List.of()), elements.requiringElement().elementKinds());
    assertEquals(
        Optional.of(List.of(CHIME, BELL)), elements.acceptingKinds(CHIME, BELL).elementKinds());
  }

  private static Member previous(Member member) {
    return new Member(
        member.name(),
        member.type(),
        member.presence(),
        member.choices(),
        member.fields(),
        member.dataFileKind(),
        member.peerArea(),
        member.names());
  }
}
