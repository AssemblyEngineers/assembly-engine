package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The log file of `ae`: a failed command and a crash can be explained from it alone, it holds
/// nothing a design says, and neither it nor its clock changes anything else the command leaves.
@Timeout(180)
class CommandLogProcessTest {
  private static final String EARLY = "2027-01-31T10:00:00Z";
  private static final String LATE = "2031-08-09T21:43:05.678Z";
  // Written into the design and typed on the command line, and never to be found in a log.
  private static final String PRIVATE = "privateword";
  private static final String INPUTS =
      " --snapshot " + PlanHashTest.SNAPSHOT + " --registry " + PlanHashTest.REGISTRY;
  private static final String PLAN = "plan --assembly bay" + INPUTS;

  @TempDir Path temp;

  /// What a user and a script see of a run, and every file it leaves in the world.
  private record Outcome(int status, String out, String err, Map<String, String> files) {}

  @ParameterizedTest
  @ValueSource(
      strings = {
        PLAN,
        "--json " + PLAN,
        "plan --assembly bay --snapshot f --registry 8",
        "--json plan --assembly other" + INPUTS,
        "check --assembly bay",
        "world inspect --json",
        "plan --no-such-option",
        "--version"
      })
  void nothingButTheLogDependsOnTheLogOrItsClock(String line)
      throws IOException, InterruptedException {
    String[] arguments = line.split(" ", -1);
    Outcome without = run("without", "off", EARLY, arguments);
    Path early = temp.resolve("early-logs");
    Path late = temp.resolve("late-logs");

    assertEquals(without, run("early", early.toString(), EARLY, arguments));
    assertEquals(without, run("late", late.toString(), LATE, arguments));

    if (line.endsWith(PLAN)) {
      String manifest = ".ae-world/plans/" + PlanHashTest.PLAN_ID + "/manifest.json";
      assertTrue(without.files().containsKey(manifest), without.toString());
    }
    // The clocks did differ, so that the outcomes had something to depend on.
    assertTrue(log(early).startsWith("2027-01-3"), log(early));
    assertTrue(log(late).startsWith("2031-08-"), log(late));
  }

  @Test
  void recordsTheVersionTheCommandTheTimeAndTheEnd() throws IOException, InterruptedException {
    Outcome outcome = run("site", logs(), EARLY, PLAN.split(" ", -1));

    assertEquals(0, outcome.status(), outcome.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("ae " + ToolVersion.current() + " started (Java "), log);
    assertTrue(log.contains("command: ae plan\n"), log);
    assertTrue(log.contains("ended with status 0 (FINISHED) after 1500 ms"), log);
  }

  @Test
  void explainsARefusalWithoutQuotingTheDesign() throws IOException, InterruptedException {
    Path site = world("site");
    Files.writeString(site.resolve("bay/floor.ae"), "box " + PRIVATE + " {\n  " + PRIVATE + "\n");
    Outcome outcome = runIn(site, logs(), EARLY, PLAN.split(" ", -1));

    assertEquals(1, outcome.status(), outcome.err());
    assertTrue(outcome.out().contains(PRIVATE), outcome.out() + outcome.err());
    String log = log(Path.of(logs()));
    assertTrue(log.matches("(?s).*refused: AE\\d{4} [a-z_]+ at bay/floor\\.ae:\\d+:\\d+\n.*"), log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @Test
  void logsTheFirstFindingsOfManyAndCountsTheRest() throws IOException, InterruptedException {
    Path site = world("site");
    var design = new StringBuilder();
    for (int i = 0; i < 25; i++) {
      design.append("cells c").append(i).append(" { ").append(PRIVATE).append(" = 1 }\n");
    }
    Files.writeString(site.resolve("bay/floor.ae"), design);
    Outcome outcome = runIn(site, logs(), EARLY, ("--json " + PLAN).split(" ", -1));

    int printed = outcome.out().split("\"cause\":", -1).length - 1;
    assertTrue(printed > 20, outcome.out());
    String log = log(Path.of(logs()));
    assertEquals(20, log.split("refused: AE", -1).length - 1, log);
    assertTrue(log.contains("refused: and " + (printed - 20) + " more findings\n"), log);
  }

  @Test
  void keepsWhatWasTypedOut() throws IOException, InterruptedException {
    String unknown = "plan --assembly " + PRIVATE + INPUTS;
    Outcome assembly = run("a", logs(), EARLY, unknown.split(" ", -1));
    Outcome option = run("b", logs(), EARLY, "plan", "--" + PRIVATE);

    assertEquals(1, assembly.status(), assembly.err());
    assertEquals(2, option.status(), option.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("ended with status 2 (USAGE)"), log);
    assertEquals(2, log.split("refused: ", -1).length - 1, log);
    assertEquals(2, log.split("command: ae plan\n", -1).length - 1, log);
    assertFalse(log.contains(PRIVATE), log);
  }

  @Test
  void explainsAFailureWithItsStackTrace() throws IOException, InterruptedException {
    Path site = world("site");
    // A file where the directory of the plans belongs.
    Files.writeString(site.resolve(".ae-world/plans"), "");
    Outcome outcome = runIn(site, logs(), EARLY, PLAN.split(" ", -1));

    String log = log(Path.of(logs()));
    assertEquals(4, outcome.status(), outcome.err() + log);
    assertTrue(log.contains("failed\n    "), log);
    assertTrue(log.contains("at org.assemblyengine.engine.plan.PlanPublisher.publish("), log);
  }

  @ParameterizedTest
  @ValueSource(strings = {"throw", "throw-in-session"})
  void explainsACrashWithItsStackTrace(String how) throws IOException, InterruptedException {
    Outcome without = run("without", "off", EARLY, how);
    assertEquals(without, run("site", logs(), EARLY, how));

    assertEquals(3, without.status(), without.err());
    String log = log(Path.of(logs()));
    assertTrue(log.contains("nothing caught this error, so the process ends\n"), log);
    assertTrue(log.contains("LoggedRun.main(LoggedRun.java:"), log);
  }

  private String logs() {
    return temp.resolve("logs").toString();
  }

  private Path world(String name) throws IOException {
    Path site = temp.resolve(name).resolve("site");
    PlanHashTest.oneBoxWorld(site);
    return site;
  }

  private Outcome run(String name, String logs, String time, String... arguments)
      throws IOException, InterruptedException {
    return runIn(world(name), logs, time, arguments);
  }

  /// Runs `ae` in the world in a process of its own, as logging starts once for each process.
  private Outcome runIn(Path site, String logs, String time, String... arguments)
      throws IOException, InterruptedException {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                LoggedRun.class.getName(),
                logs,
                time));
    command.addAll(List.of(arguments));
    Path out = Files.createTempFile(temp, "out", "");
    Path err = Files.createTempFile(temp, "err", "");
    Process process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectOutput(out.toFile())
            .redirectError(err.toFile())
            .start();
    try {
      assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the command did not end");
    } finally {
      process.destroyForcibly();
    }
    return new Outcome(
        process.exitValue(), Files.readString(out), Files.readString(err), files(site));
  }

  /// The content of every file below the folder, by path.
  private static Map<String, String> files(Path folder) throws IOException {
    var files = new TreeMap<String, String>();
    try (var walk = Files.walk(folder)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            folder.relativize(file).toString(), HexFormat.of().formatHex(Files.readAllBytes(file)));
      }
    }
    return files;
  }

  private static String log(Path folder) throws IOException {
    var text = new StringBuilder();
    try (var files = Files.list(folder)) {
      for (Path file : files.sorted().toList()) {
        text.append(Files.readString(file, StandardCharsets.UTF_8));
      }
    }
    return text.toString();
  }
}
