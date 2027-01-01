package org.assemblyengine.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;
import org.assemblyengine.logging.LogFolder;
import org.assemblyengine.logging.LogSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// The frame of an `ae` process in its log file: where the file is, which version ran on what, how
/// long it took and how it ended.
///
/// The time comes from the caller and goes only into the log. No command is given it, so no output
/// can depend on it.
final class RunLog {
  private static final String PRODUCT = "Assembly Engine";
  private static final String FILE_PREFIX = "ae";
  private static final String SWITCH = "AE_LOG";
  private static final String OFF = "off";

  private static final Logger LOG = LoggerFactory.getLogger(RunLog.class);

  private RunLog() {}

  /// The settings of the log file, or empty when the environment turns the file off or the system
  /// names no folder for it.
  static Optional<LogSettings> settings(Map<String, String> environment, InstantSource clock) {
    if (OFF.equalsIgnoreCase(environment.get(SWITCH))) return Optional.empty();
    return LogFolder.of(PRODUCT)
        .map(folder ->
            new LogSettings(
                folder,
                FILE_PREFIX,
                Path.of(Objects.requireNonNull(System.getProperty("user.home"))),
                Level.INFO,
                clock));
  }

  /// Runs the process's work and returns its exit status. A run that an exception ends has no last
  /// line here, since the exception is logged by what handles it.
  static int record(InstantSource clock, IntSupplier work) {
    // The version with its build, as four numbers alone are masked like a server's address.
    LOG.info(
        "ae {} started (Java {}, {} {} {})",
        ToolVersion.current(),
        Runtime.version(),
        System.getProperty("os.name"),
        System.getProperty("os.version"),
        System.getProperty("os.arch"));
    Instant started = clock.instant();
    int status = work.getAsInt();
    long took = Duration.between(started, clock.instant()).toMillis();
    LOG.info("ended with status {}{} after {} ms", status, name(status), took);
    return status;
  }

  /// The name of a status as the end of its number, empty for a status `ae` does not define.
  private static String name(int status) {
    return Arrays.stream(ExitCode.values())
        .filter(code -> code.status() == status)
        .map(code -> " (" + code + ")")
        .collect(Collectors.joining());
  }
}
