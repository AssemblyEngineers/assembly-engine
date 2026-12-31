package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// A typed answer. A stale prerequisite blocks the attempt before a solution can be staged.
public sealed interface ValueAnswer {
  /// A signed integer, including zero.
  record IntegerValue(long value) implements ValueAnswer {}

  /// A set in position order, with duplicates refused.
  record Positions(List<Position> positions) implements ValueAnswer {
    /// Take an immutable copy and reject repeated positions.
    public Positions {
      positions = positions.stream().sorted().toList();
      if (positions.stream().distinct().count() != positions.size()) {
        throw new IllegalArgumentException("Duplicate published position");
      }
    }
  }

  /// The selected kind has no matching publication.
  record Absent() implements ValueAnswer {}

  /// The producer succeeded but the value exceeded its declared byte limit.
  record Unavailable(long size, int limit) implements ValueAnswer {}

  /// The producer must become current before this attempt can succeed.
  record Stale() implements ValueAnswer {}
}
