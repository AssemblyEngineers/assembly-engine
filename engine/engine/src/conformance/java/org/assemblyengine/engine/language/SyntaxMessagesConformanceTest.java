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
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.Explanation;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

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
