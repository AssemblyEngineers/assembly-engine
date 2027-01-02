package org.assemblyengine.engine.language;

import static org.assemblyengine.engine.language.TemplateBindingConformanceTest.checkFindings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Check the written sites of errors that affect one row or two colliding names.
class NamedRowDiagnosticsConformanceTest {
  private final TemplateFixtures fixtures = new TemplateFixtures();

  NamedRowDiagnosticsConformanceTest() throws IOException {}

  @Test
  void duplicateRowsPointToTheFirstNameInTheSameBlock() {
    String source =
        """
        template chime band {}
        chime dawn = band {
          each west {}
          each east {}
          each west {}
        }
        """;
    var finding = check(source, "AE2707 duplicate_name | 5 west | 3 west").getFirst();
    assertEquals("This block already has a row named `west`.", finding.message());
  }

  @Test
  void differentSplitsAtAnUnderscoreProduceTheSameElement() {
    String source =
        """
        template chime band {}
        chime dawn = band { each west_end {} }
        chime dawn_west = band { each end {} }
        """;
    var finding = check(source, "AE2707 duplicate_element | 3 end | 2 west_end").getFirst();
    assertEquals("Row `end` of `dawn_west` would make another `dawn_west_end`.", finding.message());
  }

  @Test
  void ordinaryBlocksRejectTheKeywordEvenWhenTheRowNameIsUnique() {
    String source = "chime dawn { each west {} }";
    var finding = check(source, "AE2709 not_accepted | 1 each").getFirst();
    assertEquals("This block cannot use `each`.", finding.message());
  }

  @Test
  void aWrittenNameConflictsWithTheRowInEitherOrder() {
    String definition = "template chime band {}\n";
    String instance = "chime dawn = band { each west {} }\n";
    String declaration = "chime dawn_west {}\n";
    var first =
        check(
            definition + instance + declaration, "AE2707 duplicate_element | 2 west | 3 dawn_west");
    var second =
        check(
            definition + declaration + instance, "AE2707 duplicate_element | 3 west | 2 dawn_west");
    for (var findings : List.of(first, second)) {
      assertEquals(
          "Row `west` of `dawn` would make another `dawn_west`.", findings.getFirst().message());
    }
  }

  @Test
  void anUnsuffixedHeaderCannotStandForAnElement() {
    String source =
        """
        template chime band {}
        chime dawn = band { each west {} }
        owns dawn { roles = ["core:base"] }
        """;
    var refused = (Outcome.Refused<?>) fixtures.bind(source);
    assertEquals(
        List.of("AE2320 unknown_element"),
        refused.findings().stream()
            .map(finding -> finding.code().text() + " " + finding.cause().text())
            .toList());
  }

  @Test
  void uniqueKernelNamesAreReservedButAncillaryBlocksCannotHaveRows() {
    check(
        """
        template protection rule { box = { at = [0, 0, 0] size = [1, 1, 1] } }
        protection edge = rule { each west {} }
        template chime edge_west {}
        """,
        "AE2707 duplicate_element | 2 west | 3 edge_west");
    check(
        """
        template downgrade warning { code = "AE4090" reason = "example" }
        chime dawn {}
        downgrade dawn = warning { each west {} }
        """,
        "AE2709 not_accepted | 3 each");
  }

  @Test
  void independentRowsReportTheirOwnMissingAndMistypedArguments() {
    String source =
        """
        template template ink(n) { each = $n }
        template pale = ink {
          each west {}
          each north(n = 2) {}
          each east(n = sharp) {}
          each south {}
        }
        """;
    var findings =
        check(
            source,
            "AE2704 missing | 3 west | 1 n",
            "AE2705 wrong_type | 5 sharp | 1 $n",
            "AE2704 missing | 6 south | 1 n");
    assertOrigin(findings.get(0), "pale_west", "template pale", "west");
    assertEquals(
        "`pale_west` is made from `template pale`, row `west`. The template `ink` needs `n`.",
        findings.get(0).message());
    assertOrigin(findings.get(1), "pale_east", "template pale", "east");
    assertOrigin(findings.get(2), "pale_south", "template pale", "south");
  }

  @Test
  void duplicateAndUnknownArgumentsDoNotHideOtherRows() {
    String source =
        """
        template template ink(n) { each = $n }
        template pale = ink {
          each west(n = 1, n = 2) {}
          each east(n = 3, other = 4) {}
        }
        """;
    check(source, "AE2704 duplicate | 3 2 n | 3 n", "AE2704 unknown_input | 4 other");
  }

  @Test
  void nestedRowsReportTheFullPathAndTheirOwnWrittenBlock() {
    String source =
        """
        template pulse note(n) { count = $n }
        chime dawn {
          pulse high = note {
            each west {}
            each east(n = sharp) {}
          }
        }
        """;
    var findings =
        check(source, "AE2704 missing | 4 west | 1 n", "AE2705 wrong_type | 5 sharp | 1 $n");
    assertOrigin(findings.get(0), "dawn_high_west", "pulse high", "west");
    assertOrigin(findings.get(1), "dawn_high_east", "pulse high", "east");
  }

  @Test
  void aRowCannotReplaceAnAssignmentFromTheBlockOrDefinition() {
    String source =
        """
        template template ink(n) { each = $n }
        template pale = ink(n = 1) {
          template = 2
          each west(n = 3) {}
          each east { template = 4 }
          each north { each = 5 }
        }
        """;
    var findings =
        check(
            source,
            "AE2706 duplicate | 4 n | 2 n | 2 pale",
            "AE2706 duplicate | 5 template | 3 template | 2 pale",
            "AE2706 duplicate | 6 2 each | 1 each | 1 ink");
    assertOrigin(findings.get(0), "pale_west", "template pale", "west");
    assertOrigin(findings.get(1), "pale_east", "template pale", "east");
    assertEquals(
        "The block already sets `template`. `pale_east` is made from `template pale`, row `east`.",
        findings.get(1).message());
    assertOrigin(findings.get(2), "pale_north", "template pale", "north");
  }

  private List<Finding> check(String source, String... expected) {
    var result = fixtures.bind(source);
    checkFindings(source, result, List.of(expected));
    return ((Outcome.Refused<?>) result)
        .findings().stream()
            .sorted(Comparator.comparingInt(f -> ((Place.Position) f.place()).line()))
            .toList();
  }

  private static void assertOrigin(Finding finding, String element, String block, String row) {
    String message = finding.message();
    for (String name : List.of(element, block, row)) {
      assertTrue(message.contains("`" + name + "`"), message);
    }
  }
}
