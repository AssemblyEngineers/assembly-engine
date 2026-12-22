package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Optional;

/// The ranges of the tokens of one captured source, scanned once for any number of lookups.
///
/// @param ranges a half-open range of code points for each token, in the order of the source, none
///   overlapping another
public record TokenRanges(List<EditorQuery.Range> ranges) {
  /// Copies the ranges.
  public TokenRanges {
    ranges = List.copyOf(ranges);
  }

  /// The token that contains a code point offset, or empty when none does.
  public Optional<EditorQuery.Range> containing(int offset) {
    int low = 0;
    int high = ranges.size() - 1;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      EditorQuery.Range range = ranges.get(middle);
      if (offset < range.start()) {
        high = middle - 1;
      } else if (offset >= range.end()) {
        low = middle + 1;
      } else {
        return Optional.of(range);
      }
    }

    return Optional.empty();
  }
}
