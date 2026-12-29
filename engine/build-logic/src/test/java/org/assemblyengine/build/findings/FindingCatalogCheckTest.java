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

  private List<Integer> findingLines(String source) throws IOException {
    String path = "Help.java";
    Files.writeString(repository.resolve(path), source);
    var findings = new ArrayList<Finding>();
    FindingCatalogCheck.checkExamples(repository, path, findings);
    return findings.stream().map(Finding::line).toList();
  }
}
