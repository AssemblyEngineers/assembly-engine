package org.assemblyengine.cli;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.core.UsageCause;
import org.assemblyengine.engine.world.WorldConversion;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

/// Conversion and recovery address the given root directly, including old and interrupted roots.
final class WorldConversionCommand {
  private WorldConversionCommand() {}

  /// A preview and a confirmation must be separate invocations.
  static final class Choice {
    @Option(names = "--preview", description = "Inspect changes without writing files.")
    private boolean preview;

    @Option(
        names = "--confirm",
        paramLabel = "<fingerprint>",
        description = "Confirm the exact preview.")
    private @Nullable String confirmation;

    Optional<String> confirmation() {
      return Optional.ofNullable(confirmation);
    }

    /// Exactly one operation mode is required.
    Optional<Refusal> usage(UsageText.Typed line) {
      if (preview && confirmation != null) {
        return Optional.of(
            Refusal.of(
                UsageCause.UNEXPECTED_ARGUMENT,
                UsageText.apart(line.command(), "--preview", "--confirm")));
      }
      if (!preview && confirmation == null) {
        return Optional.of(Refusal.of(UsageCause.MISSING_OPTION, needed(line, List.of())));
      }
      return Optional.empty();
    }

    /// Whether the options of a line name a mode.
    static boolean isGiven(Set<String> options) {
      return options.contains("--preview") || options.contains("--confirm");
    }

    /// The text for a line that names no mode, with what else it leaves out named first. Either
    /// mode completes it, so each has a line of its own.
    static UsageText.Text needed(UsageText.Typed line, List<String> required) {
      var items = new ArrayList<>(required.stream().map(UsageText::code).toList());
      items.add(UsageText.code("--preview") + " or " + UsageText.code("--confirm <fingerprint>"));
      var lines = new ArrayList<String>();
      for (String mode : List.of("--preview", "--confirm <fingerprint>")) {
        var added = new ArrayList<>(required);
        added.add(mode);
        lines.add(line.with(added));
      }
      return UsageText.needs(line.command(), items, lines);
    }
  }

  /// Convert exactly one original site into a single-assembly world.
  @Command(
      name = "convert",
      description = "Convert original files into a world.",
      preprocessor = ArgumentOrder.Arguments.class)
  static final class Convert implements SiteCommand {
    @Option(names = Ae.JSON, description = "Write one canonical JSON object.")
    private boolean json;

    @Option(
        names = "--assembly",
        required = true,
        converter = Form.Name.class,
        paramLabel = "<name>",
        description = "Assembly name.")
    private String assembly = "";

    @Mixin private Choice choice = new Choice();

    @Override
    public Optional<Refusal> usage(UsageText.Typed line) {
      if (assembly.equals("shared")) {
        return Optional.of(
            Refusal.of(
                UsageCause.INVALID_VALUE,
                UsageText.notAccepted(assembly, "--assembly", new Form.AssemblyName())));
      }
      return choice.usage(line);
    }

    @Override
    public ExitCode run(Path root, EventSink events) {
      var output = json ? events.asJson() : events;
      return SiteCommand.reportingFailure(
          output,
          () -> {
            var confirmation = choice.confirmation;
            if (choice.preview)
              return report(
                  output, new Event.WorldConversion(WorldConversion.review(root, assembly)));
            if (confirmation == null) return ExitCode.USAGE;
            return report(
                output,
                new Event.WorldConversion(
                    WorldConversion.convert(root, assembly, confirmation, counter(output))));
          });
    }
  }

  /// Restore only the original files while the conversion inventory is still exact.
  @Command(
      name = "undo-conversion",
      description = "Restore original files before the first change to the world.",
      preprocessor = ArgumentOrder.Arguments.class)
  static final class Undo implements SiteCommand {
    @Option(names = Ae.JSON, description = "Write one canonical JSON object.")
    private boolean json;

    @Mixin private Choice choice = new Choice();

    @Override
    public Optional<Refusal> usage(UsageText.Typed line) {
      return choice.usage(line);
    }

    @Override
    public ExitCode run(Path root, EventSink events) {
      var output = json ? events.asJson() : events;
      return SiteCommand.reportingFailure(
          output,
          () -> {
            var confirmation = choice.confirmation;
            if (choice.preview)
              return report(output, new Event.WorldConversion(WorldConversion.undoReview(root)));
            if (confirmation == null) return ExitCode.USAGE;
            return report(
                output,
                new Event.WorldConversion(
                    WorldConversion.undo(root, confirmation, counter(output))));
          });
    }
  }

  /// Resume an interrupted operation according to its durable decision.
  @Command(
      name = "recover",
      description = "Recover an interrupted conversion or undo.",
      preprocessor = ArgumentOrder.Arguments.class)
  static final class Recover implements SiteCommand {
    @Option(names = Ae.JSON, description = "Write one canonical JSON object.")
    private boolean json;

    @Override
    public ExitCode run(Path root, EventSink events) {
      var output = json ? events.asJson() : events;
      return SiteCommand.reportingFailure(
          output,
          () ->
              report(
                  output,
                  new Event.WorldConversion(WorldConversion.recover(root, counter(output)))));
    }
  }

  /// A console describes stdin and stdout. Stderr can still be redirected independently, so use
  /// bounded, newline-terminated updates when its destination is unknown.
  private static Progress counter(EventSink events) {
    return counter(events.error());
  }

  /// Keep diagnostics separate from the result even when stdout is piped.
  static Progress counter(PrintStream error) {
    return (done, total) -> {
      if (done != total && done % 250 != 0) return;
      error.print("entries " + done + " of " + total + "\n");
      error.flush();
    };
  }

  /// Preserve the complete preview even when its findings prevent publication.
  static ExitCode report(EventSink events, Event.WorldConversion result) {
    events.emit(result);
    if (!result.refused(events.rendering())) return ExitCode.FINISHED;
    CommandLog.refused(result);
    return ExitCode.REFUSED;
  }
}
