package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.syntax.Recovery;
import org.junit.jupiter.api.Test;

/// Recover independent design blocks without accepting a partially read file.
class DesignRecoveryTest {
  private static final String PATH = "main/design.ae";

  private static DesignRecovery.Report read(String text) {
    return DesignRecovery.read(
        PATH,
        text.getBytes(UTF_8),
        (parent, child) -> parent.equals("group") && child.equals("part"));
  }

  @Test
  void eachUnreadBodyKeepsOneFailureAndCompleteBlocksKeepTheirOffsets() {
    var text =
        """
        group bad {
          item : 1
          # group ghost { item : 3 }
          label = "🌙 \\" } group ghost {"
          part inner { value : 4 }
          item : 5
        }
        template group base(n) { item : $n }
        group main.good = base(n = 2)
        template ordinary { item = 3 }
        group broken { item = 1/0 }
        """
            .replace("\n", "\r\n");
    var report = read(text);
    var parsed = report.parsed().orElseThrow();
    assertEquals(
        List.of("main.good", "ordinary"),
        parsed.blocks().stream().map(block -> block.name().text()).toList());
    int start = text.indexOf("main.good");
    assertEquals(text.codePointCount(0, start), parsed.blocks().getFirst().name().offset());
    assertEquals(2, report.slips().size());
    assertEquals(3, report.findings().size());
    assertEquals(3, report.unavailable().size());
    assertEquals("inner", report.unavailable().getFirst().nested().getFirst().name().text());
    assertTrue(report.unavailable().get(1).identity().definition());
    assertTrue(
        Recovery.provenAt(parsed.source(), report.slips().getFirst().failure().offset())
            .isPresent());
    var strict =
        assertInstanceOf(
            Outcome.Refused.class, SourceReader.readDesign(PATH, text.getBytes(UTF_8)));
    assertEquals(strict.findings().getFirst(), report.findings().getFirst());
  }

  @Test
  void onlyANextAssignmentOrClosingDelimiterProvesAnEmptyMember() {
    var report =
        read(
            """
            group first { item =
              next = 2 }
            group second { item =
              next }
            group third { item = }
            """);
    assertEquals(2, report.findings().size());
    assertEquals(new Place.Position(PATH, 1, 15), report.findings().getFirst().place());
    assertEquals(new Place.Position(PATH, 5, 15), report.findings().getLast().place());
    assertEquals("`item` needs a value.", report.findings().getFirst().marks().getFirst().label());
    assertEquals("second", report.parsed().orElseThrow().blocks().getFirst().name().text());
  }

  @Test
  void aSiblingAndTheEndOfTheFileCanProveMissingBraces() {
    var text = "group one { item = 1\ngroup two { item = 2 }\ngroup three { item = 3";
    var report = read(text);
    assertEquals("two", report.parsed().orElseThrow().blocks().getFirst().name().text());
    assertEquals(2, report.findings().size());
    assertEquals(new Place.Position(PATH, 1, 11), report.findings().getFirst().place());
    assertEquals(new Place.Position(PATH, 3, 13), report.findings().getLast().place());
    var end = report.findings().getLast().marks().getLast().range();
    assertEquals(end.start(), end.end());
    assertEquals(text.length(), report.slips().getLast().end());
  }

  @Test
  void aPossibleChildOrUnfinishedValueKeepsTheStrictFailure() {
    for (var text :
        List.of(
            "group one {\npart two { value = 1 }",
            "group one { item = [1, 2\ngroup two { value = 1 }",
            "group one { item = { value = 2\ngroup two { value = 1 }",
            "group one { item = \"unfinished\ngroup two { value = 1 }")) {
      var report = read(text);
      var strict =
          assertInstanceOf(
              Outcome.Refused.class, SourceReader.readDesign(PATH, text.getBytes(UTF_8)));
      assertEquals(strict.findings().getFirst(), report.findings().getFirst());
      assertTrue(report.slips().getFirst().missingBrace().isEmpty());
      assertTrue(report.slips().getFirst().missingValue().isEmpty());
      assertTrue(
          Recovery.provenAt(
                  report.parsed().orElseThrow().source(),
                  report.slips().getFirst().failure().offset())
              .isEmpty());
    }
  }
}
