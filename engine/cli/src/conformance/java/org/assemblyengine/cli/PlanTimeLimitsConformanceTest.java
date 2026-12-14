package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case of `engine/conformance/fixtures/plan-time-limits` as a process of its own, from
/// the class path of the build under test. A case that times out ends the process it runs in, and a
/// lowerer that never returns would never leave a JVM that the test shared, so no case runs through
/// `Ae.run`. Each run is bounded by a wait of the test's own, and a run that does not end within it
/// fails the case without the test reading how long any run took.
///
/// For each case it holds the exit status, standard output and standard error to the case's bytes,
/// the finding lines of a text run to its `findings.txt`, and the site to the files and directories
/// it started with: a case that plans writes the one plan directory its `planned.txt` names and
/// leaves every other file as it was, and a case that does not leaves the whole site as it was,
/// with no directory created, changed or removed. It enumerates the directory, so a new case runs
/// without being listed, and it fails when the directory holds none.
class PlanTimeLimitsConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("plan-time-limits");
  private static final String BASE = "base";
  private static final String PLANS = ".ae/plans";
  // The timed-out cases arm 1s, so a bound of 30s still tells that apart from an armed minute.
  private static final long WAIT_SECONDS = 30;

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(CASES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(directory -> !directory.getFileName().toString().equals(BASE))
              .sorted()
              .toList();
    }

    assertFalse(cases.isEmpty(), "the plan time limit fixtures hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private void run(Path directory) throws IOException, InterruptedException {
    Path work = Files.createTempDirectory("time-limit-case");
    Path output = Files.createTempDirectory("time-limit-output");
    try {
      Map<String, byte[]> before = before(directory);
      for (Map.Entry<String, byte[]> file : before.entrySet()) {
        Path target = work.resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }
      var directories = directories(work);

      List<String> arguments = CaseFiles.lines(directory.resolve("command.txt"));
      CaseFiles.Run run = launch(arguments, work, output);

      CaseFiles.assertOutputs(directory, arguments, run);
      assertFiles(directory, before, directories, work);
    } finally {
      CaseFiles.delete(work);
      CaseFiles.delete(output);
    }
  }

  // The files the run starts with: the base site the case's `base.txt` names, then the case's own
  // files laid over it. A case with no `base.txt` reads no site. A site with a snapshot store holds
  // the store's lock files, so the lock a run takes creates no file, not even one the limit ends.
  private Map<String, byte[]> before(Path directory) throws IOException {
    var files = new TreeMap<String, byte[]>();
    Path base = directory.resolve("base.txt");
    if (Files.exists(base)) {
      files.putAll(CaseFiles.read(FIXTURES.resolve(CaseFiles.text(base).strip())));
    }
    if (Files.isDirectory(directory.resolve("site"))) {
      files.putAll(CaseFiles.read(directory.resolve("site")));
    }
    CaseFiles.storeLocks(files);
    return files;
  }

  // Starts `ae` in its own JVM in the site directory and waits for it to end. Its streams go to
  // files, so a run that stays silent or never ends cannot block on a full pipe.
  private CaseFiles.Run launch(List<String> arguments, Path work, Path output)
      throws IOException, InterruptedException {
    var command = new ArrayList<String>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.add(Main.class.getName());
    command.addAll(arguments);

    Path out = output.resolve("stdout");
    Path err = output.resolve("stderr");
    Process process =
        new ProcessBuilder(command)
            .directory(work.toFile())
            .redirectOutput(out.toFile())
            .redirectError(err.toFile())
            .start();
    if (!process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) {
      process.destroyForcibly().waitFor();
      throw new AssertionError("the run did not end within " + WAIT_SECONDS + " seconds");
    }

    return new CaseFiles.Run(
        process.exitValue(),
        Files.readString(out, StandardCharsets.UTF_8),
        Files.readString(err, StandardCharsets.UTF_8));
  }

  // Every directory of the site, relative to it, so that a directory the run creates, however
  // empty, is seen.
  private static Set<String> directories(Path root) throws IOException {
    var found = new TreeSet<String>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path path : walk.filter(Files::isDirectory).toList()) {
        found.add(root.relativize(path).toString().replace('\\', '/'));
      }
    }
    return found;
  }

  // A run that plans writes the plan directory `planned.txt` names, under `.ae/plans`, and the
  // protections file; it changes nothing else. A run that does not plan leaves the files and the
  // directories exactly as they were, the protections file included.
  private void assertFiles(
      Path directory, Map<String, byte[]> before, Set<String> directoriesBefore, Path work)
      throws IOException {
    Map<String, byte[]> after = CaseFiles.read(work);
    Set<String> directoriesAfter = directories(work);
    Path planned = directory.resolve("planned.txt");

    if (!Files.exists(planned)) {
      CaseFiles.assertSameFiles(before, after);
      assertEquals(directoriesBefore, directoriesAfter, "directories of the site");
      return;
    }

    String plan = CaseFiles.text(planned).strip();
    Map<String, byte[]> rest = new TreeMap<>(after);
    rest.keySet().removeIf(path -> path.startsWith(plan + "/"));
    // The protections the plan publishes are those of the base site, which holds none.
    CaseFiles.assertSameFiles(before, rest);

    assertTrue(after.containsKey(plan + "/manifest.json"), "the plan has its manifest");
    var created = new TreeSet<>(directoriesAfter);
    created.removeAll(directoriesBefore);
    created.removeIf(
        path -> path.equals(PLANS) || path.equals(plan) || path.startsWith(plan + "/"));
    assertEquals(new TreeSet<String>(), created, "directories created outside the plan");
    assertTrue(directoriesAfter.containsAll(directoriesBefore), "a directory was removed");
  }
}
