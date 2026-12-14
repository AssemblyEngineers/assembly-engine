package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/check` through the `ae` command: standard
/// output, standard error, the exit status, the findings a text run prints, and every file and
/// directory of the site, which the check leaves as they were. It enumerates the directory, so a
/// new case is run without being listed, and it fails when the directory holds none.
class CheckConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("check");
  // The site a case starts from, with its `.ae/`, when it has no `base.txt`.
  private static final String SITE = "plan-directory/one-box";
  private static final String STORED = "snapshots";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(path -> !path.getFileName().toString().equals(STORED))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the check fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("check-case");
    try {
      Map<String, byte[]> started = start(directory, work);
      Set<String> startedDirectories = directories(work);
      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      CaseFiles.assertOutputs(directory, arguments, run);
      // The check creates, changes and removes nothing, a plan directory and the
      // protections file among them.
      CaseFiles.assertSameFiles(started, CaseFiles.read(work));
      assertEquals(startedDirectories, directories(work), "directories left on disk");
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Lays the site out in the working directory and returns the files it holds: the site the case's
  // `base.txt` names, or else the one-box site, with its `.ae/`, the stored snapshots of the
  // fixtures, the receipt store of the case's `receipts.base` if it has one, and the files of its
  // `site/`.
  private Map<String, byte[]> start(Path directory, Path work) throws IOException {
    Path named = directory.resolve("base.txt");
    String site = Files.exists(named) ? CaseFiles.text(named).strip() : SITE;
    CaseFiles.copy(FIXTURES.resolve(site), work);
    CaseFiles.copy(CASES.resolve(STORED), work.resolve(".ae/snapshots"));
    Path base = directory.resolve("receipts.base");
    if (Files.exists(base)) {
      CaseFiles.copy(
          FIXTURES.resolve(CaseFiles.text(base).strip()).resolve("receipts"),
          work.resolve("receipts"));
    }
    Path overlay = directory.resolve("site");
    if (Files.exists(overlay)) {
      CaseFiles.copy(overlay, work);
    }
    return new TreeMap<>(CaseFiles.read(work));
  }

  // The path of every directory under the root, relative to it.
  private static Set<String> directories(Path root) throws IOException {
    var found = new TreeSet<String>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path path : walk.filter(Files::isDirectory).toList()) {
        found.add(root.relativize(path).toString().replace('\\', '/'));
      }
    }
    return found;
  }
}
