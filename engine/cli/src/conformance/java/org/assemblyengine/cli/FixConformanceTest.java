package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/// Runs every case of `engine/conformance/fixtures/fix` through the `ae` command: standard output,
/// standard error, the exit status and the files left on disk. A case that holds `kinds.txt` runs
/// in a site that locks a test component registering those kinds. A run that exits with 0 is run
/// once more, which applies no fix and writes no file. The test enumerates the directory, so a new
/// case is run without being listed.
class FixConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "fix");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the fix fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("fix-case");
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

      KindsComponents.Written written = null;
      if (Files.exists(directory.resolve("kinds.txt")) && !Files.exists(work.resolve("ae.lock"))) {
        Path libraries = directory.resolve("libraries.txt");
        written =
            KindsComponents.write(
                work, directory.resolve("kinds.txt"), Files.exists(libraries) ? libraries : null);
      }

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      CaseFiles.assertOutputs(directory, arguments, run);
      if (written != null) {
        // The second run reads the site as the first left it, with the components it was given.
        Map<String, byte[]> first = CaseFiles.read(work);
        if (run.status() == 0) {
          CaseFiles.Run again = CaseFiles.run(arguments, work);
          assertEquals(0, again.status(), "the second run");
          CaseFiles.assertSameFiles(first, CaseFiles.read(work));
        }
        KindsComponents.remove(work, written);
      }
      CaseFiles.assertSameFiles(expectedFiles, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }
}
