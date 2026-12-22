package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins canonical form and the place of a syntax finding on inputs the fixtures do not reach: line
/// ends, comments at the end of a file, unusual UTF-8, and the limits of an integer.
class FormatterTest {
  private static String canonical(String source) {
    var outcome = Formatter.format("f.ae", source.getBytes(StandardCharsets.UTF_8));
    return ((CanonicalText) assertInstanceOf(Outcome.Done.class, outcome).value()).text();
  }

  private static String refused(byte[] source) {
    var outcome = Formatter.format("f.ae", source);
    assertInstanceOf(Outcome.Refused.class, outcome);
    List<Finding> findings = ((Outcome.Refused<CanonicalText>) outcome).findings();
    var place = (Place.Position) findings.getFirst().place();
    return findings.getFirst().cause().text() + " " + place.line() + ":" + place.column();
  }

  private static String refused(String source) {
    return refused(source.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void preservesAllSyntaxFindingsAndTheirOrder() {
    byte[] source =
        "a b { m = [9223372036854775808, -9223372036854775809] }".getBytes(StandardCharsets.UTF_8);
    var refused = assertInstanceOf(Outcome.Refused.class, Formatter.format("f.ae", source));

    assertEquals(
        List.of(
            new Finding.Plain(
                Code.SYNTAX, Cause.INTEGER_OUT_OF_RANGE, new Place.Position("f.ae", 1, 12)),
            new Finding.Plain(
                Code.SYNTAX, Cause.INTEGER_OUT_OF_RANGE, new Place.Position("f.ae", 1, 33))),
        refused.findings());

    var unreadable =
        assertInstanceOf(Outcome.Refused.class, Formatter.format("f.ae", new byte[] {(byte) 0xff}));
    assertEquals(
        List.of(
            new Finding.Plain(
                Code.SYNTAX, Cause.INVALID_ENCODING, new Place.Position("f.ae", 1, 1))),
        unreadable.findings());
  }

  @Test
  void bindingInvalidTextHasStableCanonicalUtf8Bytes() {
    byte[] source = "unknown name { value=\"é😀\" }".getBytes(StandardCharsets.UTF_8);
    var formatted =
        (CanonicalText)
            assertInstanceOf(Outcome.Done.class, Formatter.format("f.ae", source)).value();
    byte[] expected = "unknown name {\n  value = \"é😀\"\n}\n".getBytes(StandardCharsets.UTF_8);

    assertArrayEquals(expected, formatted.bytes());

    var again =
        (CanonicalText)
            assertInstanceOf(Outcome.Done.class, Formatter.format("f.ae", formatted.bytes()))
                .value();
    assertArrayEquals(expected, again.bytes());
  }

  @Test
  void aBlockOrMemberNeedsLayoutBeforeTheNext() {
    // Columns: the `c` of the second block is 7, the `n` of the second member is 12.
    assertEquals("unexpected_character 1:7", refused("a b {}c d {}"));
    assertEquals("unexpected_character 1:12", refused("a b { m = 1n = 2 }"));
  }

  @Test
  void aStringEscapesOnlyAQuoteAndABackslash() {
    assertEquals("a b {\n  m = \"\\\"\\\\\"\n}\n", canonical("a b { m = \"\\\"\\\\\" }"));
    assertEquals("unexpected_character 1:13", refused("a b { m = \"\\n\" }"));
  }

  @Test
  void aStringHoldsNoTabAndACommentHoldsOne() {
    assertEquals("unexpected_character 1:12", refused("a b { m = \"\t\" }"));
    assertEquals("# a\tb\n", canonical("# a\tb"));
  }

  @Test
  void aCommentHoldsNoDeleteCharacter() {
    assertEquals("unexpected_character 1:3", refused("# \u007f\n"));
  }

  @Test
  void aListTakesNoTrailingComma() {
    assertEquals("unexpected_character 1:14", refused("a b { m = [1,] }"));
  }

  @Test
  void nestedListsKeepTheirShapeAndRejectDeeperValues() {
    String formatted = canonical("a b { m = [ [ 1,-2,3 ],[],\"x\" ] }");
    assertEquals("a b {\n  m = [[1, -2, 3], [], \"x\"]\n}\n", formatted);
    assertEquals(formatted, canonical(formatted));
    assertEquals("unexpected_character 1:13", refused("a b { m = [[[1]]] }"));
    assertEquals("unexpected_character 1:13", refused("a b { m = [[{}]] }"));
    assertEquals("integer_out_of_range 1:13", refused("a b { m = [[9223372036854775808]] }"));
  }

  @Test
  void zeroHasNoSign() {
    assertEquals("a b {\n  m = 0\n}\n", canonical("a b { m = 0 }"));
    // A minus sign and a zero start only a decimal such as -0.5, so the file stops being the start
    // of a sentence at the character after the zero.
    assertEquals("unexpected_character 1:13", refused("a b { m = -0 }"));
    assertEquals("unexpected_character 1:15", refused("a b { m = -0.0 }"));
  }

  @Test
  void aThreeByteSequenceStartsAboveTheOverlongRange() {
    byte[] overlong = {(byte) 0xE0, (byte) 0x80, (byte) 0x80};
    byte[] lowest = {'#', ' ', (byte) 0xE0, (byte) 0xA0, (byte) 0x80};

    assertEquals("invalid_encoding 1:1", refused(overlong));
    assertEquals("# \u0800\n", canonical(new String(lowest, StandardCharsets.UTF_8)));
  }

  @Test
  void aFourByteSequenceStartsAboveTheOverlongRange() {
    byte[] overlong = {(byte) 0xF0, (byte) 0x80, (byte) 0x80, (byte) 0x80};
    byte[] lowest = {'#', ' ', (byte) 0xF0, (byte) 0x90, (byte) 0x80, (byte) 0x80};

    assertEquals("invalid_encoding 1:1", refused(overlong));
    assertEquals("# \ud800\udc00\n", canonical(new String(lowest, StandardCharsets.UTF_8)));
  }

  @Test
  void everyByteAfterTheSecondMustBeAContinuation() {
    byte[] source = {(byte) 0xE2, (byte) 0x82, 'A'};

    assertEquals("invalid_encoding 1:1", refused(source));
  }

  @Test
  void aBadSequenceAfterACommentStartIsPlacedAtItsFirstByte() {
    // Each input is "# " and then the bytes, so the sequence starts at column 3.
    byte[] notAContinuation = {'#', ' ', (byte) 0xC3, 'A'};
    byte[] overlongTwoByte = {'#', ' ', (byte) 0xC1, (byte) 0x81};
    byte[] belowE0Floor = {'#', ' ', (byte) 0xE0, (byte) 0x9F, (byte) 0xBF};
    byte[] belowF0Floor = {'#', ' ', (byte) 0xF0, (byte) 0x8F, (byte) 0xBF, (byte) 0xBD};
    byte[] badFourthByte = {'#', ' ', (byte) 0xF0, (byte) 0x9F, (byte) 0x98, 'A'};

    assertEquals("invalid_encoding 1:3", refused(notAContinuation));
    assertEquals("invalid_encoding 1:3", refused(overlongTwoByte));
    assertEquals("invalid_encoding 1:3", refused(belowE0Floor));
    assertEquals("invalid_encoding 1:3", refused(belowF0Floor));
    assertEquals("invalid_encoding 1:3", refused(badFourthByte));
  }

  @Test
  void aFileWithNoBlocksAndNoCommentsIsEmpty() {
    assertEquals("", canonical(" \n\t\n"));
  }

  @Test
  void aCommentAtTheEndOfTheFileGetsALineFeedAndLosesTrailingBlanks() {
    assertEquals("# end\n", canonical("# end \t"));
  }

  @Test
  void aBlankLineSeparatesABlockFromAFollowingComment() {
    assertEquals("a b {}\n\n# c\n", canonical("a b {}# c"));
  }

  @Test
  void anEmptyRecordAndAnEmptyListAreWrittenCompactly() {
    assertEquals("a b {\n  m = {}\n  n = []\n}\n", canonical("a b { m = { } n = [ ] }"));
  }

  @Test
  void aCarriageReturnThatNoLineFeedFollowsFailsAtTheNextCodePoint() {
    assertEquals("unexpected_character 1:7", refused("a b {\r}"));
    assertEquals("unexpected_end 1:7", refused("a b {\r"));
  }

  @Test
  void aCarriageReturnIsAColumnOfItsOwn() {
    assertEquals("unexpected_character 2:3", refused("a b {\r\n}\r\r\n"));
  }

  @Test
  void aColumnCountsCodePointsNotUtf16Units() {
    assertEquals("unexpected_character 1:14", refused("a b { m = \"😀\"x }"));
  }

  @Test
  void aLeadingZeroFailsAtTheSecondDigit() {
    assertEquals("unexpected_character 1:12", refused("a b { m = 01 }"));
  }

  @Test
  void theEndsOfTheSigned64BitRangeAreAccepted() {
    String edges = "a b { m = [-9223372036854775808, 9223372036854775807] }";

    assertEquals("a b {\n  m = [-9223372036854775808, 9223372036854775807]\n}\n", canonical(edges));
    assertEquals("integer_out_of_range 1:11", refused("a b { m = 9223372036854775808 }"));
    assertEquals("integer_out_of_range 1:11", refused("a b { m = -9223372036854775809 }"));
  }

  @Test
  void invalidUtf8IsPlacedAtTheFirstByteOfTheBadSequence() {
    byte[] overlong = {'a', ' ', (byte) 0xC0, (byte) 0x80};
    byte[] surrogate = {'a', (byte) 0xED, (byte) 0xA0, (byte) 0x80};
    byte[] truncated = {'a', '\n', (byte) 0xE2, (byte) 0x82};
    byte[] aboveRange = {(byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80};

    assertEquals("invalid_encoding 1:3", refused(overlong));
    assertEquals("invalid_encoding 1:2", refused(surrogate));
    assertEquals("invalid_encoding 2:1", refused(truncated));
    assertEquals("invalid_encoding 1:1", refused(aboveRange));
  }

  @Test
  void aFileWithASyntaxFindingGetsOnlyThatFinding() {
    byte[] prefix = "a b { m = 9223372036854775808 } ".getBytes(StandardCharsets.UTF_8);
    byte[] source = java.util.Arrays.copyOf(prefix, prefix.length + 1);
    source[prefix.length] = (byte) 0xFF;

    assertEquals("invalid_encoding 1:33", refused(source));
    assertEquals("unexpected_end 1:30", refused("a b { m = 9223372036854775808"));
  }

  @Test
  void aSectionKeepsOneRowToALineInAKit() {
    String source = "section deck { rows = [\"ab\", \"cd\"] other = [\"ab\"] }";

    assertEquals(
        "section deck {\n  rows = [\n    \"ab\",\n    \"cd\"\n  ]\n  other = [\"ab\"]\n}\n",
        formatted("data/deck.aekit", source));
    assertEquals(
        "section deck {\n  rows = [\"ab\", \"cd\"]\n  other = [\"ab\"]\n}\n",
        formatted("deck.ae", source));
  }

  @Test
  void onlyTheRowsMemberOfASectionKeepsOneRowToALine() {
    assertEquals(
        "kit k {\n  rows = [\"ab\"]\n}\n", formatted("k.aekit", "kit k { rows = [\"ab\"] }"));
    assertEquals(
        "section s {\n  deep = { rows = [\"ab\"] }\n}\n",
        formatted("k.aekit", "section s { deep = { rows = [\"ab\"] } }"));
    assertEquals("section s {\n  rows = []\n}\n", formatted("k.aekit", "section s { rows = [] }"));
    // A nested record that takes several lines is still no section.
    assertEquals(
        "section s {\n  deep = {\n    # c\n    rows = [\"ab\", \"cd\"]\n  }\n}\n",
        formatted("k.aekit", "section s { deep = { # c\nrows = [\"ab\",\"cd\"] } }"));
  }

  @Test
  void aKitWithANumberOutOfRangeHasACanonicalFormAndADesignFileHasNone() {
    String source = "a b {m=9223372036854775808}";

    assertEquals("a b {\n  m = 9223372036854775808\n}\n", formatted("k.aekit", source));
    assertEquals("integer_out_of_range 1:8", refused(source));
  }

  private static String formatted(String path, String source) {
    var outcome = Formatter.format(path, source.getBytes(StandardCharsets.UTF_8));
    return ((CanonicalText) assertInstanceOf(Outcome.Done.class, outcome).value()).text();
  }

  @Test
  void formattingTwiceChangesNothing() {
    String once = canonical("a b {m={n=[1,2]}\n# c\n o = \"x\"}\n\n\nc d {}");

    assertEquals(once, canonical(once));
  }
}
