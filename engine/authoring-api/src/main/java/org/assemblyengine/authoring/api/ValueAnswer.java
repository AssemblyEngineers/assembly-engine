package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// A typed answer. A stale prerequisite blocks the attempt before a solution can be staged.
/// Requires authoring API 0.2.22 and extension API 0.5.35.
///
/// @since 0.2.22
public sealed interface ValueAnswer {
  /// A signed integer, including zero.
  ///
  /// @param value the signed 64-bit value
  /// @since 0.2.22
  record IntegerValue(long value) implements ValueAnswer {}

  /// A set in position order, with duplicates refused.
  ///
  /// @param positions the positions in y, z, x order
  /// @since 0.2.22
  record Positions(List<Position> positions) implements ValueAnswer {
    /// Take an immutable copy and reject repeated positions.
    ///
    /// @since 0.2.22
    public Positions {
      positions = positions.stream().sorted().toList();
      if (positions.stream().distinct().count() != positions.size()) {
        throw new IllegalArgumentException("Duplicate published position");
      }
    }
  }

  /// The selected kind has no matching publication.
  ///
  /// @since 0.2.22
  record Absent() implements ValueAnswer {}

  /// The producer succeeded but the value exceeded its declared byte limit.
  ///
  /// @param size the exact canonical UTF-8 JSON byte count
  /// @param limit the declared byte limit
  /// @since 0.2.22
  record Unavailable(long size, int limit) implements ValueAnswer {}

  /// The producer must become current before this attempt can succeed.
  ///
  /// @since 0.2.22
  record Stale() implements ValueAnswer {}
}
