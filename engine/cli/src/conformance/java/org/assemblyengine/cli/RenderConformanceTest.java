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

/// Runs every case of `engine/conformance/fixtures/render` through the `ae` command: standard
/// output, standard error, the exit status, the files left in the site, and the findings a text run
/// prints. A case starts from the site its `base.txt` names, which is the one-box site of the plan
/// directory fixtures when it has none, with the renders fixtures' asset archive as `assets.zip`,
/// then the files of its `delete.txt` removed and its own `site/` laid over it. It enumerates the
/// directory, so a new case is run without being listed, and it fails when the directory holds
/// none. The bytes of an image depend on the platform's zlib and on how cells are drawn, so a case
/// lists the files it creates in `created.txt` and the test checks that they are there, not their
/// bytes.
class RenderConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("render");
  private static final Path ASSETS =
      FIXTURES.resolve("renders").resolve("inputs").resolve("assets.zip");
  private static final String DEFAULT_SITE = "plan-directory/one-box";

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the render fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("render-case");
    try {
      Map<String, byte[]> expected = start(directory, work);
      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));

      CaseFiles.Run run = CaseFiles.run(arguments, work);

      // An unknown plan has no imported identity and is looked up in the new store.
      CaseFiles.assertOutputs(
          directory,
          arguments,
          run,
          text ->
              directory.getFileName().toString().equals("refused-unknown-plan")
                  ? text.replace(".ae/", ".ae-world/")
                  : visible(text));
      assertFiles(directory, expected, CaseFiles.read(work));
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Lays out the starting site, and returns the files the run must leave: the starting files, the
  // case's `after/` laid over them, and the files of `created.txt` with the bytes they have.
  private Map<String, byte[]> start(Path directory, Path work) throws IOException {
    Path base = directory.resolve("base.txt");
    String site = Files.exists(base) ? CaseFiles.text(base).strip() : DEFAULT_SITE;
    CaseFiles.copy(FIXTURES.resolve(site), work);
    WorldPlanCases.convert(work);
    Files.copy(ASSETS, work.resolve("assets.zip"));
    var files = new TreeMap<>(CaseFiles.read(work));
    Path delete = directory.resolve("delete.txt");
    if (Files.exists(delete)) {
      for (String path : CaseFiles.lines(delete)) {
        Files.delete(work.resolve(visible(path)));
        files.remove(visible(path));
      }
    }
    if (Files.isDirectory(directory.resolve("site"))) {
      for (var file : CaseFiles.read(directory.resolve("site")).entrySet()) {
        String path = visible(file.getKey());
        Path target = work.resolve(path);
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
        files.put(path, file.getValue());
      }
    }
    var expected = new TreeMap<String, byte[]>(files);
    if (Files.isDirectory(directory.resolve("after"))) {
      CaseFiles.read(directory.resolve("after"))
          .forEach((path, bytes) -> expected.put(visible(path), bytes));
    }
    return expected;
  }

  /// Render the original plan, retaining the bytes and ID under the imported plan namespace.
  private static String visible(String path) {
    return path.replace(".ae/plans/", ".ae-world/history/legacy/plans/")
        .replace(".ae/", ".ae-world/");
  }

  // The run leaves the files expected and nothing else; a created file only has to exist.
  private void assertFiles(Path directory, Map<String, byte[]> expected, Map<String, byte[]> after)
      throws IOException {
    Path created = directory.resolve("created.txt");
    List<String> unchecked = Files.exists(created) ? CaseFiles.lines(created) : List.of();
    Map<String, byte[]> wanted = new TreeMap<>(expected);
    Map<String, byte[]> got = new TreeMap<>(after);
    for (String file : unchecked) {
      String path = visible(file);
      wanted.put(path, new byte[0]);
      got.computeIfPresent(path, (_, _) -> new byte[0]);
    }
    CaseFiles.assertSameFiles(wanted, got);
  }
}
