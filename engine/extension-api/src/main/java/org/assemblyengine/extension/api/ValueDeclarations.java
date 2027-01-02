package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;

/// Values a kind publishes and the exact identities its solvers can ask for. Requires extension API
/// 0.5.35.
///
/// @param publications values owned by solved members of the kind
/// @param reads exact keys available to the kind's solvers
/// @param valuesOnly reference members that grant access to values alone
/// @since 0.5.35
public record ValueDeclarations(
    List<Publication> publications, List<ValueKey> reads, List<Name> valuesOnly) {
  private static final int MAX_NAMES = 64;
  private static final int MAX_BYTES = 4_194_304;

  /// A kind that neither publishes nor reads solved values.
  ///
  /// @return empty declarations
  /// @since 0.5.35
  public static ValueDeclarations none() {
    return new ValueDeclarations(List.of(), List.of(), List.of());
  }

  /// The owning solved member and its inclusive canonical value size limit.
  ///
  /// @param member the solved member that supplies this value
  /// @param key the identity a reader requests
  /// @param limit the maximum canonical UTF-8 JSON bytes for the value alone
  /// @since 0.5.35
  public record Publication(Name member, ValueKey key, int limit) {
    /// A set must have room for the empty set.
    ///
    /// @since 0.5.35
    public Publication {
      Objects.requireNonNull(member);
      int minimum = key.type() == ValueKey.Type.POSITIONS ? 2 : 1;
      if (limit < minimum || limit > 1_048_576) {
        throw new IllegalArgumentException("Invalid published value limit");
      }
    }
  }

  /// Check limits across all solved members and reject ambiguous declarations.
  ///
  /// @since 0.5.35
  public ValueDeclarations {
    publications = List.copyOf(publications);
    reads = List.copyOf(reads);
    valuesOnly = List.copyOf(valuesOnly);
    if (publications.size() > MAX_NAMES
        || publications.stream().mapToLong(Publication::limit).sum() > MAX_BYTES) {
      throw new IllegalArgumentException("Published value budget exceeded");
    }
    for (var publication : publications) {
      if (publications.stream().filter(p -> p.key().sameName(publication.key())).count() != 1) {
        throw new IllegalArgumentException("Duplicate published value");
      }
    }
    if (reads.stream().distinct().count() != reads.size()
        || valuesOnly.stream().distinct().count() != valuesOnly.size()) {
      throw new IllegalArgumentException("Duplicate published value read");
    }
  }
}
