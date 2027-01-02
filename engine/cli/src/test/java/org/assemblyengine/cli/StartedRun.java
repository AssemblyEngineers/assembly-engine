package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/// A run of `ae` from its real entry point, so with the log and the clock that a user's run has.
/// The log goes into a home folder that the test gives.
///
/// @param log what every process of the run wrote into the log, empty when it wrote no file
record StartedRun(int status, String out, String err, String log) {
  // The JVM says on standard error that it read the variable.
  private static final String OPTIONS = "JAVA_TOOL_OPTIONS";

  /// Runs `ae` in the directory with a home folder that is still empty. `log` is the value of
  /// `AE_LOG`, and an empty one leaves the variable out.
  static StartedRun of(Path directory, Path home, String log, List<String> arguments)
      throws IOException, InterruptedException {
    Files.createDirectories(home);
    Path out = Files.createTempFile("ae-out", "");
    Path err = Files.createTempFile("ae-err", "");
    var command = LoggedRun.command(Main.class);
    command.addAll(arguments);
    var builder =
        new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectOutput(out.toFile())
            .redirectError(err.toFile());
    var environment = builder.environment();
    // Without these two, the log folder is below the home folder on every system.
    environment.remove("LOCALAPPDATA");
    environment.remove("XDG_STATE_HOME");
    environment.put("AE_LOG", log);
    if (log.isEmpty()) environment.remove("AE_LOG");
    // A variable reaches the child processes too. The JVM splits it at spaces outside quotes.
    environment.put(OPTIONS, "\"-Duser.home=" + home + "\"");
    Process process = builder.start();
    try {
      process.getOutputStream().close();
      assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the command did not end");
      String errors =
          Files.readString(err)
              .lines()
              .filter(line -> !line.startsWith("Picked up " + OPTIONS))
              .map(line -> line + "\n")
              .collect(Collectors.joining());
      return new StartedRun(process.exitValue(), Files.readString(out), errors, written(home));
    } finally {
      process.destroyForcibly();
      Files.delete(out);
      Files.delete(err);
    }
  }

  /// The text of every file below the home folder, where nothing but the log is written.
  private static String written(Path home) throws IOException {
    var text = new StringBuilder();
    try (var files = Files.walk(home)) {
      for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
        text.append(Files.readString(file, StandardCharsets.UTF_8));
      }
    }
    return text.toString();
  }
}
