package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.OptionalInt;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Tests UTF position conversion against source offsets and line-ending forms.
class SourcePositionsTest {
  @Test
  void selectsUtf32WhenOfferedAndUtf16Otherwise() {
    assertEquals(
        SourcePositions.Encoding.UTF32,
        SourcePositions.Encoding.select(List.of("utf-16", "utf-32")));
    assertEquals(
        SourcePositions.Encoding.UTF16, SourcePositions.Encoding.select(List.of("utf-16")));
    assertEquals(SourcePositions.Encoding.UTF16, SourcePositions.Encoding.select(List.of("utf-8")));
  }

  @Test
  void convertsCodePointsAndUtf16UnitsAroundSupplementaryCharacters() {
    String source = "a😀b";
    var utf32 = new SourcePositions(source, SourcePositions.Encoding.UTF32);
    var utf16 = new SourcePositions(source, SourcePositions.Encoding.UTF16);

    assertEquals(new SourcePositions.Position(0, 2), utf32.atOffset(3).orElseThrow());
    assertEquals(new SourcePositions.Position(0, 3), utf16.atOffset(3).orElseThrow());
    assertEquals(OptionalInt.of(3), utf32.offsetAt(new SourcePositions.Position(0, 2)));
    assertEquals(OptionalInt.of(3), utf16.offsetAt(new SourcePositions.Position(0, 3)));
    assertTrue(utf16.offsetAt(new SourcePositions.Position(0, 2)).isEmpty());
    assertTrue(utf32.atOffset(2).isEmpty());
  }

  @Test
  void mapsLfCrLfAndCrLinesByRawSourceOffset() {
    String source = "a\r\nb\rc\nd";
    var positions = new SourcePositions(source, SourcePositions.Encoding.UTF32);

    assertEquals(new SourcePositions.Position(0, 1), positions.atOffset(1).orElseThrow());
    assertEquals(new SourcePositions.Position(0, 1), positions.atOffset(2).orElseThrow());
    assertEquals(OptionalInt.of(1), positions.offsetAt(new SourcePositions.Position(0, 1)));
    assertEquals(new SourcePositions.Position(1, 0), positions.atOffset(3).orElseThrow());
    assertEquals(new SourcePositions.Position(1, 1), positions.atOffset(4).orElseThrow());
    assertEquals(new SourcePositions.Position(2, 0), positions.atOffset(5).orElseThrow());
    assertEquals(new SourcePositions.Position(2, 1), positions.atOffset(6).orElseThrow());
    assertEquals(new SourcePositions.Position(3, 0), positions.atOffset(7).orElseThrow());
    assertEquals(new SourcePositions.Position(3, 1), positions.atOffset(8).orElseThrow());
  }

  @Test
  void lspLinePositionsDifferFromEngineLfOnlyLineCounting() {
    String source = "a\rb\nç";
    var positions = new SourcePositions(source, SourcePositions.Encoding.UTF32);

    assertEquals(new SourcePositions.Position(0, 1), positions.atOffset(1).orElseThrow());
    assertEquals(new SourcePositions.Position(1, 0), positions.atOffset(2).orElseThrow());
    assertEquals(new SourcePositions.Position(1, 1), positions.atOffset(3).orElseThrow());
    assertEquals(new SourcePositions.Position(2, 0), positions.atOffset(4).orElseThrow());
  }

  @Test
  void convertsEnginePlacesThroughRawOffsetsAcrossCarriageReturns() {
    String source = "a\r😀b\r\nc";
    var utf16 = new SourcePositions(source, SourcePositions.Encoding.UTF16);
    var utf32 = new SourcePositions(source, SourcePositions.Encoding.UTF32);

    assertEquals(
        new SourcePositions.Position(1, 2),
        utf16.atEnginePosition(new Place.Position("site.ae", 1, 4)).orElseThrow());
    assertEquals(
        new SourcePositions.Position(1, 1),
        utf32.atEnginePosition(new Place.Position("site.ae", 1, 4)).orElseThrow());
    assertEquals(
        new SourcePositions.Position(2, 0),
        utf16.atEnginePosition(new Place.Position("site.ae", 2, 1)).orElseThrow());
    assertEquals(OptionalInt.of(5), utf16.engineOffset(new Place.Position("site.ae", 1, 5)));
    assertEquals(OptionalInt.of(6), utf16.engineOffset(new Place.Position("site.ae", 1, 6)));
    assertTrue(utf16.atEnginePosition(new Place.Position("site.ae", 3, 1)).isEmpty());
    assertTrue(utf16.atEnginePosition(new Place.Position("site.ae", 2, 3)).isEmpty());
  }

  @Test
  void clampsLongCharactersAndSupportsEmptyAndTrailingLines() {
    var positions = new SourcePositions("ab\n", SourcePositions.Encoding.UTF16);
    var empty = new SourcePositions("", SourcePositions.Encoding.UTF16);

    assertEquals(OptionalInt.of(2), positions.offsetAt(new SourcePositions.Position(0, 90)));
    assertEquals(OptionalInt.of(3), positions.offsetAt(new SourcePositions.Position(1, 0)));
    assertEquals(new SourcePositions.Position(1, 0), positions.atOffset(3).orElseThrow());
    assertTrue(positions.offsetAt(new SourcePositions.Position(2, 0)).isEmpty());
    assertEquals(new SourcePositions.Position(0, 0), empty.atOffset(0).orElseThrow());
    assertEquals(OptionalInt.of(0), empty.offsetAt(new SourcePositions.Position(0, 12)));
  }

  /// The conversions read an index of the text, and give what walking it gives at every offset,
  /// code point, engine place and place past a line's end.
  @Test
  void convertsFromItsIndexWhatAWalkOfTheTextGives() {
    String source = "a😀b\r\n\n😀\rç d\n\r\n\ne😀";
    var utf16 = new SourcePositions(source, SourcePositions.Encoding.UTF16);
    var utf32 = new SourcePositions(source, SourcePositions.Encoding.UTF32);

    for (int index = 0; index <= source.codePointCount(0, source.length()); index++) {
      int offset = source.offsetByCodePoints(0, index);
      assertEquals(offset, utf16.offsetOfCodePoint(index));
      assertEquals(index, utf16.codePointAtOffset(offset));

      int line = 0;
      int lineStart = 0;
      for (int at = 0; at < offset; at++) {
        boolean ends =
            source.charAt(at) == '\n'
                || (source.charAt(at) == '\r' && !source.startsWith("\n", at + 1));
        if (ends) {
          line++;
          lineStart = at + 1;
        }
      }
      // An offset between a carriage return and its line feed is at the end of their line.
      int end = source.startsWith("\r\n", offset - 1) ? offset - 1 : offset;
      assertEquals(
          new SourcePositions.Position(line, end - lineStart),
          utf16.atOffset(offset).orElseThrow());
      assertEquals(
          new SourcePositions.Position(line, source.codePointCount(lineStart, end)),
          utf32.atOffset(offset).orElseThrow());
    }

    String[] lines = source.split("\n", -1);
    int lineStart = 0;
    for (int line = 1; line <= lines.length; line++) {
      String text = lines[line - 1];
      int length = text.codePointCount(0, text.length());
      for (int column = 1; column <= length + 1; column++) {
        assertEquals(
            OptionalInt.of(lineStart + text.offsetByCodePoints(0, column - 1)),
            utf16.engineOffset(new Place.Position("site.ae", line, column)));
      }
      assertTrue(utf16.engineOffset(new Place.Position("site.ae", line, length + 2)).isEmpty());
      lineStart += text.length() + 1;
    }
    assertTrue(utf16.engineOffset(new Place.Position("site.ae", lines.length + 1, 1)).isEmpty());
  }

  @Test
  void rejectsNegativeOutOfRangeAndSurrogateSplitOffsets() {
    var positions = new SourcePositions("😀\r\n", SourcePositions.Encoding.UTF16);

    assertTrue(positions.atOffset(-1).isEmpty());
    assertTrue(positions.atOffset(5).isEmpty());
    assertTrue(positions.offsetAt(new SourcePositions.Position(-1, 0)).isEmpty());
    assertTrue(positions.offsetAt(new SourcePositions.Position(2, 0)).isEmpty());
    assertTrue(positions.offsetAt(new SourcePositions.Position(0, 1)).isEmpty());
    assertTrue(positions.offsetAt(new SourcePositions.Position(0, -1)).isEmpty());
  }
}
