package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.JsonObject;

/// What a person or a coding agent needs to know before writing a design: the language, and the
/// element kinds that the open world can use.
///
/// @param json the facts of the guide, for a program
/// @param text the same facts as plain text
public record Guide(JsonObject json, String text) {
  /// Requires both forms.
  public Guide {
    Objects.requireNonNull(json, "json");
    Objects.requireNonNull(text, "text");
  }

  /// How much the guide says about the kinds when none is named.
  public enum Detail {
    /// One line for each kind.
    LISTED,
    /// Every member of each kind.
    FULL
  }

  /// What to print.
  ///
  /// @param version the version of the tool that prints the guide
  /// @param kinds the kinds to describe in full without the language, in the order to print them,
  ///     or none for the language and every kind
  /// @param detail how much to say about the kinds when none is named
  public record Query(String version, List<String> kinds, Detail detail) {
    /// Copies the names.
    public Query {
      Objects.requireNonNull(version, "version");
      kinds = List.copyOf(kinds);
      Objects.requireNonNull(detail, "detail");
    }
  }
}
