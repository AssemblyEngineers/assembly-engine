package org.assemblyengine.lsp;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.core.Place;

/// Converts between source offsets and LSP line and character positions.
final class SourcePositions {
  private final String source;
  private final Encoding encoding;
  private final List<Line> lines;

  SourcePositions(String source, Encoding encoding) {
    this.source = source;
    this.encoding = encoding;
    this.lines = findLines(source);
  }

  /// Maps a source offset to its LSP position, refusing offsets inside a Unicode scalar.
  Optional<Position> atOffset(int sourceOffset) {
    if (sourceOffset < 0
        || sourceOffset > source.length()
        || splitsSurrogate(source, sourceOffset)) {
      return Optional.empty();
    }

    for (int lineNumber = 0; lineNumber < lines.size(); lineNumber++) {
      Line line = lines.get(lineNumber);
      if (sourceOffset < line.nextStart() || lineNumber == lines.size() - 1) {
        int offset = Math.min(sourceOffset, line.contentEnd());
        return Optional.of(new Position(lineNumber, encodedLength(line.start(), offset)));
      }
    }
    throw new IllegalStateException("the source offset was not assigned to a line");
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
    int line = 1;
    int offset = 0;
    while (line < position.line() && offset < source.length()) {
      if (source.charAt(offset++) == '\n') {
        line++;
      }
    }
    if (line != position.line()) {
      return OptionalInt.empty();
    }

    int remaining = position.column() - 1;
    while (remaining > 0 && offset < source.length() && source.charAt(offset) != '\n') {
      offset += Character.charCount(source.codePointAt(offset));
      remaining--;
    }
    return remaining == 0 ? OptionalInt.of(offset) : OptionalInt.empty();
  }

  /// Counts the source span in the selected LSP encoding.
  private int encodedLength(int start, int end) {
    if (encoding == Encoding.UTF16) {
      return end - start;
    }
    return source.codePointCount(start, end);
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
