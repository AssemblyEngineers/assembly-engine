package org.assemblyengine.engine.language.syntax;

import java.util.Arrays;
import java.util.Optional;

/// The code points of one file, with the path it was read from. An offset is an index into the code
/// points, and a line and column are derived from it, counted from 1 in code points.
public final class SourceText {
  private static final int LINE_FEED = '\n';

  private final String path;
  private final int[] codePoints;
  private final int[] lineStarts;

  /// Takes ownership of the code points, which the caller must not change afterwards.
  SourceText(String path, int[] codePoints) {
    this.path = path;
    this.codePoints = codePoints;
    this.lineStarts = lineStarts(codePoints);
  }

  /// The line and column of an offset, both counted from 1.
  ///
  /// @param line the line, which only a line feed ends
  /// @param column the column in code points
  public record LineColumn(int line, int column) {}

  /// The path the file was read from, relative to the site directory.
  public String path() {
    return path;
  }

  /// The number of code points in the file.
  public int length() {
    return codePoints.length;
  }

  /// The code point at an offset, or -1 at the end of the file.
  int at(int offset) {
    return offset < codePoints.length ? codePoints[offset] : -1;
  }

  /// The text from one offset up to another.
  public String spelling(int start, int end) {
    return new String(codePoints, start, end - start);
  }

  /// Count the encoded bytes without first allocating the spelling of an oversized interval.
  public int utf8Length(int start, int end, int limit) {
    int size = 0;
    for (int offset = start; offset < end; offset++) {
      int point = codePoints[offset];
      if (point < 0x80) size++;
      else if (point < 0x800) size += 2;
      else if (point < 0x10000) size += 3;
      else size += 4;
      if (size > limit) return size;
    }
    return size;
  }

  /// The line and column of an offset, which may be the end of the file.
  public LineColumn lineColumn(int offset) {
    int found = Arrays.binarySearch(lineStarts, offset);
    int line = found >= 0 ? found : -found - 2;
    return new LineColumn(line + 1, offset - lineStarts[line] + 1);
  }

  /// A complete line, without the LF or the CR of a CRLF. A trailing LF starts an empty line.
  public Optional<String> line(int number) {
    if (number < 1 || number > lineStarts.length) return Optional.empty();
    int start = lineStarts[number - 1];
    int end = codePoints.length;
    if (number < lineStarts.length) {
      end = lineStarts[number] - 1;
      if (end > start && codePoints[end - 1] == '\r') end--;
    }
    return Optional.of(spelling(start, end));
  }

  /// The offset of a line and column counted from 1, or the end of the file for a place the file
  /// does not have.
  public int offset(int line, int column) {
    if (line < 1 || line > lineStarts.length) return codePoints.length;
    int start = lineStarts[line - 1];
    // A line ends at its line feed, and the last at the end of the file.
    int end = line < lineStarts.length ? lineStarts[line] - 1 : codePoints.length;
    return column >= 1 && column - 1 <= end - start ? start + column - 1 : codePoints.length;
  }

  /// The offset each line starts at. Only a line feed ends a line: a carriage return, even before a
  /// line feed, is a column.
  private static int[] lineStarts(int[] codePoints) {
    int count = 1;
    for (int codePoint : codePoints) {
      if (codePoint == LINE_FEED) {
        count++;
      }
    }

    int[] starts = new int[count];
    int next = 1;
    for (int i = 0; i < codePoints.length; i++) {
      if (codePoints[i] == LINE_FEED) {
        starts[next++] = i + 1;
      }
    }

    return starts;
  }
}
