package org.assemblyengine.build.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.build.NestedBuild;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingCatalogCheckTest {
  @TempDir Path repository;

  @Test
  void rejectsExtensionNamesAddedToRepositoryDocsAfterAPassingCheck() {
    var build = new NestedBuild(repository);
    build.write(repository.resolve("contracts/findings.json"), "{}");
    build.write(repository.resolve("contracts/schemas/findings.schema.json"), "{}");
    build.write(repository.resolve("README.md"), "Studio reads the results.\n");
    String fixture = "conformance/fixtures/example/README.md";
    build.writeInEngine(fixture, "Use fixture.earthworks.\n");
    build.succeeds("findingCatalogCheck");

    build.write(repository.resolve("README.md"), "Upgrade first.\nUse Earthworks Grade.\n");
    build.writeInEngine(
        fixture, "Use fixture.earthworks and Roadways.\nSee fixture.earthworks.api.\n");
    String resources = "sample/src/test/resources/diagnostics/README.md";
    build.writeInEngine(resources, "See Roadways.\n");
    String conformance = "sample/src/conformance/resources/README.md";
    build.writeInEngine(conformance, "See Earthworks.\n");
    build.write(
        repository.resolve("contracts/guide.md"),
        "See Urban\nInfrastructure.\nUse fixture.earthworks.\n");
    var result = build.fails("findingCatalogCheck");
    assertEquals(TaskOutcome.FAILED, result.task(":findingCatalogCheck").getOutcome());
    String output = result.getOutput();
    assertTrue(output.contains("README.md:2: use a made-up component instead of Earthworks"));
    assertTrue(
        output.contains("engine/" + fixture + ":1: use a made-up component instead of Roadways"));
    assertTrue(
        output.contains("engine/" + fixture + ":2: use a made-up component instead of earthworks"));
    assertTrue(output.contains("contracts/guide.md:1: use a made-up component instead of Urban"));
    assertTrue(
        output.contains("contracts/guide.md:3: use a made-up component instead of earthworks"));
    assertTrue(
        output.contains("engine/" + resources + ":1: use a made-up component instead of Roadways"));
    assertTrue(
        output.contains(
            "engine/" + conformance + ":1: use a made-up component instead of Earthworks"));
  }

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
