package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/// Pins how an offset becomes a line and a column.
class SourceTextTest {
  private static SourceText text(String text) {
    return new SourceText("f.ae", text.codePoints().toArray());
  }

  @Test
  void anOffsetOnTheFirstLineIsItsColumn() {
    assertEquals(new SourceText.LineColumn(1, 1), text("ab").lineColumn(0));
    assertEquals(new SourceText.LineColumn(1, 2), text("ab").lineColumn(1));
  }

  @Test
  void theEndOfTheFileIsOneColumnPastTheLastCodePoint() {
    assertEquals(new SourceText.LineColumn(1, 3), text("ab").lineColumn(2));
    assertEquals(new SourceText.LineColumn(2, 1), text("ab\n").lineColumn(3));
  }

  @Test
  void onlyALineFeedStartsANewLine() {
    SourceText text = text("a\r\nb\rc");

    assertEquals(new SourceText.LineColumn(1, 2), text.lineColumn(1));
    assertEquals(new SourceText.LineColumn(2, 1), text.lineColumn(3));
    assertEquals(new SourceText.LineColumn(2, 3), text.lineColumn(5));
  }

  @Test
  void aColumnCountsACodePointOnceWhateverItsUtf16Length() {
    assertEquals(new SourceText.LineColumn(1, 3), text("😀a").lineColumn(2));
  }
}
