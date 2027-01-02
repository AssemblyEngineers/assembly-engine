package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Checks the wording and placement of real syntax findings and their editor explanations.
class SyntaxMessagesConformanceTest {
  private static final String DESIGN = "grade.ae";
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "syntax-messages", "cases.txt");
  private static final Path NAMED_CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "syntax-brace-names", "cases.txt");

  @TestFactory
  Stream<DynamicTest> syntaxMessages() throws IOException {
    List<String> cases = Files.readAllLines(CASES, StandardCharsets.UTF_8);
    assertFalse(cases.isEmpty(), "no syntax message cases");

    return cases.stream()
        .map(row -> row.split("\t", -1))
        .map(fields -> dynamicTest(fields[1] + ": " + fields[2], () -> checkCase(fields)));
  }

  @TestFactory
  Stream<DynamicTest> closingBraceNames() throws IOException {
    List<String> cases = Files.readAllLines(NAMED_CASES, StandardCharsets.UTF_8);
    assertFalse(cases.isEmpty(), "no closing brace name cases");

    return cases.stream()
        .map(row -> row.split("\t", -1))
        .map(fields -> dynamicTest(fields[1] + ": " + fields[2], () -> checkCase(fields)));
  }

  private static void checkCase(String[] fields) {
    String source = fields[2].replace("\\n", "\n").replace("^", "");
    byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
    Finding finding = parse(bytes);
    var at = assertInstanceOf(Place.Position.class, finding.place());

    assertEquals(
        fields[3],
        finding.code().text()
            + " "
            + finding.cause().text()
            + " "
            + at.path()
            + " "
            + at.line()
            + ":"
            + at.column());
    assertEquals(fields[4], finding.message());
    String summary =
        switch (fields[1]) {
          case "empty-record", "bare-member", "after-comma" ->
              "`grade.ae` ends before `cells grade` is closed: the `{` on line 1 has no matching `}`.";
          default -> fields[4];
        };
    assertEquals(summary, explain(bytes, finding).summary());
  }

  @Test
  void punctuationThatReplacesASeparatorKeepsItsExistingExplanationAndFix() {
    byte[] bytes = "cells grade { area: 1 }".getBytes(StandardCharsets.UTF_8);
    Finding finding = parse(bytes);
    Explanation explanation = explain(bytes, finding);

    assertEquals(
        "The file cannot be read as the .ae language: unexpected_character.", finding.message());
    assertEquals(
        "Members are written with `=`, so `area:` should be `area =`.", explanation.summary());
    assertTrue(explanation.fixes().getFirst().preferred());
  }

  @Test
  void unexpectedListBracketAfterAHeaderKeepsItsDiagnostic() {
    assertUnexpectedCharacter("cells grade [", new Place.Position(DESIGN, 1, 13));
  }

  @Test
  void aSecondListItemWithoutACommaKeepsItsDiagnostic() {
    assertUnexpectedCharacter("cells grade { area = [1 2] }", new Place.Position(DESIGN, 1, 25));
  }

  @Test
  void aMemberAfterAnOpenListPointsBackToTheList() {
    String summary = "The list that starts on line 2 has no closing `]`.";
    assertUnclosedList(
        "cells grade {\n  min = [0, 0, 0\n  max = [4, 0, 4]\n}",
        summary,
        "Add the missing `]` before `max`.",
        "2:9");
    assertUnclosedList(
        "cells grade {\n  min = [0, 0, 0\n  max = [4, 0, 4\n}",
        summary,
        "Add the missing `]` before `max`.",
        "2:9");
    assertUnclosedList(
        "cells grade {\n  min = [0, 0, 0, # corner\n  max = [4, 0, 4]\n}",
        summary,
        "Replace the `,` before `max` with `]`.",
        "2:9");
    assertUnclosedList(
        "cells grade {\n  rows = [{ area = 1 },\n  max = 4\n}",
        summary,
        "Replace the `,` before `max` with `]`.",
        "2:10");
    assertUnclosedList(
        "cells grade {\n  rows = [{ sides = [1, 2\n    area = 1 }, { area = 2 }]\n}",
        summary,
        "Add the missing `]` before `area`.",
        "2:21");
  }

  @Test
  void aListInsideAListMarksEveryOpenBracket() {
    assertUnclosedList(
        "cells grade {\n  points = [[0, 1], [2, 3]\n  area = 1\n}",
        "The list that starts on line 2 has no closing `]`.",
        "Add the missing `]` before `area`.",
        "2:12");
    assertUnclosedList(
        "cells grade {\n  points = [[0, 1], [2, 3\n  area = 1\n}",
        "The list that starts on line 2 has no closing `]`.",
        "Add the missing `]]` before `area`.",
        "2:12",
        "2:21");
    assertUnclosedList(
        "cells grade {\n  points = [[0, 1],\n    [2, 3\n  area = 1\n}",
        "The list that starts on line 2 has no closing `]`.",
        "Add the missing `]]` before `area`.",
        "2:12",
        "3:5");
  }

  @Test
  void aBlockAfterAnOpenListPointsBackToTheList() {
    String summary = "The list that starts on line 2 has no closing `]`.";
    assertUnclosedList(
        "cells grade {\n  min = [0, 0, 0\n  pulse high { area = 1 }\n}",
        summary,
        "Add the missing `]` before `pulse`.",
        "2:9");
    assertUnclosedList(
        "cells grade {\n  min = [0, 0, 0,\n  pulse high { area = 1 }\n}",
        summary,
        "Replace the `,` before `pulse` with `]`.",
        "2:9");
  }

  @Test
  void aBraceAfterAnOpenListPointsBackToTheList() {
    assertUnclosedList(
        "cells grade {\n  area = [1, 2\n}",
        "Expected `]` to close the list.",
        "Add the missing `]` before `}`.",
        "2:10");
    assertUnclosedList(
        "cells grade {\n  area = [1, 2,\n}",
        "The list that starts on line 2 has no closing `]`.",
        "Replace the `,` before `}` with `]`.",
        "2:10");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "cells grade { area = [1, , 2] }",
        "cells grade { area = [1, , 2\n  max = 4 }",
        "cells grade { rows = [max = 4] }",
        "cells grade { rows = [\n  max = 4\n] }",
        "cells grade { rows = [{ area = 1 }, area = 2 }, { area = 3 }] }",
        "cells grade { rows = [{ area = 1 }, }] }",
        "cells grade { rows = [{ sides = [{ x = 1 }, x = 2 }] }, { area = 3 }] }",
        "cells grade { rows = [{ sides = [ x = 1 }, { x = 2 }] }, { area = 3 }] }",
        "cells grade {\n  box = [\n    min = [0, 0]\n    max = [1, 1]\n  }\n  area = 1\n}",
        "cells grade {\n  points = [[0, 1], [2, 3 # last\n  area = 1\n}",
        "cells grade {\n  min = [0, 0, -\n  max = 4\n}",
        "cells grade {\n  names = [north, south\n  pulse { area = 1 }\n}",
        "cells grade {\n  names = [north\n  pulse { area = 1 }\n}",
        "cells grade {\n  min = [0, 0, 0\n  pulse high\n  area = 1\n}",
        "cells grade {\n  min = [0, 0, 0\n  pulse 4 { area = 1 }\n}"
      })
  void anotherMistakeInsideAListIsNotAMissingBracket(String source) {
    byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
    Explanation explanation = explain(bytes, parse(bytes));

    assertTrue(explanation.summary().contains(" cannot appear here after "), explanation::summary);
    assertTrue(explanation.related().isEmpty());
  }

  @Test
  void twoAdjacentListItemsNeedACommaInsteadOfAClosingBracket() {
    byte[] bytes = "cells grade { area = [1 2] }".getBytes(StandardCharsets.UTF_8);
    var explanation = explain(bytes, parse(bytes));
    assertEquals("List items need a comma between them.", explanation.summary());
    var edit = explanation.fixes().getFirst().edits().getFirst();
    assertEquals(",", edit.text());
    assertEquals(23, edit.range().start());
    assertEquals(edit.range().start(), edit.range().end());
    assertTrue(explanation.related().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "cells grade {\n  min = [0, 0, 0}\n  max = [4, 0, 4]\n}",
        "cells grade {\n  rows = [{ area = 1 }, { area = 2 }}\n}"
      })
  void aBraceTypedForTheBracketGetsNoAdviceThatKeepsIt(String source) {
    byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
    Explanation explanation = explain(bytes, parse(bytes));

    assertEquals("Expected `]` to close the list.", explanation.summary());
    var edit = explanation.fixes().getFirst().edits().getFirst();
    assertEquals("]", edit.text());
    assertEquals(source.lastIndexOf('}', source.lastIndexOf('}') - 1), edit.range().start());
    assertEquals(edit.range().start() + 1, edit.range().end());
    assertTrue(explanation.related().isEmpty());
  }

  /// Checks an explanation that leaves the finding itself as the grammar places it.
  ///
  /// @param brackets the line and column of each bracket the explanation marks
  private static void assertUnclosedList(
      String source, String summary, String step, String... brackets) {
    byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
    Finding finding = parse(bytes);
    Explanation explanation = explain(bytes, finding);

    assertEquals(Cause.UNEXPECTED_CHARACTER, finding.cause());
    assertEquals(summary, explanation.summary());
    assertEquals(List.of(step), explanation.steps().stream().map(Explanation.Step::text).toList());
    assertTrue(explanation.fixes().isEmpty());
    assertTrue(
        explanation.facts().contains(new Explanation.Fact("open_line", "2")),
        explanation.facts().toString());
    assertEquals(
        List.of(brackets),
        explanation.related().stream()
            .map(related -> position(source, related.range().start()))
            .toList());
    explanation
        .related()
        .forEach(related -> assertEquals("This `[` is never closed.", related.message()));
  }

  private static String position(String source, int offset) {
    String before = source.substring(0, offset);
    long line = before.chars().filter(character -> character == '\n').count() + 1;
    return line + ":" + (offset - before.lastIndexOf('\n'));
  }

  @ParameterizedTest
  @ValueSource(strings = {"\n", "\r\n"})
  void unclosedStringAtLineBreak(String lineBreak) {
    String source =
        String.join(lineBreak, "cells grade {", "  block = \"minecraft:spruce_planks", "}");
    assertClosingQuote(source, Cause.UNEXPECTED_CHARACTER, new Place.Position(DESIGN, 2, 35));
  }

  @Test
  void unclosedListStringAtEndOfFileAfterAnEscapedQuote() {
    assertClosingQuote(
        "cells grade { area = [\"grass\\\"",
        Cause.UNEXPECTED_END,
        new Place.Position(DESIGN, 1, 31));
  }

  @Test
  void closedStringWithEscapesStillNeedsAClosingBracket() {
    assertEndOfFile(
        "cells grade { area = [\"grass\\\"\\\\\"", 1, 34, "Expected `]` to close the list.");
  }

  @Test
  void quoteInCommentStillNeedsAClosingBrace() {
    assertEndOfFile("cells grade { area = 1\n  # \"grass", 2, 11, "Expected `}` to close `grade`.");
  }

  @ParameterizedTest
  @ValueSource(strings = {"q", "\n", "\r\n"})
  void invalidEscapeTakesPrecedenceOverMissingQuote(String afterBackslash) {
    assertUnexpectedCharacter(
        "cells grade { area = \"grass\\" + afterBackslash, new Place.Position(DESIGN, 1, 29));
  }

  @Test
  void unfinishedEscapeAtEndOfFileKeepsItsDiagnostic() {
    assertEndOfFile(
        "cells grade { area = \"grass\\",
        1,
        29,
        "The file cannot be read as the .ae language: unexpected_end.",
        "`grade.ae` ends before `cells grade` is closed: the `{` on line 1 has no matching `}`.");
  }

  @Test
  void bareCarriageReturnIsNotALineBreak() {
    assertUnexpectedCharacter("cells grade { area = \"grass\r", new Place.Position(DESIGN, 1, 28));
  }

  private static void assertClosingQuote(String source, Cause cause, Place.Position place) {
    byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
    Finding finding = parse(bytes);
    Explanation explanation = explain(bytes, finding);

    assertEquals(Code.SYNTAX, finding.code());
    assertEquals(cause, finding.cause());
    assertEquals(place, finding.place());
    assertEquals("Expected a closing double quote.", finding.message());
    assertEquals(finding.message(), explanation.summary());
    assertEquals(
        List.of("Add a double quote where the value should end on this line."),
        explanation.steps().stream().map(Explanation.Step::text).toList());
    assertTrue(explanation.related().isEmpty());
    assertTrue(explanation.fixes().isEmpty());
  }

  private static void assertEndOfFile(String source, int line, int column, String message) {
    assertEndOfFile(source, line, column, message, message);
  }

  private static void assertEndOfFile(
      String source, int line, int column, String message, String summary) {
    byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
    Finding finding = parse(bytes);

    assertEquals(Cause.UNEXPECTED_END, finding.cause());
    assertEquals(new Place.Position(DESIGN, line, column), finding.place());
    assertEquals(message, finding.message());
    assertEquals(summary, explain(bytes, finding).summary());
  }

  private static void assertUnexpectedCharacter(String source, Place.Position place) {
    Finding finding = parse(source.getBytes(StandardCharsets.UTF_8));

    assertEquals(Cause.UNEXPECTED_CHARACTER, finding.cause());
    assertEquals(place, finding.place());
    assertEquals(
        "The file cannot be read as the .ae language: unexpected_character.", finding.message());
  }

  private static Finding parse(byte[] bytes) {
    var refused = assertInstanceOf(Outcome.Refused.class, SourceReader.read(DESIGN, bytes));
    assertEquals(1, refused.findings().size());
    return (Finding) refused.findings().getFirst();
  }

  private static Explanation explain(byte[] bytes, Finding finding) {
    var source = new EditorResult.Source(bytes);
    var status =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    var result =
        new EditorResult(
            List.of(new EditorResult.Diagnostic(finding, Finding.Standing.ERROR)),
            Map.of(DESIGN, source),
            List.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            status);
    return new Explainer(result).explainAll().getFirst();
  }
}
