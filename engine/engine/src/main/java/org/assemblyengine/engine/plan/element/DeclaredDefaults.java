package org.assemblyengine.engine.plan.element;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Scalar;
import org.assemblyengine.extension.api.Name;

/// Finds a scalar's fallback only in the kind's registered member presentation.
final class DeclaredDefaults {
  private DeclaredDefaults() {}

  /// Selects the presentation for the exact member or record field being read.
  static Optional<Declaration> find(List<Declaration> presentation, Member member) {
    return presentation.stream().filter(entry -> entry.member().equals(member)).findFirst();
  }

  /// Refuses a fallback read of a different declaration or a different scalar type.
  static void check(List<Member> members, Member member, Member.Type type) {
    if (member.type() != type || !members.contains(member)) {
      throw new IllegalArgumentException(member.name().text() + " is not a declared " + type);
    }
  }

  /// Only a fixed declaration has a stable index.
  static void requireFixed(Member member) {
    if (member.choiceSocket().isPresent()) {
      throw new IllegalArgumentException("A socket choice has no index. Use a choiceWord read instead.");
    }
  }

  /// Gets the registered default of an unset scalar, or refuses the read.
  static Scalar require(List<Declaration> presentation, Member member) {
    return find(presentation, member)
        .flatMap(entry -> entry.facts().defaultValue())
        .orElseThrow(() ->
            new IllegalArgumentException(member.name().text() + " has no registered default"));
  }

  /// Gets the setting an unset member inherits, or refuses the read.
  static Name inherited(List<Declaration> presentation, Member member) {
    return find(presentation, member)
        .flatMap(entry -> entry.facts().inherits())
        .orElseThrow(
            () -> new IllegalArgumentException(member.name().text() + " inherits no setting"));
  }
}
