package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/// Pins how the line of a list is measured where the fixtures of the list wrapping contract have no
/// case: an item whose line is exactly the limit with its comma, a comma that a comment follows,
/// and a string with escapes.
class CanonicalWrappingTest {
  private static String canonical(String text) {
    var decoded = Utf8.decode("design.ae", text.getBytes(StandardCharsets.UTF_8));
    SourceText source = assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source();
    var matched = assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source));
    return Canonical.of(matched.tree());
  }

  @Test
  void anItemWhoseLineIsTheLimitWithItsCommaStaysOnOneLine() {
    String first = "[\"" + "a".repeat(111) + "\"]";

    // The first inner list is 4 + 115 + 1 = 120 code points with the comma after it.
    assertEquals(
        "route r {\n  points = [\n    " + first + ",\n    [1]\n  ]\n}\n",
        canonical("route r {\n  points = [" + first + ", [1]]\n}\n"));
  }

  @Test
  void aCommaFollowedByACommentStillCountsInTheLine() {
    String first = "[\"" + "b".repeat(112) + "\"]";

    // The line is 4 + 116 + 1 = 121 with the comma, so the inner list takes one item to a line.
    assertEquals(
        "route r {\n  groups = [\n    [\n      \""
            + "b".repeat(112)
            + "\"\n    ],\n    # next\n    [2]\n  ]\n}\n",
        canonical("route r {\n  groups = [" + first + ", # next\n [2]]\n}\n"));
  }

  @Test
  void aStringIsMeasuredAsItIsWritten() {
    String string = "\"" + "c".repeat(44) + "\\\"\\\\" + "d".repeat(55) + "\"";

    // The line is 2 + 8 + 111 = 121 with the escapes spelled out, and 119 by the value of the
    // string.
    assertEquals(
        "route r {\n  names = [\n    " + string + ",\n    12\n  ]\n}\n",
        canonical("route r {\n  names = [" + string + ", 12]\n}\n"));
  }
}
