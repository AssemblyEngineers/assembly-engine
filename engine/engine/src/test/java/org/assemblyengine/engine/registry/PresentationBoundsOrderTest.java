package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.junit.jupiter.api.Test;

/// Bounds of different types must be refused before attempting an exact comparison.
class PresentationBoundsOrderTest {
  @Test
  void theDefaultPrecedesBoundsAndBothBoundTypesAreCheckedBeforeComparison() {
    var facts =
        MemberPresentation.builder()
            .defaultValue(4L)
            .minimum(1L)
            .maximum(new Rational(3, 2))
            .build();
    var required = new Member(new Name("height"), Member.Type.INTEGER);
    Member optional = Member.optional(required);

    assertEquals(
        new PresentationChecks.Refusal(Cause.INVALID_MEMBER_DEFAULT, "height"),
        refusal(required, facts).orElseThrow());
    assertEquals(
        new PresentationChecks.Refusal(Cause.INVALID_MEMBER_PRESENTATION, "height"),
        refusal(optional, facts).orElseThrow());
  }

  private static Optional<PresentationChecks.Refusal> refusal(
      Member member, MemberPresentation facts) {
    var presentation =
        new MemberPresentation.Kind(List.of(member.withPresentation(facts)), List.of());
    return PresentationChecks.kind(List.of(member), presentation, List.of());
  }
}
