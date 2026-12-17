package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.engine.command.DigestPrefix;

/// What looking in a directory for the entry a digest prefix names found: exactly one, none, or
/// several. It is the one rule by which a command line names a stored file or a plan from a prefix
/// of its digest, so `ae plan` and `ae apply` agree on what a prefix means.
public sealed interface NameMatch permits NameMatch.One, NameMatch.None, NameMatch.Several {
  /// Exactly one entry has the prefix.
  ///
  /// @param name the entry's name in the directory
  record One(String name) implements NameMatch {}

  /// No entry has the prefix, or the directory is not there.
  record None() implements NameMatch {}

  /// More than one entry has the prefix.
  record Several() implements NameMatch {}

  /// Looks in the directory for entries named `head`, then the prefix's digits, then any more, and
  /// ending with `tail`. A stored file's name is its digest followed by `.json`, and a plan's name
  /// is `p-` followed by its digits. Only an entry that `counted` accepts can be found or make a
  /// prefix several, so a stray entry beside a plan cannot hide the plan's own id.
  static NameMatch find(
      Path directory, DigestPrefix prefix, String head, String tail, Predicate<Path> counted)
      throws IOException {
    if (!Files.isDirectory(directory)) {
      return new None();
    }

    String start = head + prefix.digits();
    List<String> names;
    try (Stream<Path> entries = Files.list(directory)) {
      names =
          entries
              .filter(counted)
              .map(entry -> entry.getFileName().toString())
              .filter(name -> name.startsWith(start) && name.endsWith(tail))
              .toList();
    }

    return switch (names.size()) {
      case 0 -> new None();
      case 1 -> new One(names.getFirst());
      default -> new Several();
    };
  }
}
