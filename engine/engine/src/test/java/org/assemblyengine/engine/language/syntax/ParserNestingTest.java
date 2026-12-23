package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/// A file has one grammar finding, its first failure, whether that is a value nested too deep or
/// something else.
class ParserNestingTest {
  @Test
  void aListThatIsTooDeepIsReportedAsSuch() {
    assertInstanceOf(Parser.Result.TooDeep.class, parse("[1,\n[2]]"));
  }

  @Test
  void aFailureJustBeforeItIsReportedInstead() {
    // The parser goes on to the next item after a line end it cannot read, here a carriage return
    // alone, and that item is the list that would be too deep.
    assertInstanceOf(Parser.Result.Failed.class, parse("[1,\r[2]]"));
  }

  /// Parses a block whose member holds 63 records inside one another and then the list, so a list
  /// within that one is the 65th level.
  private static Parser.Result parse(String list) {
    String text = "rooms one {\n  a = " + "{ n = ".repeat(63) + list + " }".repeat(63) + "\n}\n";
    var decoded = Utf8.decode("f.ae", text.getBytes(StandardCharsets.UTF_8));
    return Parser.parse(assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source());
  }
}
