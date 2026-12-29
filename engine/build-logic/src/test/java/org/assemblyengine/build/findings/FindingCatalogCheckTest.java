package org.assemblyengine.build.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingCatalogCheckTest {
  @TempDir Path repository;

  @Test
  void detectsNamesAcrossWrappedDocsAndConcatenatedLiterals() throws IOException {
    assertEquals(
        List.of(1, 4, 6),
        findingLines(
            """
            /// See Urban
            /// Infrastructure for examples.
            class Help {
              String title = "Urban"
                  + " Infrastructure";
              String id = "urban_" + "infra" + "structure";
            }
            """));
  }

  @Test
  void keepsSeparateMessagesAndParagraphsApart() throws IOException {
    assertEquals(
        List.of(),
        findingLines(
            """
            /// Urban
            ///
            /// Infrastructure
            class Help {
              String first = "Urban";
              String second = "Infrastructure";
              String label = "Urban" + first + "Infrastructure";
              String other = "Urban" + " planning";
              String message = "Urban\\" + \\"Infrastructure";
              // "Urban" + "Infrastructure" in a comment.
              String example = "example.tiles";
            }
            """));
  }

  @Test
  void detectsAClientsNameInPrintedTextOnly() throws IOException {
    assertEquals(
        List.of(5, 8),
        findingLines(
            """
            /// The part that Studio reads.
            class Help {
              // Studio reads this one.
              String part = "Remove the `studio` member or studio.jar.";
              String advice = "Accept it in "
                  + "Studio or another client.";
              String page = \"""
                  Open Studio.
                  \""";
              record Studio(String api) {}
            }
            """));
  }

  @Test
  void detectsAClientsNameInTheCatalog() throws IOException {
    assertEquals(
        List.of(2),
        findingLines(
            "findings.json",
            """
            "remedy": "Declare the studio member.",
            "explanation": "Only Studio loads it."
            """));
  }

  private List<Integer> findingLines(String source) throws IOException {
    return findingLines("Help.java", source);
  }

  private List<Integer> findingLines(String path, String source) throws IOException {
    Files.writeString(repository.resolve(path), source);
    var findings = new ArrayList<Finding>();
    FindingCatalogCheck.checkExamples(repository, path, findings);
    return findings.stream().map(Finding::line).toList();
  }
}
