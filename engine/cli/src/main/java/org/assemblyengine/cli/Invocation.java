package org.assemblyengine.cli;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine;
import picocli.CommandLine.Help.Ansi;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.TypeConversionException;

/// What a command line asks for: a command to run in a rendering, a command's help, the version of
/// the tool, or a usage error. The commands, their options and their help are the picocli commands
/// under [Ae]; `--json` is global and so written before the command word.
sealed interface Invocation {
  /// A command line that parses: the command to run, with its arguments bound, and the rendering
  /// its events are written in.
  record Run(Rendering rendering, SiteCommand command) implements Invocation {}

  /// A command line no command accepts, with the finding that says why.
  record Usage(Finding finding, Optional<Rendering> missingSelection) implements Invocation {}

  /// A command line that asks for the help of a command.
  record Help(CommandLine command) implements Invocation {
    /// The help, styled with ANSI color when `ansi` is [Ansi#ON]. Plain help (`ansi` [Ansi#OFF]) is
    /// the same bytes on every run, with a line feed at the end of each line whatever the platform
    /// writes. Only [Ansi#ON] and [Ansi#OFF] are used, so the system property `picocli.ansi`, which
    /// picocli reads only for [Ansi#AUTO], changes nothing.
    ///
    /// The width is the one [Ae#commandLine] pins. Picocli lets the system property
    /// `picocli.usage.width` win over any width a command sets, and its value `AUTO` asks the
    /// terminal, so the property is set aside while the help is written and put back after. `ae`
    /// writes help on its one thread, so nothing else reads the property meanwhile.
    String text(Ansi ansi) {
      String width = System.clearProperty(USAGE_WIDTH);
      try {
        return command.getUsageMessage(ansi).replace(System.lineSeparator(), "\n");
      } finally {
        if (width != null) {
          System.setProperty(USAGE_WIDTH, width);
        }
      }
    }
  }

  /// A command line that asks for the version of the tool.
  record Version() implements Invocation {}

  /// The system property picocli reads for the width of help.
  String USAGE_WIDTH = "picocli.usage.width";

  /// Reads the arguments that follow `ae`.
  static Invocation parse(List<String> arguments) {
    var ae = new Ae();
    CommandLine line = ae.commandLine();

    try {
      List<CommandLine> parsed =
          line.parseArgs(arguments.toArray(String[]::new)).asCommandLineList();

      // A line that asks for help stops at the command whose help it asks for.
      if (parsed.getLast().isUsageHelpRequested()) {
        return new Help(parsed.getLast());
      }
      if (line.isVersionHelpRequested()) {
        return new Version();
      }

      if (!(parsed.getLast().getCommand() instanceof SiteCommand command)) {
        throw new EngineFault(
            "line-ends-at-a-command-that-runs",
            "a line that parses ends at `" + parsed.getLast().getCommandName() + "`");
      }

      return command
          .usage()
          .<Invocation>map(Invocation::usage)
          .orElseGet(() -> new Run(ae.rendering(), command));
    } catch (UsageError e) {
      return new Usage(
          e.finding(), e.missingSelection() ? Optional.of(ae.rendering()) : Optional.empty());
    } catch (ParameterException e) {
      // ArgumentOrder accepts only a line whose order picocli reads, so what picocli refuses after
      // it is a value a converter of Form refused.
      if (e.getCause() instanceof TypeConversionException) {
        return usage(UsageCause.INVALID_VALUE);
      }
      throw new EngineFault(
          "argument-order-agrees-with-picocli", Objects.requireNonNullElse(e.getMessage(), ""));
    }
  }

  private static Invocation usage(UsageCause cause) {
    return new Usage(cause.finding(), Optional.empty());
  }
}
