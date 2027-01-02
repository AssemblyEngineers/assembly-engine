package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Whole programs log to real files. Whatever happens to the log, a program prints and returns the
/// same as without one.
@Timeout(120)
final class LoggingProcessTest {
  private static final Result UNDISTURBED = new Result(3, "done\n", "warned\n");

  @TempDir Path temp;
  private Path folder;

  /// What a user and a script see of a program.
  private record Result(int status, String out, String err) {}

  /// A program and the files that take its output.
  private record Running(Process process, Path out, Path err) {
    Result result() throws IOException, InterruptedException {
      assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the program did not end");
      return new Result(process.exitValue(), text(out), text(err));
    }

    private static String text(Path path) throws IOException {
      return Files.readString(path).replace("\r\n", "\n");
    }
  }

  @BeforeEach
  void prepare() {
    folder = temp.resolve("logs");
  }

  @Test
  void writesNothingUntilItIsStarted() throws IOException, InterruptedException {
    assertEquals(UNDISTURBED, start("off", "many", "a").result());
  }

  @Test
  void keepsEveryLineOfSeveralProcessesWhole() throws IOException, InterruptedException {
    var programs = new ArrayList<Running>();
    for (String name : List.of("a", "b", "c", "d")) {
      programs.add(start(folder.toString(), "many", name));
    }
    for (Running program : programs) assertEquals(UNDISTURBED, program.result());

    List<String> lines = lines();
    for (String name : List.of("a", "b", "c", "d")) {
      List<String> own = lines.stream().filter(line -> line.contains(": " + name + " ")).toList();
      assertEquals(2_000, own.size());
      for (int line = 0; line < own.size(); line++) {
        assertTrue(own.get(line).endsWith("] program: " + name + " " + line + " end"));
      }
    }
    assertEquals(8_000, lines.size());
  }

  @Test
  void writesDaysAndTimesInUtcWhateverTheTimeZone() throws IOException, InterruptedException {
    // It is never the same day in these two.
    for (String zone : List.of("Etc/GMT+12", "Etc/GMT-14")) {
      var command = command(folder.toString(), "threads");
      command.add(1, "-Duser.timezone=" + zone);
      assertEquals(UNDISTURBED, start(command).result());
    }

    assertEquals(18, lines().size());
    for (String line : lines()) assertTrue(line.matches("\\S+\\+00:00 INFO .*"), line);
    try (var files = Files.list(folder)) {
      for (Path file : files.toList()) {
        String day = Files.readAllLines(file).getLast().substring(0, "2027-01-31".length());
        assertTrue(file.getFileName().toString().contains(day), file + " ends on " + day);
      }
    }
  }

  @Test
  void writesDownWhyAProgramCrashed() throws IOException, InterruptedException {
    assertEquals(new Result(70, "", ""), start(folder.toString(), "crash").result());

    String log = String.join("\n", lines());
    assertTrue(log.contains("about to fail"), log);
    assertTrue(
        log.contains("the program failed\n    java.lang.IllegalStateException: broken"), log);
    assertTrue(log.contains("LoggingProgram.main(LoggingProgram.java:"), log);
  }

  @Test
  void goesOnAfterAProgramThatWasKilled() throws IOException, InterruptedException {
    Running killed = start(folder.toString(), "forever", "a");
    while (!hasLogged() && killed.process().isAlive()) Thread.sleep(5);
    killed.process().destroyForcibly().waitFor();
    assertEquals(UNDISTURBED, start(folder.toString(), "many", "b").result());

    List<String> lines = lines();
    assertTrue(lines.stream().anyMatch(line -> line.contains(": a ")));
    assertEquals(2_000, lines.stream().filter(line -> line.matches("20.*: b \\d+ end")).count());
  }

  @Test
  @DisabledOnOs(OS.WINDOWS) // Java cannot ask a program to end there, only kill it.
  void writesTheLastLinesWhenASignalEndsTheProgram() throws IOException, InterruptedException {
    Running stopped = start(folder.toString(), "waiting", "a");
    while (Files.size(stopped.out()) == 0 && stopped.process().isAlive()) Thread.sleep(1);
    stopped.process().destroy();

    assertEquals(new Result(143, "waiting\n", ""), stopped.result());
    assertEquals(2_000, lines().size());
  }

  @Test
  void writesTheLastLinesOfAProgramThatHaltsItself() throws IOException, InterruptedException {
    assertEquals(new Result(5, "", ""), start(folder.toString(), "halt", "a").result());
    assertEquals(2_000, lines().size());
  }

  @Test
  void canBeAskedToWriteOutWithoutALog() throws IOException, InterruptedException {
    assertEquals(new Result(5, "", ""), start("off", "halt", "a").result());
  }

  @Test
  void leavesAProgramAloneThatIsAlreadyEnding() throws IOException, InterruptedException {
    assertEquals(UNDISTURBED, start("off", "late", folder.toString()).result());
  }

  @Test
  void logsFromThreadsThatAllBeginAtOnce() throws IOException, InterruptedException {
    assertEquals(UNDISTURBED, start(folder.toString(), "threads").result());
    assertEquals(9, lines().size(), lines().toString());
  }

  @Test
  void logsObjectsWithoutRelyingOnThem() throws IOException, InterruptedException {
    assertEquals(UNDISTURBED, start(folder.toString(), "objects").result());

    List<String> lines = lines();
    assertEquals(2, lines.size(), lines.toString());
    assertTrue(
        lines
            .getFirst()
            .endsWith("[no text, because of java.lang.IllegalStateException] [1, 2] null"),
        lines.getFirst());
    assertTrue(
        lines
            .getLast()
            .endsWith(
                "a={} b=[no text, because of java.lang.IllegalStateException] key=[removed]"
                    + " with keys"),
        lines.getLast());
  }

  @Test
  void findsAnExceptionAmongTheArgumentsOfABuilder() throws IOException, InterruptedException {
    assertEquals(UNDISTURBED, start(folder.toString(), "builder").result());

    String log = String.join("\n", lines());
    assertTrue(
        log.contains("cannot read a.ae\n    java.lang.IllegalStateException: broken\n"), log);
  }

  @Test
  void worksWithoutAFolder() throws IOException, InterruptedException {
    Files.writeString(folder, "a file where the folder should be");
    assertEquals(UNDISTURBED, start(folder.toString(), "many", "a").result());
    assertEquals(UNDISTURBED, start(folder.resolve("below").toString(), "many", "a").result());
  }

  @Test
  void worksWithAFolderItMayNotWriteTo() throws IOException, InterruptedException {
    Files.createDirectories(folder);
    assumeTrue(folder.toFile().setWritable(false) && !Files.isWritable(folder));
    try {
      assertEquals(UNDISTURBED, start(folder.toString(), "many", "a").result());
      assertTrue(lines().isEmpty());
    } finally {
      assertTrue(folder.toFile().setWritable(true));
    }
  }

  @Test
  void worksWhenNoMoreFitsOnTheDisk() throws IOException, InterruptedException {
    Path shell = Path.of("/bin/sh");
    assumeTrue(Files.isExecutable(shell));
    // A limit on the size of a file ends a write in the middle, just like a full disk.
    var command =
        new ArrayList<>(List.of(shell.toString(), "-c", "ulimit -f 16; exec \"$@\"", "sh"));
    command.addAll(command(folder.toString(), "many", "a"));

    assertEquals(UNDISTURBED, start(command).result());
    assertFalse(lines().isEmpty());
    assertTrue(lines().size() < 2_000);

    assertEquals(UNDISTURBED, start(folder.toString(), "many", "b").result());
    assertEquals(2_000, lines().stream().filter(line -> line.matches("20.*: b \\d+ end")).count());
  }

  private Running start(String... arguments) throws IOException {
    return start(command(arguments));
  }

  private Running start(List<String> command) throws IOException {
    Path out = Files.createTempFile(temp, "out", "");
    Path err = Files.createTempFile(temp, "err", "");
    var builder = new ProcessBuilder(command);
    builder.redirectOutput(out.toFile()).redirectError(err.toFile());
    return new Running(builder.start(), out, err);
  }

  private static List<String> command(String... arguments) {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:-UsePerfData",
                "-cp",
                System.getProperty("java.class.path"),
                LoggingProgram.class.getName()));
    command.addAll(List.of(arguments));
    return command;
  }

  private boolean hasLogged() throws IOException {
    return Files.isDirectory(folder) && !lines().isEmpty();
  }

  private List<String> lines() throws IOException {
    var lines = new ArrayList<String>();
    try (var files = Files.list(folder)) {
      for (Path file : files.sorted().toList()) lines.addAll(Files.readAllLines(file));
    }
    // Processes that write at the same moment may leave an empty line between them.
    lines.removeIf(String::isEmpty);
    return lines;
  }
}
