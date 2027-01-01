package org.assemblyengine.cli;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.UsageCause;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae update`: installs the newest version of `ae` after a person agreed to it. It works on no
/// world. The install script does the work, so an update and a first install pass the same checks.
@Command(
    name = "update",
    description = "Installs the newest version of ae, after asking.",
    preprocessor = ArgumentOrder.Arguments.class)
final class UpdateCommand implements SiteCommand {
  private static final Duration LIMIT = Duration.ofSeconds(10);

  private static final String NOTES =
      "https://github.com/AssemblyEngineers/assembly-engine/releases/tag/ae-";

  @Option(names = "--yes", description = "Install without asking.")
  boolean yes;

  @Option(
      names = "--notice",
      paramLabel = "<on|off>",
      converter = Form.Notice.class,
      description =
          "Turn the daily line about a newer version on or off for you, and install nothing.")
  UpdateNotice.@Nullable Setting notice;

  private @Nullable Surroundings surroundings;

  /// What the command finds around it.
  ///
  /// @param copy finds how the running copy is installed at the moment it is asked
  /// @param releases the file that names the newest version, if there is one to ask
  /// @param terminal whether a person can read the question and answer it
  /// @param folders where the person's setting is kept, if they have a home folder
  record Surroundings(
      Supplier<InstalledCopy> copy,
      ReleaseNumber running,
      Optional<ReleasesFile> releases,
      boolean terminal,
      Optional<UserFolders> folders) {
    /// What is around this process.
    static Surroundings ofProcess() {
      return new Surroundings(
          () -> InstalledCopy.of(Path.of(System.getProperty("java.home"))),
          ReleaseNumber.parse(ToolVersion.current()).orElseThrow(),
          ReleasesFile.in(System.getenv()),
          Optional.ofNullable(System.console()).map(Console::isTerminal).orElse(false),
          UserFolders.of(
              System.getProperty("os.name"),
              Path.of(System.getProperty("user.home")),
              System.getenv()));
    }
  }

  /// Runs the command in other surroundings than those of the process.
  void in(Surroundings other) {
    surroundings = other;
  }

  /// The command talks with a person, so it has no events for a program.
  @Override
  public Optional<Refusal> usage(UsageText.Typed line) {
    if (yes && notice != null) {
      return Optional.of(
          Refusal.of(
              UsageCause.UNEXPECTED_ARGUMENT,
              UsageText.apart(line.command(), "--yes", "--notice")));
    }
    boolean json =
        line.command().root().userObject() instanceof Ae ae && ae.rendering() == Rendering.JSON;
    if (!json) return Optional.empty();
    return Optional.of(Refusal.of(UsageCause.UNKNOWN_OPTION, UsageText.updateWithoutJson()));
  }

  @Override
  public ExitCode run(Path site, EventSink events) {
    events.explainFindings();
    Surroundings around = surroundings == null ? Surroundings.ofProcess() : surroundings;
    return SiteCommand.reportingFailure(
        events,
        () -> {
          if (notice != null) return turnNotice(notice, around, events);
          return switch (around.copy().get()) {
            case InstalledCopy.FromHomebrew _ -> refused(events, Cause.HOMEBREW);
            case InstalledCopy.Other _ -> refused(events, Cause.OTHER_COPY);
            case InstalledCopy.FromScript copy -> update(copy, around, events);
          };
        });
  }

  /// The setting belongs to the person and not to a copy, so any copy can change it.
  private static ExitCode turnNotice(
      UpdateNotice.Setting setting, Surroundings around, EventSink events)
      throws EngineIoException {
    UserFolders folders =
        around
            .folders()
            .orElseThrow(() ->
                new EngineIoException(
                    "~", "finding your home folder", new NoSuchFileException("user.home")));
    new UpdateNotice(folders).turn(setting);
    events
        .output()
        .print(
            switch (setting) {
              case ON -> "ae says when a newer version is out, at most once a day.\n";
              case OFF -> "ae no longer says when a newer version is out.\n";
            });
    return ExitCode.FINISHED;
  }

  /// Asks for the newest version, then the person, and installs only after both answered.
  private ExitCode update(InstalledCopy.FromScript copy, Surroundings around, EventSink events)
      throws EngineIoException {
    Optional<ReleaseNumber> answer = around.releases().flatMap(file -> file.newest(LIMIT));
    if (answer.isEmpty()) return refused(events, Cause.NO_ANSWER);

    ReleaseNumber newest = answer.get();
    var out = events.output();
    if (!newest.newerThan(around.running())) {
      out.print("ae " + around.running() + " is the newest version.\n");
      return ExitCode.FINISHED;
    }
    if (!yes && !around.terminal()) return refused(events, Cause.NO_TERMINAL);

    out.print("ae " + around.running() + " -> " + newest + "\n");
    out.print("Release notes: " + NOTES + newest + "\n");
    if (!yes) {
      out.print("Install it? [y/N] ");
      out.flush();
      if (!agreed(events.input())) {
        out.print("Nothing was changed.\n");
        return ExitCode.FINISHED;
      }
    }
    // Another update may have finished while the question stood here.
    if (!around.copy().get().equals(copy)) return refused(events, Cause.OTHER_COPY);
    // The script writes to the same terminal or file, after what stands here.
    out.flush();
    if (install(copy, newest) != 0) return refused(events, Cause.NOT_INSTALLED);

    Path old = copy.home().resolve(copy.folder().getFileName()).resolve("ae");
    out.print(
        "To go back to ae "
            + around.running()
            + ": ln -sf "
            + UsageText.shell(old.toString())
            + " "
            + UsageText.shell(copy.link().toString())
            + "\n");
    return ExitCode.FINISHED;
  }

  /// Whether the next line says yes. The end of the input is no answer, and so a no.
  private static boolean agreed(InputStream input) throws EngineIoException {
    try {
      String line =
          new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8)).readLine();
      if (line == null) return false;
      return List.of("y", "yes").contains(line.strip().toLowerCase(Locale.ROOT));
    } catch (IOException failure) {
      throw new EngineIoException("standard input", "reading the answer", failure);
    }
  }

  /// Runs the install script for the version and the folders of this copy, and returns its exit
  /// status.
  private static int install(InstalledCopy.FromScript copy, ReleaseNumber version)
      throws EngineIoException {
    String script = copy.script().toString();
    var builder = new ProcessBuilder("/bin/sh", script).inheritIO();
    builder.environment().put("AE_VERSION", version.toString());
    builder.environment().put("AE_HOME", copy.home().toString());
    builder.environment().put("AE_BIN", String.valueOf(copy.link().getParent()));
    try {
      Process process = builder.start();
      try {
        return ended(process);
      } catch (InterruptedException _) {
        process.destroy();
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("interrupted while installing");
      }
    } catch (IOException failure) {
      throw new EngineIoException(script, "running the install script", failure);
    }
  }

  /// Waits for the script. When this process is told to end first, the script is told too, so that
  /// it installs nothing after the person saw the update end. Only an interrupt from the keyboard
  /// reaches the script without that. The hook stays, since it does nothing to a script that ended.
  private static int ended(Process script) throws InterruptedException {
    try {
      Runtime.getRuntime().addShutdownHook(new Thread(script::destroy));
    } catch (IllegalStateException _) {
      // This process is ending already, and it runs no hook that comes now.
      script.destroy();
    }
    return script.waitFor();
  }

  private static ExitCode refused(EventSink events, Cause cause) {
    var finding = new Finding.Plain(Code.TOOL_UPDATE, cause, Place.NONE, "");
    events.emit(new Event.Refused(List.of(finding)));
    return ExitCode.REFUSED;
  }
}
