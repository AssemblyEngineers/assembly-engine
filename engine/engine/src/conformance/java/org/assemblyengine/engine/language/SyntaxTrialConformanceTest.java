package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery.Range;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Check each offered syntax edit on its own copy of the broken design, regardless of preference.
class SyntaxTrialConformanceTest {
  private static final String DESIGN = "main/notes.ae";
  private static final Path ROOT = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final int BLOCK_BYTES = 64 * 1024;
  private static final Set<String> DROPPED = Set.of("{", "}", "[", "]", "(", ")", ",");

  /// The strict reader must reject the slip before the editor can offer a repair.
  private static Explanation explain(String broken) {
    byte[] bytes = broken.getBytes(UTF_8);
    var refused = assertInstanceOf(Outcome.Refused.class, SourceReader.readDesign(DESIGN, bytes));
    var finding = assertInstanceOf(Finding.class, refused.findings().getFirst());
    assertEquals(Code.SYNTAX, finding.code());
    return context(bytes).explain(finding);
  }

  /// Supply the exact captured bytes to the same explainer used by the terminal.
  private static FindingContext context(byte[] bytes) {
    return new FindingContext(FindingContext.sources(Map.of(DESIGN, bytes)));
  }

  /// Interpret all ranges against the unedited source, in code points even after a non-BMP mark.
  private static String apply(String broken, Explanation.Fix fix) {
    var edited = new StringBuilder();
    int cursor = 0;
    for (var edit : fix.edits()) {
      Range range = edit.range();
      assertEquals(DESIGN, range.path());
      int start = broken.offsetByCodePoints(0, range.start());
      int end = broken.offsetByCodePoints(0, range.end());
      assertTrue(cursor <= start && start <= end, range::toString);
      edited.append(broken, cursor, start).append(edit.text());
      cursor = end;
    }
    return edited.append(broken, cursor, broken.length()).toString();
  }

  /// Canonical form compares the parsed structure. Exact tokens also guard against a rewrite
  /// that normalization could hide, including changes to number spellings or comments.
  private record Reading(String tree, List<Token> tokens) {
    /// Ignore only the offsets moved by the edit.
    static Reading of(Parsed parsed) {
      var tokens =
          Tokens.scan(parsed.source()).stream()
              .map(token -> new Token(token.kind(), 0, 0, token.spelling()))
              .toList();
      return new Reading(Canonical.of(parsed.tree()), tokens);
    }
  }

  /// A readable result can still lose an entry, change a comment or change the value's type.
  @Test
  void aReadableButDifferentDesignIsNotARepair() {
    String original = "bell dawn { notes = [1] # once\n}";
    Reading expected = Reading.of(parse(original));
    assertNotEquals(expected, Reading.of(parse(original.replace("[1]", "1"))));
    assertNotEquals(expected, Reading.of(parse(original.replace("once", "twice"))));
    assertEquals(expected, Reading.of(parse(original.replace(" = ", "  =  "))));
  }

  /// Read the complete design, including the number checks.
  private static Parsed parse(String source) {
    var result = SourceReader.readDesign(DESIGN, source.getBytes(UTF_8));
    return (Parsed) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
  }

  /// Drop actual punctuation, never a character inside a string or a comment. Keep the comparison
  /// independent of how many of the slips happen to have a single defensible reading.
  @Test
  void everyOfferedRepairRestoresTheOriginalReading(TestReporter report) throws IOException {
    int correct = 0;
    int withheld = 0;
    var wrong = new ArrayList<String>();
    for (String file :
        List.of(
            "syntax-trials/notes.ae",
            "templates/format/formatted.txt",
            "templates/positions/written.txt",
            "templates/nested/written.txt")) {
      String source = Canonical.of(parse(Files.readString(ROOT.resolve(file), UTF_8)).tree());
      Parsed original = parse(source);
      Reading expected = Reading.of(original);
      for (Token token : Tokens.scan(original.source())) {
        if (!DROPPED.contains(token.spelling())) continue;
        int start = source.offsetByCodePoints(0, token.start());
        int end = source.offsetByCodePoints(0, token.end());
        String broken = source.substring(0, start) + source.substring(end);
        var fixes = explain(broken).fixes();
        if (fixes.isEmpty()) withheld++;
        for (var fix : fixes) {
          var result = SourceReader.readDesign(DESIGN, apply(broken, fix).getBytes(UTF_8));
          if (result instanceof Outcome.Done<Parsed>(var actual)
              && expected.equals(Reading.of(actual))) {
            correct++;
          } else {
            wrong.add(file + " at " + token + ": " + fix);
          }
        }
      }
    }
    report.publishEntry(
        Map.of(
            "correct", Integer.toString(correct),
            "wrong", Integer.toString(wrong.size()),
            "withheld", Integer.toString(withheld)));
    assertTrue(wrong.isEmpty(), wrong::toString);
    assertTrue(correct > 0);
    assertTrue(withheld > 0);
  }

  /// A local repair must not depend on a successful read of a later declaration.
  @ParameterizedTest
  @ValueSource(
      strings = {
        "bell dawn { pitch = 2, # first\r\n  shade = \"blue\" }",
        "bell dawn { pitch : 2 }",
        "bell dawn { notes = [1 2, 3] }",
        "chime dawn { beats = [{ key = high, { key = low }] }"
      })
  void anIndependentLaterFailureDoesNotSuppressTheFirstEdit(String block) {
    String first = "# 🔔, ]\r\n" + block;
    String later = "\r\nbell dusk { pitch = }";
    var fixes = explain(first + later).fixes();
    assertEquals(1, fixes.size());
    assertEquals(
        Optional.of(block.contains(" : ") ? "certain" : "likely"), fixes.getFirst().sure());
    String edited = apply(first + later, fixes.getFirst());
    assertTrue(edited.endsWith(later));
    String repaired = edited.substring(0, edited.length() - later.length());
    String expected =
        first
            .replace("2, # first", "2 # first")
            .replace("pitch : 2", "pitch = 2")
            .replace("[1 2, 3]", "[1, 2, 3]")
            .replace("high, {", "high }, {");
    assertEquals(Reading.of(parse(expected)), Reading.of(parse(repaired)));
    var result = SourceReader.readDesign(DESIGN, edited.getBytes(UTF_8));
    assertInstanceOf(Outcome.Refused.class, result);
  }

  @Test
  void aColonRepairReplacesOnlyTheSeparatorEvenAfterUnicodeAndLayout() {
    String text = "# 🔔\r\nbell dawn { pitch  :  2 }";
    var fix = explain(text).fixes().getFirst();
    int colon = text.codePointCount(0, text.indexOf(':'));
    assertEquals(
        List.of(new Explanation.Edit(new Range(DESIGN, colon, colon + 1), "=")), fix.edits());
    assertEquals(Optional.of("certain"), fix.sure());
    assertEquals(text.replace(":", "="), apply(text, fix));
  }

  @Test
  void aMistypedClosingBracketCanBeReplacedWithoutChangingTheNextMember() {
    String text = "bell dawn { notes = [1, 2} shade = \"blue\" }";
    var fix = explain(text).fixes().getFirst();
    assertEquals(Optional.of("likely"), fix.sure());
    assertEquals(text.replace("2}", "2]"), apply(text, fix));
  }

  @Test
  void theLastItemOfACompactListCanBeClosedBeforeTheOuterBrace() {
    String text = "bell dawn { notes = [1, 2 }";
    var fix = explain(text).fixes().getFirst();
    assertEquals(Optional.of("likely"), fix.sure());
    assertEquals("bell dawn { notes = [1, 2] }", apply(text, fix));
  }

  /// The same punctuation can have more than one meaning. No trial may supply an absent value,
  /// absorb a neighbor or leave another failure in the same block.
  @ParameterizedTest
  @ValueSource(
      strings = {
        "bell dawn { notes = [1 }",
        "bell dawn { notes = [1, ] }",
        "bell dawn { pitch : }",
        "bell dawn { pitch : 2 shade : \"blue\" }",
        "bell dawn { pitch : 9223372036854775808 }",
        "chime dawn { pulse west { count = 2 }"
      })
  void anUnprovenRepairStaysAdvice(String broken) {
    assertTrue(explain(broken).fixes().isEmpty());
  }

  /// A second or third member comma still means that the first comma is extra.
  @ParameterizedTest
  @ValueSource(ints = {2, 3})
  void repeatedMemberCommasKeepTheAdviceInBothRecords(int count) {
    String members = "level = 2,\n  width = 3,\n  " + (count == 3 ? "height = 4,\n  " : "");
    for (String block :
        List.of("bell dawn { " + members + "}", "chime dusk { beats = [{ " + members + "}] }")) {
      var explanation = explain(block);
      assertTrue(explanation.summary().contains("does not separate members"), explanation::summary);
      assertTrue(explanation.fixes().isEmpty());
    }
  }

  /// Fill a block to a byte boundary with a multibyte comment. A character count would admit
  /// both cases.
  private static String block(String member, int bytes) {
    String head = "bell dawn { " + member + " # 🔔";
    String tail = "\n}";
    int padding = bytes - (head + tail).getBytes(UTF_8).length;
    return head + "é".repeat(padding / 2) + " ".repeat(padding % 2) + tail;
  }

  /// A block at the limit is eligible. One more byte keeps the same diagnostic and no edit.
  @Test
  void aTrialCountsUtf8BytesAtTheBlockBoundary() {
    var at = explain(block("pitch : 2", BLOCK_BYTES));
    var over = explain(block("pitch : 2", BLOCK_BYTES + 1));
    assertEquals(at.finding(), over.finding());
    assertEquals(at.summary(), over.summary());
    assertEquals(1, at.fixes().size());
    assertTrue(over.fixes().isEmpty());
  }

  /// An inserted comma counts toward the edited block's limit even when the original fits.
  @Test
  void theReplacementCountsTowardTheBlockLimit() {
    String member = "notes = [1 2, 3]";
    assertEquals(1, explain(block(member, BLOCK_BYTES - 1)).fixes().size());
    assertTrue(explain(block(member, BLOCK_BYTES)).fixes().isEmpty());
  }

  /// All explanations in one capture share the file budget. One colon replacement per block
  /// exhausts it after sixteen full blocks.
  @Test
  void independentBlocksShareTheFileBudget() {
    String one = block("pitch : 2", BLOCK_BYTES);
    String source = (one + "\n").repeat(17);
    var context = context(source.getBytes(UTF_8));
    for (int index = 0; index < 17; index++) {
      var position = new Place.Position(DESIGN, 2 * index + 1, one.indexOf(':') + 1);
      var finding = new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_CHARACTER, position);
      var explanation = context.explain(finding);
      assertEquals(index < 16 ? 1 : 0, explanation.fixes().size(), position::toString);
      assertEquals(explanation, context.explain(finding));
    }
  }

  @Test
  void failedTrialsAlsoConsumeTheFileBudget() {
    String bad = block("pitch : 2 shade : 3", BLOCK_BYTES);
    String good = block("pitch : 2", BLOCK_BYTES);
    var context = context((bad + "\n").repeat(16).concat(good).getBytes(UTF_8));
    for (int index = 0; index < 17; index++) {
      var position = new Place.Position(DESIGN, 2 * index + 1, bad.indexOf(':') + 1);
      var finding = new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_CHARACTER, position);
      assertTrue(context.explain(finding).fixes().isEmpty());
    }
  }
}
