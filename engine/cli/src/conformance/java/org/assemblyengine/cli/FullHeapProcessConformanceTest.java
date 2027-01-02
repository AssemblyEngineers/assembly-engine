package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Fills the heap of `ae` processes and reads what they say. The messages are those of
/// `full-heap/cases.txt` for the same command and heap.
class FullHeapProcessConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "full-heap");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> PLAN =
      List.of(
          "plan",
          "--assembly",
          "bay",
          "--snapshot",
          "78a0bf5ab3486b7b8defbe3aa1ab0a8e014ed5a76436fb4c2319e42cdfcdc07a",
          "--registry",
          "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0");
  private static final int WAIT_SECONDS = 120;

  @TempDir Path work;

  /// What a process printed and how it ended.
  private record Ran(int status, String out, String err) {}

  @Test
  void aPlanThatFillsItsHeapSaysHowToRunItAgain() throws Exception {
    Path world = world();
    String message = message("plan-small");

    Ran failed = ae(world, "64m", PLAN, "");

    assertEquals(3, failed.status(), failed::toString);
    assertEquals("engine fault fits-in-memory: " + message + "\n", failed.err());
    assertEquals("", failed.out());

    var named = Pattern.compile("AE_PLAN_MAX_HEAP=([0-9]+[mg])").matcher(failed.err());
    assertTrue(named.find(), failed::toString);
    Ran planned = ae(world, named.group(1), PLAN, "");
    assertEquals(0, planned.status(), planned::toString);
  }

  @Test
  void theFailedEventHasTheSameMessage() throws Exception {
    String message = message("plan-small");
    var json = Stream.concat(Stream.of("--json"), PLAN.stream()).toList();

    Ran failed = ae(world(), "64m", json, "");

    assertEquals(3, failed.status(), failed::toString);
    assertEquals("engine fault fits-in-memory: " + message + "\n", failed.err());
    assertFailed(message, failed.out());
  }

  @Test
  void aCommandWithoutAHeapSettingNamesNone() throws Exception {
    Path world = world();
    Files.writeString(
        world.resolve("bay/many.ae"),
        IntStream.range(0, 200_000)
            .mapToObj(index -> "item a" + index + " { mode = 4 }\n")
            .collect(Collectors.joining()));
    String message = message("fmt-small");

    Ran failed = ae(world, "32m", List.of("--json", "fmt"), "");

    assertEquals(3, failed.status(), failed::toString);
    assertEquals("engine fault fits-in-memory: " + message + "\n", failed.err());
    assertFailed(message, failed.out());
  }

  @Test
  void aBatchThatFillsItsHeapSaysHowToRunItAgain() throws Exception {
    Path world = world();
    String request =
        JSON.writeValueAsString(java.util.Map.of("id", "1", "site", world.toString(), "args", PLAN))
            + "\n";

    Ran failed = ae(world, "64m", List.of("batch"), request);

    assertEquals(3, failed.status(), failed::toString);
    assertEquals("engine fault fits-in-memory: " + message("batch-small") + "\n", failed.err());
    assertEquals("", failed.out());
  }

  @Test
  void anotherErrorAboutMemoryKeepsItsText() throws Exception {
    Ran failed =
        java(
            world(),
            List.of("-Xmx64m", "-XX:MaxDirectMemorySize=16m", FullHeapChild.class.getName()),
            "");

    assertEquals(3, failed.status(), failed::toString);
    assertTrue(
        failed.err().startsWith("engine fault OutOfMemoryError: Cannot reserve "),
        failed::toString);
    assertEquals("", failed.out());
  }

  private static void assertFailed(String message, String out) {
    var event = JSON.readTree(out.lines().toList().getLast());
    assertEquals("failed", event.path("event").asString(), out);
    assertEquals("engine", event.path("fault").path("kind").asString(), out);
    assertEquals("fits-in-memory", event.path("fault").path("invariant").asString(), out);
    assertEquals(message, event.path("fault").path("message").asString(), out);
  }

  private static String message(String name) throws IOException {
    return Files.readAllLines(FIXTURES.resolve("cases.txt")).stream()
        .map(line -> line.split("\\|", -1))
        .filter(fields -> fields[0].equals(name))
        .map(fields -> fields[5])
        .findFirst()
        .orElseThrow();
  }

  private Path world() throws IOException {
    Path source = FIXTURES.resolve("world");
    Path target = work.resolve("world");
    try (Stream<Path> files = Files.walk(source)) {
      for (Path file : files.toList()) {
        Files.copy(file, target.resolve(source.relativize(file).toString()));
      }
    }
    return target;
  }

  private Ran ae(Path world, String heap, List<String> arguments, String input)
      throws IOException, InterruptedException {
    // A batch takes the lock of a store natively, which Java warns about unless it is allowed to.
    var command =
        new ArrayList<>(
            List.of("-Xmx" + heap, "--enable-native-access=ALL-UNNAMED", Main.class.getName()));
    command.addAll(arguments);
    return java(world, command, input);
  }

  /// Runs a JVM. Its standard input stays open until it ends, since a batch whose input closes ends
  /// its session and drops what it was doing.
  private Ran java(Path directory, List<String> arguments, String input)
      throws IOException, InterruptedException {
    var command = new ArrayList<String>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.addAll(arguments);

    Path out = work.resolve("out.txt");
    Path err = work.resolve("err.txt");
    var builder =
        new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectOutput(out.toFile())
            .redirectError(err.toFile());
    builder
        .environment()
        .keySet()
        .removeAll(List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"));
    builder.environment().put("AE_LOG", "off");
    Process process = builder.start();
    try (var stdin = process.getOutputStream()) {
      stdin.write(input.getBytes(StandardCharsets.UTF_8));
      stdin.flush();
      if (!process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly().waitFor();
        throw new AssertionError("the process did not end: " + Files.readString(out));
      }
    }
    return new Ran(
        process.exitValue(),
        Files.readString(out, StandardCharsets.UTF_8),
        Files.readString(err, StandardCharsets.UTF_8));
  }
}
