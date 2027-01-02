package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/// Checks the JVM arguments from the source launcher, including the launch path the timer shares.
class PlanHeapConformanceTest {
  private static final Path CASES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-heap", "cases.txt");
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final String MAIN = "org.assemblyengine.cli/org.assemblyengine.cli.Main";
  private static final String OVERRIDE = "AE_PLAN_MAX_HEAP";
  private static final String INVALID_SIZE = "R-PHEAP-4";
  private static final long WAIT_SECONDS = 10;

  @TempDir Path work;

  @TestFactory
  @DisabledOnOs(
      value = OS.WINDOWS,
      disabledReason = "The source launcher is a shell script, which Windows cannot start.")
  Stream<DynamicTest> everyCase() throws IOException {
    List<String> cases = Files.readAllLines(CASES);
    assertFalse(cases.isEmpty(), "the launcher fixtures hold no case");
    Path checkout = prepareLauncher();
    return cases.stream()
        .map(line -> line.split("\\|", -1))
        .map(fields -> dynamicTest(fields[0], () -> checkArguments(checkout, fields)));
  }

  private Path prepareLauncher() throws IOException {
    Path checkout = Files.createDirectory(work.resolve("checkout with spaces"));
    Path bin = Files.createDirectory(checkout.resolve("bin"));
    for (String name : List.of("ae", "ae-java")) {
      Files.copy(
          REPOSITORY.resolve("bin").resolve(name),
          bin.resolve(name),
          StandardCopyOption.COPY_ATTRIBUTES);
    }
    Path gradle = Files.createDirectory(checkout.resolve("engine")).resolve("gradlew");
    Files.writeString(gradle, "#!/bin/sh\nexit 0\n");
    Files.setPosixFilePermissions(gradle, PosixFilePermissions.fromString("rwx------"));

    Path java = Files.createDirectories(work.resolve("jdk with spaces/bin")).resolve("java");
    Files.writeString(
        java,
        """
        #!/bin/sh
        printf '%s\\n' "$@"
        """);
    Files.setPosixFilePermissions(java, PosixFilePermissions.fromString("rwx------"));
    return checkout;
  }

  private void checkArguments(Path checkout, String[] fields)
      throws IOException, InterruptedException {
    List<String> cli = fields[2].isEmpty() ? List.of() : List.of(fields[2].split(" "));
    List<String> heap = fields[4].equals("<none>") ? List.of() : List.of(fields[4]);
    var command = new ArrayList<String>();
    command.add(checkout.resolve("bin/ae").toString());
    command.addAll(cli);

    Path output = work.resolve(fields[0] + ".txt");
    ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile());
    builder.environment().put("JAVA_HOME", work.resolve("jdk with spaces").toString());
    if (fields[3].equals("<unset>")) {
      builder.environment().remove(OVERRIDE);
    } else {
      builder.environment().put(OVERRIDE, fields[3]);
    }
    Process process = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
    if (!process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) {
      process.destroyForcibly().waitFor();
      throw new AssertionError("the launcher did not start Java");
    }

    List<String> actual = Files.readAllLines(output);
    assertEquals(0, process.exitValue(), actual.toString());
    int offset = heap.size();
    assertEquals(heap, actual.subList(0, offset));

    boolean startsWithForm =
        !cli.isEmpty() && List.of("--json", "--short").contains(cli.getFirst());
    int commandIndex = startsWithForm ? 1 : 0;
    if (commandIndex < cli.size() && List.of("solve", "batch").contains(cli.get(commandIndex))) {
      assertEquals("--enable-native-access=org.assemblyengine.cli", actual.get(offset));
      offset++;
    }

    assertEquals("--module-path", actual.get(offset));
    assertEquals(List.of("--module", MAIN), actual.subList(offset + 2, offset + 4));
    assertEquals(cli, actual.subList(offset + 4, actual.size()));

    if (fields[1].equals(INVALID_SIZE)) {
      checkStartupFailure(command, fields[3], heap.getFirst());
    }
  }

  /// Compares the launcher with a direct JVM startup without fixing any vendor's diagnostic text.
  private void checkStartupFailure(List<String> command, String override, String heap)
      throws IOException, InterruptedException {
    String javaHome = System.getProperty("java.home");
    Path java = Path.of(javaHome, "bin", "java");
    ProcessBuilder direct = new ProcessBuilder(java.toString(), heap, "-version");
    ProcessBuilder launcher = new ProcessBuilder(command);
    launcher.environment().put("JAVA_HOME", javaHome);
    launcher.environment().put(OVERRIDE, override);

    Path expected = work.resolve("direct-jvm-error.txt");
    Path actual = work.resolve("launcher-jvm-error.txt");
    int directStatus = startupStatus(direct, expected);
    int launcherStatus = startupStatus(launcher, actual);

    assertNotEquals(0, directStatus, "the invalid size must fail in Java itself");
    assertNotEquals(0, launcherStatus, "the launcher must propagate the JVM failure");
    String diagnostic = Files.readString(expected);
    assertFalse(diagnostic.isBlank(), "the JVM must write a startup diagnostic");
    assertEquals(diagnostic, Files.readString(actual));
  }

  private int startupStatus(ProcessBuilder builder, Path diagnostic)
      throws IOException, InterruptedException {
    builder
        .environment()
        .keySet()
        .removeAll(List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"));
    Process process =
        builder
            .directory(work.toFile())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(diagnostic.toFile())
            .start();
    if (!process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) {
      process.destroyForcibly().waitFor();
      throw new AssertionError("the invalid heap size did not end Java");
    }
    return process.exitValue();
  }
}
