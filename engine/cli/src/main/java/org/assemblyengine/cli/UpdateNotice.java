package org.assemblyengine.cli;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineIoException;

/// The line that tells a person at a terminal, at most once a day, that a newer `ae` is out.
///
/// The notice is a courtesy after a command that worked, so whatever goes wrong here is silence.
/// Only [#turn], which a person asks for, reports a failure.
record UpdateNotice(UserFolders folders) {
  private static final Duration LIMIT = Duration.ofSeconds(1);

  // Java can tell a terminal only from standard input and standard output together. The launcher
  // `bin/ae-java` sets this property when standard error is one too.
  private static final String ERROR_TERMINAL = "ae.stderr.terminal";

  private static final String SETTINGS = "engine-settings-1";
  private static final String SWITCH = "updateNotice";
  private static final String CHECK = "update-check-1";
  private static final String DAY = "day";

  /// What a person chooses for the notice.
  enum Setting {
    ON,
    OFF
  }

  /// A run of `ae` that is over.
  ///
  /// @param terminals whether standard input, standard output and standard error are each a
  ///   terminal
  record Finished(
      List<String> arguments, int status, boolean terminals, Map<String, String> environment) {
    Finished {
      arguments = List.copyOf(arguments);
      environment = Map.copyOf(environment);
    }

    /// Whether a person watched the run and it may end with a notice.
    boolean takesNotice() {
      boolean updating =
          arguments.stream()
              .filter(word -> !word.startsWith("-"))
              .findFirst()
              .filter("update"::equals)
              .isPresent();
      return terminals
          && status == ExitCode.FINISHED.status()
          && environment.getOrDefault("CI", "").isEmpty()
          && !arguments.contains(Ae.JSON)
          && !updating;
    }
  }

  /// The notice that this process ends with after it ran the arguments with this status, or empty.
  /// The output of the command has to be written before, so that nothing waits for the request.
  static Optional<String> ofProcess(List<String> arguments, int status) {
    boolean terminals = Boolean.getBoolean(ERROR_TERMINAL) && Main.atTerminal();
    if (!new Finished(arguments, status, terminals, System.getenv()).takesNotice()) {
      return Optional.empty();
    }
    try {
      var around = UpdateCommand.Surroundings.ofProcess();
      return around
          .folders()
          .flatMap(folders ->
              around
                  .releases()
                  .flatMap(releases ->
                      new UpdateNotice(folders)
                          .line(around.copy().get(), around.running(), releases, today())));
    } catch (UncheckedIOException | InvalidPathException _) {
      // The system has no resources left for a client, or Java cannot express the folder of this
      // copy as a path. The command still worked.
      return Optional.empty();
    }
  }

  /// The day in UTC. The build allows the notice to read the clock here and nowhere else.
  private static LocalDate today() {
    return LocalDate.now(ZoneOffset.UTC);
  }

  /// The notice for the copy that runs, or empty when none is due or nothing newer is out. It asks
  /// the releases file only once on each `day`.
  Optional<String> line(
      InstalledCopy copy, ReleaseNumber running, ReleasesFile releases, LocalDate day) {
    String command =
        switch (copy) {
          case InstalledCopy.FromScript _ -> "ae update";
          case InstalledCopy.FromHomebrew _ -> "brew upgrade ae";
          case InstalledCopy.Other _ -> "";
        };
    if (command.isEmpty() || !on() || asked(day)) return Optional.empty();
    // The day is recorded first. A request that hangs or is cut off then costs one day's notice
    // and not a second after every command.
    try {
      replace(check(), CHECK, DAY, new JsonString(day.toString()));
    } catch (IOException _) {
      return Optional.empty();
    }
    return releases
        .newest(LIMIT)
        .filter(newest -> newest.newerThan(running))
        .map(newest ->
            "ae "
                + newest
                + " is out. Run `"
                + command
                + "` to install it, or `ae update --notice off` to hide this.\n");
  }

  /// Turns the notice on or off for the current user.
  void turn(Setting setting) throws EngineIoException {
    Path file = settings();
    try {
      replace(file, SETTINGS, SWITCH, setting == Setting.ON ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    } catch (IOException failure) {
      throw new EngineIoException(file.toString(), "writing the setting", failure);
    }
  }

  /// A file that cannot be read may be there to turn the notice off, so it does. A link that leads
  /// nowhere is such a file.
  private boolean on() {
    if (Files.notExists(settings(), LinkOption.NOFOLLOW_LINKS)) return true;
    return member(settings(), SETTINGS, SWITCH)
        .filter(value -> value == JsonBoolean.TRUE)
        .isPresent();
  }

  private boolean asked(LocalDate day) {
    return member(check(), CHECK, DAY).filter(new JsonString(day.toString())::equals).isPresent();
  }

  private Path settings() {
    return folders.settings().resolve("settings.json");
  }

  private Path check() {
    return folders.cache().resolve("update-check.json");
  }

  /// A member of a file in `format`, or empty when the file does not say.
  private static Optional<JsonValue> member(Path file, String format, String name) {
    try {
      if (CanonicalJson.readValue(Files.readAllBytes(file))
              instanceof ReadResult.Accepted(JsonObject read)
          && new JsonString(format).equals(read.members().get("format"))) {
        return Optional.ofNullable(read.members().get(name));
      }
      return Optional.empty();
    } catch (IOException _) {
      return Optional.empty();
    }
  }

  /// Writes a file with one member, which a reader finds whole or not at all.
  private static void replace(Path file, String format, String name, JsonValue value)
      throws IOException {
    var object = new JsonObject(Map.of("format", new JsonString(format), name, value));
    Path folder = Files.createDirectories(file.resolveSibling(""));
    Path scratch = Files.createTempFile(folder, "ae-", ".tmp");
    try {
      Files.write(scratch, CanonicalJson.write(object));
      Files.move(scratch, file, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(scratch);
    }
  }
}
