package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
      Map<String, byte[]> expectedFiles = WorldEditCases.install(directory, work);
      List<String> arguments = WorldEditCases.arguments(directory);

      KindsComponents.Written written = null;
      if (Files.exists(directory.resolve("kinds.txt"))
          && !Files.exists(work.resolve("world.lock"))) {
        Path libraries = directory.resolve("libraries.txt");
        written =
            KindsComponents.write(
                work, directory.resolve("kinds.txt"), Files.exists(libraries) ? libraries : null);
      }

      if (directory.getFileName().toString().equals("uses-word")) {
        // An invalid world header cannot be used to select components or to edit another file.
        var full = CaseFiles.run(arguments, work);
        assertEquals(1, full.status());
        assertEquals("", full.out());
        assertTrue(full.err().startsWith("error[AE2004]: "), full.err());
        assertTrue(full.err().contains("world.ae:4:11"), full.err());
        assertTrue(full.err().contains("uses = ["), full.err());
        assertTrue(full.err().contains("^"), full.err());
        assertTrue(full.err().contains("help:"), full.err());
        var shortArgs = new java.util.ArrayList<>(arguments);
        shortArgs.addFirst("--short");
        var summary =
            full.err().lines().findFirst().orElseThrow().substring("error[AE2004]".length());
        assertEquals(
            new CaseFiles.Run(1, "", "error[AE2004] at world.ae:4:11" + summary + "\n"),
            CaseFiles.run(shortArgs, work));
        var jsonArgs = new java.util.ArrayList<>(arguments);
        jsonArgs.addFirst("--json");
        assertEquals(
            new CaseFiles.Run(
                1,
                "{\"command\":\"fix\",\"event\":\"started\"}\n"
                    + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":"
                    + "\"The value of uses is not accepted: wrong_type.\",\"path\":\"world.ae\"}}\n",
                ""),
            CaseFiles.run(jsonArgs, work));
        KindsComponents.remove(work, java.util.Objects.requireNonNull(written));
        CaseFiles.assertSameFiles(expectedFiles, CaseFiles.read(work));
        return;
      }
      var run =
          CaseFiles.terminal(
              directory,
              arguments,
              work,
              text -> WorldEditCases.project(directory, arguments, text));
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
