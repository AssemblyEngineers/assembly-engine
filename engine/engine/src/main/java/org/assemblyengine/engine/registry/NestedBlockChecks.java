package org.assemblyengine.engine.registry;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;

/// Resolves alternate spellings without changing the records member or its fields.
final class NestedBlockChecks {
  private NestedBlockChecks() {}

  /// The block word is unique and every parent supplies a definition its child can reference.
  static boolean valid(NestedBlock block, List<Member> members, List<NestedBlock> words) {
    if (block.word().text().equals("each")) return false;
    if (words.stream().filter(other -> other.word().equals(block.word())).count() != 1) {
      return false;
    }
    var key = key(block, members);
    if (key.isEmpty() || (!block.root() && block.parents().isEmpty())) return false;
    for (var entry : block.parents().entrySet()) {
      var parent = words.stream().filter(other -> other.word().equals(entry.getKey())).findFirst();
      if (parent.isEmpty()) return false;
      var definition = key(parent.orElseThrow(), members);
      var reference = field(block, members, entry.getValue());
      if (definition.isEmpty() || reference.isEmpty()) return false;
      if (!refersTo(reference.orElseThrow(), definition.orElseThrow(), block)) return false;
    }
    return true;
  }

  /// The field must define a local name, never just hold an unchecked word.
  private static Optional<Member.LocalNames> key(NestedBlock block, List<Member> members) {
    return field(block, members, block.nameField())
        .flatMap(Member::names)
        .filter(names -> names.use() == Member.LocalNames.Use.DEFINES);
  }

  /// Resolve the named field only within the records member selected by this word.
  private static Optional<Member> field(NestedBlock block, List<Member> members, Name name) {
    return members.stream()
        .filter(member -> member.name().equals(block.member()))
        .filter(member -> member.type() == Member.Type.RECORDS)
        .flatMap(member -> member.fields().stream())
        .filter(field -> field.name().equals(name))
        .findFirst();
  }

  /// A parent field can be required only if every spelling of this word supplies it.
  private static boolean refersTo(Member field, Member.LocalNames parent, NestedBlock block) {
    if (field.name().equals(block.nameField())) return false;
    if (field.presence() == Member.Presence.REQUIRED
        && (block.root()
            || block.parents().values().stream().anyMatch(name -> !name.equals(field.name())))) {
      return false;
    }
    return field
        .names()
        .filter(names -> names.use() == Member.LocalNames.Use.REFERS)
        .filter(names -> names.scope().equals(parent.scope()))
        .isPresent();
  }
}
