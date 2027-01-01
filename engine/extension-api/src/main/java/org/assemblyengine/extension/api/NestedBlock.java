package org.assemblyengine.extension.api;

import java.util.Map;
import java.util.Objects;

/// An alternate spelling of a records member of an element or part kind. Each block contributes one
/// row, before its children. Its name is the enclosing path and the written name joined with an
/// underscore. The outermost path starts with the element name.
///
/// Requires extension API 0.5.31.
///
/// @param kind the kind that owns the member
/// @param member the records member to fill
/// @param word the word that introduces a block, unique within this kind. The language reserves
///   `each` for future named rows.
/// @param nameField the field defining the local name of the row
/// @param root whether the word can stand directly inside the element
/// @param parents each allowed parent word and the field that refers to its row's local name
public record NestedBlock(
    Name kind, Name member, Name word, Name nameField, boolean root, Map<Name, Name> parents) {
  /// Copies the parent declarations. The registry checks them against the complete kind.
  ///
  /// @throws NullPointerException when a name or the parent map is null, or a map entry is null
  public NestedBlock {
    Objects.requireNonNull(kind);
    Objects.requireNonNull(member);
    Objects.requireNonNull(word);
    Objects.requireNonNull(nameField);
    parents = Map.copyOf(parents);
  }
}
