package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;

/// Exercise the display table and original code point ranges independently of a command's grammar.
class TerminalTextTest {
  @Test
  void escapesBeforeMeasuringTheMark() {
    var window = TerminalColumns.show("\t界😀a\u0301\u001b\u009b:", 8, 8);
    assertEquals("\\t界😀a\u0301\\u001b\\u009b:", window.text());
    assertEquals(19, window.offset());
    assertEquals(1, window.width());
    assertEquals(2, TerminalColumns.show("界", 2, 2).offset());
  }

  @Test
  void clipsAtBothEndsWithoutSplittingCharacters() {
    String line = "界".repeat(90) + "\t:" + "😀".repeat(90);
    var middle = TerminalColumns.show(line, 92, 92);
    assertTrue(middle.text().startsWith("..."));
    assertTrue(middle.text().endsWith("..."));
    assertEquals(
        middle.offset(),
        TerminalColumns.show(
                middle.text(), middle.text().codePointCount(0, middle.text().indexOf(':')) + 1, 1)
            .offset());
    for (int column : List.of(1, 92, 183)) {
      var window = TerminalColumns.show(line, column, column);
      assertTrue(window.offset() <= 120);
      assertTrue(
          TerminalColumns.show(window.text(), window.text().length() + 1, 1).offset() <= 120);
    }
  }

  @Test
  void rangesUseCapturedFilesAndOriginalLineEndings() {
    var context =
        new FindingContext(
            FindingContext.sources(
                Map.of(
                    "a.ae", "😀\r\n界x".getBytes(StandardCharsets.UTF_8),
                    "b.ae", ("\n".repeat(11) + "two").getBytes(StandardCharsets.UTF_8))));
    var finding =
        new Finding.Plain(
            Code.SYNTAX, Cause.UNEXPECTED_CHARACTER, new Place.Position("a.ae", 2, 2));
    var primary = new EditorQuery.Range("a.ae", 4, 5);
    var other = new EditorQuery.Range("b.ae", 11, 14);
    var fix =
        new Explanation.Fix(
            "Rename both",
            "Both names match.",
            List.of(new Explanation.Edit(primary, "z\n"), new Explanation.Edit(other, "")),
            true);
    var explanation =
        new Explanation(
            finding,
            Explanation.Category.SOURCE,
            "The names differ.",
            List.of(),
            List.of(),
            List.of(),
            Optional.of(new Explanation.Related(primary, "First name")),
            List.of(new Explanation.Related(other, "Other name")),
            List.of(fix),
            Optional.empty(),
            List.of());
    var explained =
        new TerminalFindings.Explained(context, explanation, "error", context.line("a.ae", 2));
    assertEquals("😀", context.line("a.ae", 1).orElseThrow());
    assertEquals(
        """
        error[AE1001]: The names differ.
         --> a.ae:2:2: First name
           |
         2 | 界x
           |   ^
         --> b.ae:12:1: Other name
           |
        12 | two
           | ---
          = help: Rename both
        """,
        new TerminalText().render(explained, Rendering.TEXT));
    String json =
        new String(CanonicalJson.write(TerminalJson.of(explained)), StandardCharsets.UTF_8);
    assertTrue(
        json.contains("\"end\":[2,3],\"path\":\"a.ae\",\"start\":[2,2],\"text\":\"z\\n\""), json);
    assertTrue(
        json.contains("\"end\":[12,4],\"path\":\"b.ae\",\"start\":[12,1],\"text\":\"\""), json);
  }

  @Test
  void deduplicatesDisplayedHelpAcrossCodesIncludingTheExample() {
    var renderer = new TerminalText();
    var syntax = new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_CHARACTER, Place.NONE);
    var member = new Finding.Named(Code.MEMBER, Cause.MISSING, Place.NONE, "rate");
    var first = new Explanation.Step("Write", Optional.of("rate = 3"));
    var other = new Explanation.Step("Write", Optional.of("rate = 4"));
    String initial = withHelp(renderer, syntax, List.of(first), List.of());
    assertTrue(initial.contains("  = help: Write rate = 3"));
    String repeated = withHelp(renderer, member, List.of(first), List.of());
    assertTrue(repeated.startsWith("error[AE2003]: "));
    assertFalse(repeated.contains("  = help: "));
    assertTrue(
        withHelp(renderer, member, List.of(other), List.of()).contains("  = help: Write rate = 4"));
  }

  @Test
  void anExampleOfSeveralLinesStandsUnderItsInstruction() {
    var step =
        new Explanation.Step(
            "Restore it\nhere.", Optional.of("site hall {\n\n  a = \"\u001b\"\n}\n"));
    String printed = withHelp(List.of(step), List.of());
    assertEquals(
        """
          = help: Restore it\\nhere.
                  site hall {

                    a = "\\u001b"
                  }
        """,
        printed.substring(printed.indexOf("  = help: ")));
  }

  @Test
  void theLimitIncludesTheExampleAndTheCompleteFixTitle() {
    String sixty = "word ".repeat(59) + "word";
    String pointer = "  = help: See ae explain AE1001 for the next step.\n";
    var step = new Explanation.Step(sixty, Optional.empty());
    var withExample = new Explanation.Step(sixty, Optional.of("sample"));
    var fix = new Explanation.Fix(sixty + " more", "Correct the word.", List.of(), false);
    assertTrue(withHelp(List.of(step), List.of()).endsWith("  = help: " + sixty + "\n"));
    assertTrue(withHelp(List.of(withExample), List.of()).endsWith(pointer));
    assertTrue(withHelp(List.of(), List.of(fix)).endsWith(pointer));
  }

  /// Exercise dynamic text after assembling the step and its example or choosing a fix.
  private static String withHelp(List<Explanation.Step> steps, List<Explanation.Fix> fixes) {
    var finding = new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_CHARACTER, Place.NONE);
    return withHelp(new TerminalText(), finding, steps, fixes);
  }

  private static String withHelp(
      TerminalText renderer,
      Finding finding,
      List<Explanation.Step> steps,
      List<Explanation.Fix> fixes) {
    var context = new FindingContext(FindingContext.sources(Map.of()));
    var explanation =
        new Explanation(
            finding,
            Explanation.Category.SOURCE,
            "A misplaced word.",
            List.of(),
            List.of(),
            steps,
            Optional.empty(),
            List.of(),
            fixes,
            Optional.empty(),
            List.of());
    return renderer.render(
        new TerminalFindings.Explained(context, explanation, "error", Optional.empty()),
        Rendering.TEXT);
  }

  @Test
  void shortAndFullEscapePathsAndMissingSource() {
    var terminal = new TerminalFindings();
    var finding =
        new Finding.Named(
            Code.CONFLICT, Cause.STRUCTURE, new Place.Position("x\n\u001b.ae", 3, 1), "a\rb");
    String shortForm = terminal.text(finding, Rendering.SHORT);
    assertEquals(1, shortForm.lines().count());
    assertTrue(shortForm.contains("x\\n\\u001b.ae:3:1"));
    assertTrue(shortForm.contains("a\\rb"));
    String full = terminal.text(finding, Rendering.TEXT);
    assertTrue(full.contains(" --> x\\n\\u001b.ae:3:1"));
    assertFalse(full.contains(" | "));
  }

  @Test
  void repeatableAcrossLocales() {
    Locale previous = Locale.getDefault();
    try {
      var finding = new Finding.Named(Code.SOLVE, Cause.INCOMPLETE_CAPTURE, Place.NONE, "tick");
      var terminal = new TerminalFindings();
      String expected = terminal.text(finding, Rendering.TEXT);
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      assertEquals(expected, new TerminalFindings().text(finding, Rendering.TEXT));
    } finally {
      Locale.setDefault(previous);
    }
  }
}
