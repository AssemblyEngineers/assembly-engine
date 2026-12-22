package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.IntStream;
import org.assemblyengine.engine.core.Place;

/// Converts between source offsets and LSP line and character positions.
///
/// The text is indexed once, so converting a finding's place or an edit's end costs no walk along
/// the text, or along a line however long it is.
final class SourcePositions {
  private final String source;
  private final Encoding encoding;
  private final List<Line> lines;
  // The source offset of each code point, and then the length of the source.
  private final int[] codePoints;
  // The code point each of the engine's lines starts at, which only a line feed ends.
  private final int[] engineLines;

  /// Indexes a text for conversions in one encoding.
  SourcePositions(String source, Encoding encoding) {
    this.source = source;
    this.encoding = encoding;
    this.lines = findLines(source);
    this.codePoints = codePointOffsets(source);
    this.engineLines = engineLineStarts(source, codePoints);
  }

  /// The source offset of a code point index, which may be the end of the text.
  int offsetOfCodePoint(int index) {
    return codePoints[index];
  }

  /// The code point index of a source offset that does not split a Unicode scalar.
  int codePointAtOffset(int sourceOffset) {
    return Arrays.binarySearch(codePoints, sourceOffset);
  }

  /// Maps a source offset to its LSP position, refusing offsets inside a Unicode scalar.
  Optional<Position> atOffset(int sourceOffset) {
    if (sourceOffset < 0
        || sourceOffset > source.length()
        || splitsSurrogate(source, sourceOffset)) {
      return Optional.empty();
    }

    int lineNumber = lineOf(sourceOffset);
    Line line = lines.get(lineNumber);
    int offset = Math.min(sourceOffset, line.contentEnd());
    return Optional.of(new Position(lineNumber, encodedLength(line.start(), offset)));
  }

  /// The first line that the offset comes before the next one of, or else the last line.
  private int lineOf(int sourceOffset) {
    int low = 0;
    int high = lines.size() - 1;
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (sourceOffset < lines.get(middle).nextStart()) {
        high = middle;
      } else {
        low = middle + 1;
      }
    }

    return low;
  }

  /// Maps an LSP position to a source offset, clamping a long character to the line end.
  OptionalInt offsetAt(Position position) {
    if (position.line() < 0 || position.line() >= lines.size() || position.character() < 0) {
      return OptionalInt.empty();
    }

    Line line = lines.get(position.line());
    int offset = line.start();
    int remaining = position.character();
    while (offset < line.contentEnd() && remaining > 0) {
      int codePoint = source.codePointAt(offset);
      int width = encoding == Encoding.UTF32 ? 1 : Character.charCount(codePoint);
      if (remaining < width) {
        return OptionalInt.empty();
      }
      remaining -= width;
      offset += Character.charCount(codePoint);
    }
    return OptionalInt.of(offset);
  }

  /// Maps an engine's LF-delimited, one-based code-point place to an LSP position.
  Optional<Position> atEnginePosition(Place.Position position) {
    OptionalInt offset = engineOffset(position);
    return offset.isPresent() ? atOffset(offset.orElseThrow()) : Optional.empty();
  }

  /// Finds the raw source offset of an engine place without collapsing CRLF boundaries.
  OptionalInt engineOffset(Place.Position position) {
    if (position.line() < 1 || position.line() > engineLines.length) {
      return OptionalInt.empty();
    }

    int start = engineLines[position.line() - 1];
    // A line ends at its line feed, and the last at the end of the text.
    int end =
        position.line() < engineLines.length
            ? engineLines[position.line()] - 1
            : codePoints.length - 1;
    int column = position.column() - 1;
    return column >= 0 && column <= end - start
        ? OptionalInt.of(codePoints[start + column])
        : OptionalInt.empty();
  }

  /// Counts the source span in the selected LSP encoding.
  private int encodedLength(int start, int end) {
    if (encoding == Encoding.UTF16) {
      return end - start;
    }
    return codePointAtOffset(end) - codePointAtOffset(start);
  }

  /// The offset of each code point, and then the length of the text.
  private static int[] codePointOffsets(String source) {
    int[] offsets = new int[source.codePointCount(0, source.length()) + 1];
    int offset = 0;
    for (int index = 0; index < offsets.length - 1; index++) {
      offsets[index] = offset;
      offset += Character.charCount(source.codePointAt(offset));
    }
    offsets[offsets.length - 1] = offset;
    return offsets;
  }

  /// The code point index each of the engine's lines starts at.
  private static int[] engineLineStarts(String source, int[] codePoints) {
    var starts = IntStream.builder().add(0);
    for (int index = 0; index < codePoints.length - 1; index++) {
      if (source.charAt(codePoints[index]) == '\n') {
        starts.add(index + 1);
      }
    }
    return starts.build().toArray();
  }

  /// Finds line ranges using the line separators recognized by LSP.
  private static List<Line> findLines(String source) {
    var lines = new ArrayList<Line>();
    int lineStart = 0;
    int offset = 0;
    while (offset < source.length()) {
      char current = source.charAt(offset);
      if (current == '\r' || current == '\n') {
        int contentEnd = offset;
        if (current == '\r' && offset + 1 < source.length() && source.charAt(offset + 1) == '\n') {
          offset++;
        }
        lines.add(new Line(lineStart, contentEnd, offset + 1));
        lineStart = offset + 1;
      }
      offset++;
    }
    lines.add(new Line(lineStart, source.length(), source.length()));
    return List.copyOf(lines);
  }

  /// Reports whether an offset falls between the two code units of one scalar.
  private static boolean splitsSurrogate(String source, int offset) {
    return offset > 0
        && offset < source.length()
        && Character.isHighSurrogate(source.charAt(offset - 1))
        && Character.isLowSurrogate(source.charAt(offset));
  }

  /// The negotiated unit used for LSP character offsets.
  enum Encoding {
    UTF16,
    UTF32;

    /// Selects UTF-32 when offered, otherwise the required UTF-16 fallback.
    static Encoding select(List<String> offered) {
      return offered.contains("utf-32") ? UTF32 : UTF16;
    }
  }

  /// A zero-based LSP line and character pair.
  record Position(int line, int character) {}

  /// A source line's content bounds and the offset where the next line begins.
  private record Line(int start, int contentEnd, int nextStart) {}
}
