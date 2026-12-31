package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.engine.WorldLayout;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/plan-directory` through `ae plan`.
///
/// Each copied input and its historical index are converted before planning. Compare the world plan
/// with the case's exact bytes after projecting typed identities, file fingerprints and manifest.
/// Only the engine build varies between installations. A case with `stages.json` is planned with
/// `--stage` and the `max_cells` it holds, and any other without `--stage`. The cases are found by
/// listing the directory, so a new case runs without a change here, and an empty directory fails.
/// The `conformance` task declares the fixture tree as an input, so a fixture-only change reruns
/// this class.
class PlanDirectoryConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory");
  private static final String INDEX_BASE = "index.base";
  private static final String RECEIPTS_BASE = "receipts.base";
  private static final String PLANS = ".ae/plans/";
  private static final String PROTECTIONS = ".ae-world/protections.json";
  private static final Pattern MAX_CELLS = Pattern.compile("\"max_cells\":([0-9]+)");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }

    assertFalse(cases.isEmpty(), "the plan directory fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException {
    Path work = Files.createTempDirectory("plan-case");
    try {
      Map<String, byte[]> files = CaseFiles.read(directory);
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        boolean base = file.getKey().equals(INDEX_BASE) || file.getKey().equals(RECEIPTS_BASE);
        if (!base
            && !file.getKey().startsWith(PLANS)
            && !file.getKey().equals(".ae/protections.json")) {
          Path target = work.resolve(file.getKey());
          Files.createDirectories(target.getParent());
          Files.write(target, file.getValue());
        }
      }
      // Historical index entries can produce an empty release set without changing plan identity.
      lay(files, INDEX_BASE, "index", work);
      lay(files, RECEIPTS_BASE, "receipts", work);
      WorldPlanCases.convert(work);
      var layout = WorldLayout.open(work);

      var arguments =
          new ArrayList<>(
              List.of(
                  "plan",
                  "--assembly",
                  "bay",
                  "--snapshot",
                  stored(files, ".ae/snapshots/"),
                  "--registry",
                  stored(files, ".ae/registry/")));
      stage(files).ifPresent(cells -> arguments.addAll(List.of("--stage", cells)));
      CaseFiles.Run run = CaseFiles.run(arguments, work);

      assertEquals("", run.err(), "stderr");
      assertEquals(0, run.status(), run.out());
      Map<String, byte[]> first = CaseFiles.read(work);
      WorldPlanCases.check(layout, files, first);

      republish(work, arguments, run, first);
    } finally {
      CaseFiles.delete(work);
    }
  }

  /// Exercises rename over a live protections file on the same filesystem as the site's plans. A
  /// first reader holds the old inode while a later open must see a different inode at the name.
  private void republish(
      Path work, List<String> arguments, CaseFiles.Run run, Map<String, byte[]> first)
      throws IOException {
    Path protections = work.resolve(PROTECTIONS);
    var previous = Files.readAttributes(protections, BasicFileAttributes.class).fileKey();
    try (var openBeforeRename = Files.newInputStream(protections)) {
      CaseFiles.Run repeated = CaseFiles.run(arguments, work);
      assertEquals("", repeated.err(), "repeated stderr");
      assertEquals(0, repeated.status(), repeated.out());
      assertEquals(run.out(), repeated.out(), "repeated stdout");
      assertNotEquals(
          previous, Files.readAttributes(protections, BasicFileAttributes.class).fileKey());
      assertArrayEquals(first.get(PROTECTIONS), openBeforeRename.readAllBytes());
      CaseFiles.assertSameFiles(first, CaseFiles.read(work));
    }
  }

  // The `index/` or `receipts/` of the fixture case a case's `index.base` or `receipts.base` names,
  // under the same name in the site; a case with no such file lays none.
  private void lay(Map<String, byte[]> files, String base, String name, Path work)
      throws IOException {
    byte[] named = files.get(base);
    if (named != null) {
      Path root =
          FIXTURES.resolveSibling(new String(named, StandardCharsets.UTF_8).strip()).resolve(name);
      CaseFiles.copy(root, work.resolve(name));
    }
  }

  // The number `ae plan` is given as `--stage` for a case whose plan has `stages.json`, which is
  // the `max_cells` it holds, and none for a case whose plan has none.
  // The `planDirectoryFixtures` task holds `max_cells` to the number the README lists the case
  // with.
  private Optional<String> stage(Map<String, byte[]> files) {
    return files.entrySet().stream()
        .filter(file -> file.getKey().startsWith(PLANS) && file.getKey().endsWith("/stages.json"))
        .map(file -> new String(file.getValue(), StandardCharsets.UTF_8))
        .map(MAX_CELLS::matcher)
        .filter(Matcher::find)
        .map(found -> found.group(1))
        .findFirst();
  }

  // The digest the one stored file in a directory is named by.
  private String stored(Map<String, byte[]> files, String directory) {
    List<String> names =
        files.keySet().stream()
            .filter(path -> path.startsWith(directory))
            .map(path -> path.substring(directory.length()))
            .toList();
    assertEquals(1, names.size(), "one stored file in " + directory);
    return names.getFirst().substring(0, names.getFirst().length() - ".json".length());
  }
}
