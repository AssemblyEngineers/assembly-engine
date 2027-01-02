package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Replays against the packaged `ae serve`, each case in a JVM of its own: every case of the
/// language server's fixtures, the supported serve sessions, and the two help cases.
public final class ServeRuntimeConformance {
  private static final ObjectMapper JSON = new ObjectMapper();

  /// The session cases of the `ae serve` fixtures this run replays.
  static final List<String> SESSIONS =
      List.of(
          "before-bound",
          "initialize-options",
          "kits",
          "kits-any-state",
          "members",
          "members-utf16",
          "no-authoring",
          "print",
          "print-comments",
          "print-parity",
          "print-refusals",
          "settings-groups",
          "settings-protections",
          "slot");

  /// The help cases of the `ae serve` fixtures.
  static final List<String> HELP = List.of("help-root", "help-serve");

  private ServeRuntimeConformance() {}

  /// One test per case, the language server's first by name, then the sessions and the help.
  public static Stream<DynamicTest> tests(Path engineDir) throws IOException {
    Path engine = engineDir.toAbsolutePath();
    Path fixtures = FixtureRoots.fromEngine(engine);
    Stream<DynamicTest> lsp =
        LspRuntimeCases.enumerate(fixtures).stream()
            .map(fixture ->
                DynamicTest.dynamicTest(
                    "lsp " + fixture.getFileName(),
                    () ->
                        inTemporary(temporary ->
                            replay(
                                engine,
                                fixture,
                                temporary.resolve("site"),
                                ServeRuntimeConformance::withServe))));
    Stream<DynamicTest> sessions =
        sessions(fixtures.resolve("serve")).stream()
            .map(name ->
                DynamicTest.dynamicTest(
                    "serve " + name,
                    () ->
                        inTemporary(temporary ->
                            replay(
                                engine,
                                fixtures.resolve("serve").resolve(name),
                                temporary.resolve("site"),
                                ServeRuntimeConformance::withServe))));
    Stream<DynamicTest> help =
        HELP.stream()
            .map(name ->
                DynamicTest.dynamicTest(
                    "serve " + name,
                    () ->
                        inTemporary(temporary ->
                            help(engine, fixtures.resolve("serve").resolve(name), temporary))));
    Stream<DynamicTest> effects =
        Stream.of(
            DynamicTest.dynamicTest(
                "engine event control",
                () -> {
                  assumeObservableEffects();
                  inTemporary(temporary ->
                      SessionEffects.verifyEngineEvent(
                          engine, temporary.resolve("site"), LspRuntimeConformance.TIMEOUT));
                }),
            DynamicTest.dynamicTest(
                "child engine event control",
                () -> {
                  assumeObservableEffects();
                  inTemporary(temporary ->
                      SessionEffects.verifyChildEngineEvent(
                          engine, temporary.resolve("site"), LspRuntimeConformance.TIMEOUT));
                }));
    return Stream.of(lsp, sessions, help, effects).flatMap(tests -> tests);
  }

  private static void assumeObservableEffects() {
    Assumptions.assumeTrue(
        SessionEffects.observable(),
        "The test observes file effects in the JDK's Unix file system.");
  }

  /// Exercises coordinated cleanup of a real child under the selected shutdown mode.
  public static void shutdownControl(Path temporary, boolean automatic, boolean unrelated)
      throws Exception {
    LspOperationObserverTest.concurrentFailureDuringShutdown(temporary, automatic, unrelated);
  }

  /// Checks a daemon child stop against concurrent front shutdown.
  public static void daemonStopDuringShutdown(Path temporary) throws Exception {
    LspOperationObserverTest.daemonStopDuringShutdown(temporary);
  }

  /// Exercises checkpoint control against the packaged compile child.
  public static void checkpointReplacement(Path temporary) throws Exception {
    LspOperationObserverTest.replacesTheRealPackagedCompileChildCheckpoint(temporary);
  }

  /// Checks a checkpoint request before the packaged child has compiled.
  public static void checkpointBeforeCompile(Path temporary, boolean timeout) throws Exception {
    LspOperationObserverTest.verifyPreCompile(temporary, timeout);
  }

  /// Requires the classified session corpus to match the session directories on disk.
  static List<String> sessions(Path serve) throws IOException {
    try (Stream<Path> entries = Files.list(serve)) {
      List<String> found =
          entries
              .filter(Files::isDirectory)
              .filter(path ->
                  List.of("scenario.json", "client.jsonl", "server.jsonl", "kinds.txt").stream()
                      .anyMatch(file -> Files.exists(path.resolve(file))))
              .map(path -> path.getFileName().toString())
              .sorted()
              .toList();
      if (found.isEmpty()
          || !found.equals(SESSIONS)
          || found.stream()
              .anyMatch(
                  name -> !Files.isRegularFile(serve.resolve(name).resolve("scenario.json")))) {
        throw new IOException("serve sessions differ: expected " + SESSIONS + ", got " + found);
      }
      return found;
    }
  }

  /// A line of the language server's transcript as `ae serve` sends it: an `initialize` result has
  /// the namespaces of `ae serve` in `capabilities.experimental.ae.serve`, and every other line is
  /// the language server's.
  static String withServe(String line) {
    JsonNode message;
    try {
      message = JSON.readTree(line);
    } catch (JacksonException _) {
      return line;
    }
    JsonNode ae = message.path("result").path("capabilities").path("experimental").path("ae");
    if (!(ae instanceof ObjectNode extensions)) {
      return line;
    }
    ObjectNode serve = extensions.putObject("serve");
    serve.putArray("namespaces").add("job").add("scene").add("tool").add("workspace");
    serve.put("protocol", 1);
    return JSON.writeValueAsString(message);
  }

  private static void replay(Path engine, Path fixture, Path site, UnaryOperator<String> expected)
      throws Exception {
    if (fixture.getFileName().toString().equals("no-place")) {
      LspRuntimeConformance.missingWorld(engine, fixture, site, true);
      return;
    }
    List<String> command = LspRuntimeConformance.command(engine, fixture, "serve");
    if (fixture.getFileName().toString().equals("print-parity")) {
      ServeRuntimeParity.run(engine, fixture, site, command, expected);
    } else {
      LspRuntimeReplay.run(
          engine.getParent(),
          fixture,
          site,
          command,
          LspRuntimeConformance.TIMEOUT,
          LspRuntimeProcess.Observation.ISOLATED,
          expected);
    }
  }

  /// Runs a help case's arguments and compares its standard output and exit status exactly.
  private static void help(Path engine, Path fixture, Path directory) throws Exception {
    var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
    command.addAll(Files.readAllLines(fixture.resolve("command.txt"), StandardCharsets.UTF_8));
    Process process =
        new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    process.getOutputStream().close();
    byte[] stdout = process.getInputStream().readAllBytes();
    if (!process.waitFor(LspRuntimeConformance.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
      process.destroyForcibly();
      throw new IOException(fixture.getFileName() + ": ae did not exit");
    }

    int expectedExit =
        Integer.parseInt(
            Files.readString(fixture.resolve("exit.txt"), StandardCharsets.UTF_8).strip());
    String expectedOut = Files.readString(fixture.resolve("stdout.txt"), StandardCharsets.UTF_8);
    String actualOut = new String(stdout, StandardCharsets.UTF_8);
    if (process.exitValue() != expectedExit || !actualOut.equals(expectedOut)) {
      throw new IOException(
          fixture.getFileName()
              + ": expected exit "
              + expectedExit
              + " and\n"
              + expectedOut
              + "got exit "
              + process.exitValue()
              + " and\n"
              + actualOut);
    }
  }

  /// A body that works in a temporary directory.
  private interface Body {
    void run(Path temporary) throws Exception;
  }

  /// Runs the body in a fresh temporary directory and deletes the directory afterwards.
  private static void inTemporary(Body body) throws Exception {
    Path temporary = Files.createTempDirectory("ae-serve-replay-").toRealPath();
    try {
      body.run(temporary);
    } finally {
      try (Stream<Path> paths = Files.walk(temporary)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(path);
        }
      }
    }
  }
}
