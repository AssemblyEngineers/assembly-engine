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
/// it started with: a case that plans writes the plan its `planned.txt` names and the publication
/// lock, and a case that does not leaves the whole site as it was. It enumerates the directory, so
/// a new case runs without being listed, and it fails when the directory holds none.
class PlanTimeLimitsConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("plan-time-limits");
  private static final String BASE = "base";
  private static final String PLANS = ".ae-world/plans";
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
      prepare(directory, work);
      Map<String, byte[]> before = CaseFiles.read(work);
      var directories = directories(work);

      var arguments = new ArrayList<>(CaseFiles.lines(directory.resolve("command.txt")));
      arguments.addAll(arguments.indexOf("plan") + 1, List.of("--assembly", "bay"));
      CaseFiles.Run run = launch(arguments, work, output);

      String expected = worldText(CaseFiles.text(directory.resolve("stdout.txt")));
      String json = "";
      if (expected.startsWith("AE")) {
        var machine = new ArrayList<>(arguments);
        machine.addFirst("--json");
        json = launch(machine, work, output).out();
      }
      CaseFiles.assertTerminal(
          directory, arguments, run, PlanTimeLimitsConformanceTest::worldText, json, before);
      assertFiles(directory, before, directories, work);
    } finally {
      CaseFiles.delete(work);
      CaseFiles.delete(output);
    }
  }

  /// Convert the untouched historical base before applying the independent case's edits and faults.
  /// The timer sees a fetched store with all its lock files already present.
  private void prepare(Path directory, Path work) throws IOException {
    Path base = directory.resolve("base.txt");
    if (!Files.exists(base)) return;
    CaseFiles.copy(FIXTURES.resolve(CaseFiles.text(base).strip()), work);
    WorldPlanCases.convert(work);
    Path overlay = directory.resolve("site");
    if (Files.isDirectory(overlay)) {
      for (var file : CaseFiles.read(overlay).entrySet()) {
        String path = file.getKey();
        Path target =
            work.resolve(
                path.startsWith(".ae/")
                    ? ".ae-world/" + path.substring(".ae/".length())
                    : "bay/" + path);
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }
    }
    for (String lock : List.of(".fetch.lock", ".plan.lock", ".prune.lock")) {
      Files.write(work.resolve(".ae-world/snapshots").resolve(lock), new byte[0]);
    }
    Path ownership = Files.createDirectories(work.resolve(".ae-world/ownership"));
    Files.write(ownership.resolve("lock"), new byte[0]);
  }

  /// Project only the changed visible paths and identities. Each time-limited and unlimited case
  /// still compares its complete output and the bytes left on disk with independent expectations.
  private static String worldText(String text) {
    return text.replace(".ae/", ".ae-world/")
        .replace("broken.ae", "bay/broken.ae")
        .replace("p-e2dec734a4265cdd", "p-ab3dc3a884b68b5c")
        .replace("p-4b05f0f22e4dade8", "p-9532354c7fb35116")
        .replace(
            "Usage: ae plan --snapshot <hash> --registry <hash> [--time-limit <duration>]\n"
                + "               [--stage <cells>] [--help]",
            "Usage: ae plan --assembly <name> --snapshot <hash> --registry <hash>\n"
                + "               [--time-limit <duration>] [--stage <cells>] [--help]")
        .replace("Compiles the site", "Compiles an assembly")
        .replace(
            "      --snapshot <hash>",
            "      --assembly <name>   The assembly to plan.\n" + "      --snapshot <hash>");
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

    var run =
        new CaseFiles.Run(
            process.exitValue(),
            Files.readString(out, StandardCharsets.UTF_8),
            Files.readString(err, StandardCharsets.UTF_8));
    if (!run.err().startsWith("error[AE1003]: ")) return run;

    // The text of a refused line names no cause, and the line runs again for the one that does.
    var machine = new ArrayList<>(arguments);
    machine.addFirst("--json");
    return new CaseFiles.Run(
        run.status(), run.out(), run.err(), launch(machine, work, output).err());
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

  // A run that plans writes the plan directory, the protections file and the empty publication
  // lock. A run stopped by the limit leaves the files and directories exactly as they were.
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

    String plan = worldText(CaseFiles.text(planned).strip());
    Map<String, byte[]> rest = new TreeMap<>(after);
    rest.keySet().removeIf(path -> path.startsWith(plan + "/"));
    // The protections the plan publishes are those of the base site, which holds none.
    Map<String, byte[]> expected = new TreeMap<>(before);
    expected.put(".ae-world/.publish.lock", new byte[0]);
    CaseFiles.assertSameFiles(expected, rest);

    assertTrue(after.containsKey(plan + "/manifest.json"), "the plan has its manifest");
    var created = new TreeSet<>(directoriesAfter);
    created.removeAll(directoriesBefore);
    created.removeIf(
        path -> path.equals(PLANS) || path.equals(plan) || path.startsWith(plan + "/"));
    assertEquals(new TreeSet<String>(), created, "directories created outside the plan");
    assertTrue(directoriesAfter.containsAll(directoriesBefore), "a directory was removed");
  }
}
