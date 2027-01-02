package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery.Range;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;

/// A complete child cannot decide the status of the next header.
class RecoveryBoundaryTest {
  private static final String PATH = "main/notes.ae";
  private static final String TEXT =
      "chime dawn {\n  pulse west { count = 1 }\nbell bad { pitch : 2 }";

  private static DesignRecovery.Report read(String text) {
    return DesignRecovery.read(
        PATH,
        text.getBytes(UTF_8),
        (parent, child) -> parent.equals("chime") && child.equals("pulse"));
  }

  private static FindingContext context(String text) {
    return new FindingContext(FindingContext.sources(Map.of(PATH, text.getBytes(UTF_8))));
  }

  @Test
  void eachBlockOwnsItsFailureAndTheSecondBlockCanBeRepaired() {
    var report = read(TEXT);
    var findings = report.findings();
    assertEquals(2, findings.size());
    var first = findings.getFirst();
    assertEquals(Cause.UNEXPECTED_END, first.cause());
    assertEquals(new Place.Position(PATH, 1, 12), first.place());
    assertEquals("Expected `}` to close `dawn`.", first.message());
    assertEquals(new Place.Position(PATH, 3, 1), first.marks().getLast().range().start());
    assertEquals("west", report.unavailable().getFirst().nested().getFirst().name().text());
    var second = findings.getLast();
    assertEquals(Cause.UNEXPECTED_CHARACTER, second.cause());
    assertEquals(new Place.Position(PATH, 3, 18), second.place());
    var explanations = context(TEXT);
    assertTrue(explanations.explain(first).fixes().isEmpty());
    var fixes = explanations.explain(second).fixes();
    assertEquals(1, fixes.size());
    var fix = fixes.getFirst();
    assertEquals(Optional.of("certain"), fix.sure());
    int colon = TEXT.indexOf(':');
    assertEquals(
        List.of(new Explanation.Edit(new Range(PATH, colon, colon + 1), "=")), fix.edits());
  }

  @Test
  void anUnfinishedChildCannotClaimTheNextBlocksColon() {
    var text = TEXT.replace("count = 1 }", "count = 1");
    var report = read(text);
    assertEquals(2, report.findings().size());
    assertEquals(new Place.Position(PATH, 3, 1), report.findings().getFirst().place());
    assertEquals(new Place.Position(PATH, 3, 18), report.findings().getLast().place());
    assertTrue(context(text).explain(report.findings().getFirst()).fixes().isEmpty());
  }

  @Test
  void aDifferentCaptureCannotReuseTheChildDecision() {
    var failure = read(TEXT).findings().getLast();
    var changed = TEXT.replace("chime", "other");
    assertTrue(context(changed).explain(failure).fixes().isEmpty());
  }

  @Test
  void aSecondLegalChildStaysInTheFirstUnreadBlock() {
    var text = TEXT.replace("bell bad { pitch", "pulse bad { count");
    var report = read(text);
    assertEquals(1, report.findings().size());
    assertEquals(new Place.Position(PATH, 3, 19), report.findings().getFirst().place());
    assertTrue(context(text).explain(report.findings().getFirst()).fixes().isEmpty());
  }
}
