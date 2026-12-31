package org.assemblyengine.cli;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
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

    /// Exactly one operation mode is required.
    Optional<UsageCause> usage() {
      if (preview && confirmation != null) return Optional.of(UsageCause.UNEXPECTED_ARGUMENT);
      if (!preview && confirmation == null) return Optional.of(UsageCause.MISSING_OPTION);
      return Optional.empty();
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
    public Optional<UsageCause> usage() {
      if (assembly.equals("shared")) return Optional.of(UsageCause.INVALID_VALUE);
      return choice.usage();
    }

    @Override
    public ExitCode run(Path root, EventSink events) {
      var output = json ? events.asJson() : events;
      return SiteCommand.reportingFailure(
          output,
          () -> {
            var confirmation = choice.confirmation;
            if (choice.preview) return report(output, WorldConversion.preview(root, assembly));
            if (confirmation == null) return ExitCode.USAGE;
            return report(
                output, WorldConversion.convert(root, assembly, confirmation, counter(output)));
          });
    }
  }

  /// Restore only the original files while the conversion inventory is still exact.
  @Command(
      name = "undo-conversion",
      description = "Restore original files before the first change.",
      preprocessor = ArgumentOrder.Arguments.class)
  static final class Undo implements SiteCommand {
    @Option(names = Ae.JSON, description = "Write one canonical JSON object.")
    private boolean json;

    @Mixin private Choice choice = new Choice();

    @Override
    public Optional<UsageCause> usage() {
      return choice.usage();
    }

    @Override
    public ExitCode run(Path root, EventSink events) {
      var output = json ? events.asJson() : events;
      return SiteCommand.reportingFailure(
          output,
          () -> {
            var confirmation = choice.confirmation;
            if (choice.preview) return report(output, WorldConversion.undoPreview(root));
            if (confirmation == null) return ExitCode.USAGE;
            return report(output, WorldConversion.undo(root, confirmation, counter(output)));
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
          output, () -> report(output, WorldConversion.recover(root, counter(output))));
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
  private static ExitCode report(EventSink events, JsonObject result) {
    events.emit(new Event.WorldConversion(result));
    if (new JsonString("refused").equals(result.members().get("status"))) return ExitCode.REFUSED;
    if (result.members().get("preview") instanceof JsonObject preview
        && preview.members().get("refusals") instanceof JsonArray refusals
        && !refusals.elements().isEmpty()) return ExitCode.REFUSED;
    return ExitCode.FINISHED;
  }
}
