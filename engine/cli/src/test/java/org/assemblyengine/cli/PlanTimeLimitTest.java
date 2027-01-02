package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Pins the instant at which a run under `--time-limit` is decided, which no output of a run shows:
/// the run holds back everything it would print, `started` included, and writes no file until it is
/// decided, and then prints what the run without the option prints. The test replaces the timer
/// with a probe that records what the run has printed and written at the moment the run asks for
/// the decision, so a decision taken after the first write, or after the first line of output, is
/// seen. It runs in this JVM, which no timer can end.
class PlanTimeLimitTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("plan-time-limits");
  private static final String PROTECTIONS = ".ae-world/protections.json";

  @TempDir Path work;

  /// What the run had printed and written when the probe was asked to decide.
  private record Observed(String out, String err, Map<String, String> files) {}

  /// What a run printed, how it ended and what it left.
  private record Ran(
      int status,
      String out,
      String err,
      Map<String, String> files,
      List<Observed> decisions,
      List<Duration> armed) {}

  @TestFactory
  Stream<DynamicTest> aRunIsDecidedBeforeItWritesOrPrintsAndThenIsTheRunWithoutTheLimit() {
    return Stream.of(
            "without-limit-json",
            "without-limit",
            "staged-without-limit",
            "refused-without-limit",
            "refused-json-without-limit",
            "fault-json-without-limit",
            "io-failure-json-without-limit")
        .flatMap(name ->
            Stream.of(
                dynamicTest(name, () -> compare(name, false)),
                dynamicTest(name + " as text", () -> compare(name, true))));
  }

  private void compare(String name, boolean asText) throws IOException {
    List<String> twin =
        new ArrayList<>(Files.readAllLines(CASES.resolve(name).resolve("command.txt")));
    if (asText) {
      twin.remove("--json");
    }
    twin.addAll(twin.indexOf("plan") + 1, List.of("--assembly", "bay"));
    List<String> limited = new ArrayList<>(twin);
    limited.addAll(twin.indexOf("plan") + 1, List.of("--time-limit", "1h"));

    Path copies = Files.createTempDirectory(work, name);
    Ran without = run(site(name, copies.resolve("without")), twin);
    Ran with = run(site(name, copies.resolve("with")), limited);

    // The timer is armed with the duration the option gave, which no clock here reads.
    assertEquals(List.of(Duration.ofHours(1)), with.armed());
    assertEquals(List.of(), without.armed());
    assertEquals(1, with.decisions().size(), "the run is decided once");
    Observed decided = with.decisions().getFirst();
    assertEquals("", decided.out(), "output before the decision");
    assertEquals("", decided.err(), "error output before the decision");
    assertEquals(
        files(site(name, copies.resolve("before"))), decided.files(), "files before the decision");

    assertEquals(without.status(), with.status());
    assertEquals(without.out(), with.out());
    assertEquals(without.err(), with.err());
    assertEquals(without.files(), with.files());
    assertEquals(List.of(), without.decisions());
  }

  @Test
  void aThrowableNoCommandCatchesDecidesTheRunBeforeItLeaves() {
    var out = new ByteArrayOutputStream();
    var decisions = new ArrayList<String>();
    PlanCommand plan =
        parsed(
            List.of(
                "--json",
                "plan",
                "--assembly",
                "bay",
                "--snapshot",
                "bda5",
                "--registry",
                "505d",
                "--time-limit",
                "1h"));
    plan.arming = duration -> () -> decisions.add(out.toString(StandardCharsets.UTF_8));
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

    assertThrows(UnsupportedOperationException.class, () -> plan.run(failingSite(), events));

    assertEquals(List.of(""), decisions);
    assertEquals(
        "{\"command\":\"plan\",\"event\":\"started\",\"registry\":\"505d\",\"snapshot\":\"bda5\"}\n",
        out.toString(StandardCharsets.UTF_8));
  }

  // A site path that fails every call with an exception no command catches, as a file system that
  // breaks would.
  private static Path failingSite() {
    return (Path)
        Proxy.newProxyInstance(
            Path.class.getClassLoader(),
            new Class<?>[] {Path.class},
            (proxy, method, arguments) -> {
              throw new UnsupportedOperationException("the file system is gone");
            });
  }

  // Parses a line that must be a run of `ae plan`.
  private static PlanCommand parsed(List<String> line) {
    var run = assertInstanceOf(Invocation.Run.class, Invocation.parse(line));
    return assertInstanceOf(PlanCommand.class, run.command());
  }

  // Runs the line in the site, with a probe for the timer when the line has a limit.
  private Ran run(Path site, List<String> line) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var decisions = new ArrayList<Observed>();
    var armed = new ArrayList<Duration>();
    var run = assertInstanceOf(Invocation.Run.class, Invocation.parse(line));
    PlanCommand plan = assertInstanceOf(PlanCommand.class, run.command());
    plan.arming =
        duration -> {
          armed.add(duration);
          return () ->
              decisions.add(
                  new Observed(
                      out.toString(StandardCharsets.UTF_8),
                      err.toString(StandardCharsets.UTF_8),
                      files(site)));
        };
    var events =
        new EventSink(
            run.rendering(),
            InputStream.nullInputStream(),
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    ExitCode code = plan.run(site, events);

    return new Ran(
        code.status(),
        out.toString(StandardCharsets.UTF_8),
        err.toString(StandardCharsets.UTF_8),
        files(site),
        decisions,
        armed);
  }

  // The site of a fixture case: its base site, then its own files over it, with a protections file
  // that a published plan would replace, so a write is seen whatever the plan holds, and the
  // snapshot store's lock files, which a store a fetch made holds, so the plan's lock writes none.
  // It is made at `site`, which must not exist.
  static Path site(String name, Path site) throws IOException {
    Path directory = CASES.resolve(name);
    Path base = FIXTURES.resolve(Files.readString(directory.resolve("base.txt")).strip());
    copy(base, site);
    PlanHashTest.convertBase(site);
    if (Files.isDirectory(directory.resolve("site"))) {
      copy(directory.resolve("site"), site.resolve("bay"));
    }
    Files.writeString(site.resolve(PROTECTIONS), "{\"protections\":[],\"site\":\"stale\"}");
    for (String lock : List.of(".fetch.lock", ".plan.lock", ".prune.lock")) {
      Files.write(site.resolve(".ae-world/snapshots").resolve(lock), new byte[0]);
    }
    Files.write(site.resolve(".ae-world/.publish.lock"), new byte[0]);
    Path ownership = Files.createDirectories(site.resolve(".ae-world/ownership"));
    Files.write(ownership.resolve("lock"), new byte[0]);
    return site;
  }

  // The files and directories of a site with the bytes of the files read as Latin-1, so that equal
  // files compare equal and a created directory shows.
  private static Map<String, String> files(Path site) {
    var files = new TreeMap<String, String>();
    try (Stream<Path> walk = Files.walk(site)) {
      for (Path path : walk.toList()) {
        String name = site.relativize(path).toString();
        boolean directory = Files.isDirectory(path);
        // The run holds its lock files, which are empty, and Windows refuses to read a held one.
        boolean empty = directory || Files.size(path) == 0;
        files.put(
            name + (directory ? "/" : ""),
            empty ? "" : new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1));
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return files;
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path path : walk.filter(Files::isRegularFile).toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        Files.createDirectories(target.getParent());
        Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }
}
