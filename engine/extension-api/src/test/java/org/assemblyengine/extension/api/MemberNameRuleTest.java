package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// The public record distinguishes an unrestricted declaration from a requirement of any kind.
class MemberNameRuleTest {
  private static final Name SOURCE = new Name("source");
  private static final Name BELL = new Name("bell");
  private static final Name CHIME = new Name("chime");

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
