package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/inspection-record` through the `ae` command:
/// standard output, standard error, the exit status, the files left in the site (the record byte
/// for byte as the case gives it), and the findings a text run prints. It enumerates the directory,
/// so a new case is run without being listed, and it fails when the directory holds none.
class ReceiptNoteConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("inspection-record");
  // The site every case starts from: the one-box site with its plan and its stored snapshot.
  private static final String SITE = "plan-directory/one-box";
  private static final String PLAN_ID = "p-fa33de085ac59a25";
  private static final String RECORD = ".ae-world/reviews/" + PLAN_ID + ".json";
  private static final String ROLLBACK_RECORD = ".ae-world/reviews/" + PLAN_ID + ".rollback.json";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the inspection record fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("note-case");
    try {
      CaseFiles.copy(FIXTURES.resolve(SITE), work);
      WorldPlanCases.convert(work);
      if (Files.isDirectory(directory.resolve("site"))) {
        for (var file : CaseFiles.read(directory.resolve("site")).entrySet()) {
          Path target = work.resolve(worldPaths(file.getKey()));
          Files.createDirectories(target.getParent());
          Files.write(target, file.getValue());
        }
      }
      Map<String, byte[]> expected = new TreeMap<>(CaseFiles.read(work));
      List<String> arguments =
          CaseFiles.lines(directory.resolve("command.txt")).stream()
              .map(ReceiptNoteConformanceTest::worldPaths)
              .toList();
      Path record = directory.resolve("record.json");
      if (Files.exists(record)) {
        String path = arguments.contains("--rollback") ? ROLLBACK_RECORD : RECORD;
        expected.put(path, worldPaths(CaseFiles.text(record)).getBytes(StandardCharsets.UTF_8));
      }

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      CaseFiles.assertOutputs(directory, arguments, run, ReceiptNoteConformanceTest::worldPaths);
      CaseFiles.assertSameFiles(expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  private static String worldPaths(String text) {
    return text.replace(".ae/plans/" + PLAN_ID, ".ae-world/history/legacy/plans/" + PLAN_ID)
        .replace(".ae/plans/", ".ae-world/plans/")
        .replace(".ae/reviews", ".ae-world/reviews");
  }
}
