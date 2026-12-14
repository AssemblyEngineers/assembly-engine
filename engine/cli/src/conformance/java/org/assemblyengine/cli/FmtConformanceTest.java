package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/fmt` through the `ae` command: standard output,
/// standard error, the exit status, the files left on disk, and the findings a text run prints. It
/// enumerates the directory, so a new case is run without being listed, and it fails when the
/// directory holds none.
class FmtConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "fmt");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the fmt fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("fmt-case");
    try {
      Map<String, byte[]> expectedFiles = new TreeMap<>();
      if (Files.isDirectory(directory.resolve("site"))) {
        CaseFiles.copy(directory.resolve("site"), work);
        expectedFiles.putAll(CaseFiles.read(directory.resolve("site")));
      }
      if (Files.isDirectory(directory.resolve("after"))) {
        expectedFiles.putAll(CaseFiles.read(directory.resolve("after")));
      }
      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      CaseFiles.assertOutputs(directory, arguments, run);
      CaseFiles.assertSameFiles(expectedFiles, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }
}
