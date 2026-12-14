package org.assemblyengine.engine.language.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/// Pins the lists of the language grammar: a list of records, comments among the items, and the
/// canonical form of both, beside the lists of scalars.
class ListShapesTest {
  private static SourceText source(String text) {
    var decoded = Utf8.decode("design.ae", text.getBytes(StandardCharsets.UTF_8));
    return assertInstanceOf(Utf8.Decoded.Valid.class, decoded).source();
  }

  private static String canonical(String text) {
    var matched = assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(text)));
    return Canonical.of(matched.tree());
  }

  private static int failure(String text) {
    return assertInstanceOf(Parser.Result.Failed.class, Parser.parse(source(text))).offset();
  }

  @Test
  void aListOfRecordsIsWrittenOnLinesWithEachShortRecordOnOne() {
    assertEquals(
        """
        route r {
          rows = [
            { from = 1 to = 2 },
            {}
          ]
        }
        """,
        canonical("route r { rows = [{ from = 1 to = 2 }, {}] }"));
  }

  @Test
  void aCommentStandsAfterTheCommaOfTheItemItFollowsAndOnALineOfItsOwn() {
    assertEquals(
        """
        route r {
          v = [
            # first
            1,
            # second
            2,
            3
            # last
          ]
        }
        """,
        canonical("route r { v = [ # first\n 1 # second\n , 2, 3 # last\n ] }"));
  }

  @Test
  void anEmptyListWithACommentTakesThreeLines() {
    assertEquals(
        "route r {\n  v = [\n    # nothing yet\n  ]\n}\n",
        canonical("route r { v = [ # nothing yet\n ] }"));
  }

  @Test
  void aListWithNeitherARecordNorACommentStaysOnALine() {
    assertEquals(
        "route r {\n  v = [[1, 2], [3]]\n  w = []\n}\n",
        canonical("route r { v = [ [1,2] , [3] ] w = [ ] }"));
  }

  @Test
  void canonicalFormOfCanonicalFormIsItself() {
    String once = canonical("route r { rows = [ # a\n {from=1}, # b\n {} ] v = [1, # c\n 2] }");

    assertEquals(once, canonical(once));
  }

  @Test
  void aListHoldsScalarsAndListsOrRecordsAndIsRefusedAtTheItemThatDiffers() {
    String scalarThenRecord = "route r { v = [1, {}] }";
    String recordThenScalar = "route r { v = [{}, 1] }";
    String inner = "route r { v = [[{}]] }";

    assertEquals(scalarThenRecord.indexOf('{', 15), failure(scalarThenRecord));
    assertEquals(recordThenScalar.indexOf("1]"), failure(recordThenScalar));
    assertEquals(inner.indexOf("{}"), failure(inner));
  }

  @Test
  void aListInsideAListHoldsNoComment() {
    String text = "route r { v = [[1, # x\n 2]] }";

    assertEquals(text.indexOf('#'), failure(text));
  }

  @Test
  void aRecordAndACommentInAListAreInTheLanguage() {
    for (String text :
        new String[] {
          "route r { v = [{}] }", "route r { v = [1, # x\n 2] }", "route r { v = [ # x\n ] }"
        }) {
      assertInstanceOf(Parser.Result.Matched.class, Parser.parse(source(text)), text);
    }
  }

  @Test
  void aFileWithNoRecordAndNoCommentInAListIsWrittenAsItWasBefore() {
    String text = "# c\nroute r { a = 1 v = [ [1,2], \"x\" ] w = { min = [0,0,0] } }\n";

    assertEquals(
        "# c\nroute r {\n  a = 1\n  v = [[1, 2], \"x\"]\n  w = { min = [0, 0, 0] }\n}\n",
        canonical(text));
  }

  @Test
  void aTrailingCommaAndALoneCommaAreStillRefused() {
    String trailing = "route r { v = [{},] }";
    String lone = "route r { v = [,] }";

    assertEquals(trailing.indexOf(']'), failure(trailing));
    assertEquals(lone.indexOf(','), failure(lone));
  }
}
