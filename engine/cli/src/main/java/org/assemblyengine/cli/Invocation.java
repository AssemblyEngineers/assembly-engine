package org.assemblyengine.cli;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine;
import picocli.CommandLine.Help.Ansi;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.Model.ArgSpec;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.ParameterException;
import picocli.CommandLine.TypeConversionException;

/// What a command line asks for: a command to run in a rendering, a command's help, the version of
/// the tool, where to start when it is empty, or a usage error. The commands, their options and
/// their help are the picocli commands under [Ae]; `--json` is global and so written before the
/// command word.
sealed interface Invocation {
  /// A command line that parses: the command to run, with its arguments bound, and the rendering
  /// its events are written in.
  ///
  /// @param events the form of the events when they are JSON
  /// @param name the words that name the command, such as `ae world create`
  record Run(Rendering rendering, EventForm events, SiteCommand command, String name)
      implements Invocation {}

  /// A command line no command accepts, with why, the rendering that is said in, and whether the
  /// line leaves out which assembly of the site it means.
  ///
  /// @param name the words that name the command the line reached, which is `ae` for a line that
  ///   names no command there is
  record Usage(Refusal refusal, Rendering rendering, boolean missingSelection, String name)
      implements Invocation {

    Finding finding() {
      return refusal.finding();
    }
  }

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

  /// A command line with nothing on it.
  record Start() implements Invocation {}

  /// The system property picocli reads for the width of help.
  String USAGE_WIDTH = "picocli.usage.width";

  /// Reads the arguments that follow `ae`.
  static Invocation parse(List<String> arguments) {
    if (arguments.isEmpty()) return new Start();
    return parse(arguments, new Ae().commandLine());
  }

  /// Parse against the supplied root, including commands installed only for conformance checks.
  static Invocation parse(List<String> arguments, CommandLine line) {
    Ae ae = line.getCommand();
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

      CommandSpec reached = parsed.getLast().getCommandSpec();
      UsageText.Typed typed = typed(reached, arguments);
      var leftOut = ArgumentOrder.ValueLeftOut.of(typed);
      return command
          .usage(typed)
          .map(leftOut::inWords)
          .or(leftOut::alone)
          .<Invocation>map(refusal ->
              new Usage(
                  refusal.shown(reached),
                  refusedIn(reached, arguments),
                  false,
                  reached.qualifiedName()))
          .orElseGet(
              () -> new Run(ae.rendering(), ae.eventForm(), command, reached.qualifiedName()));
    } catch (UsageError e) {
      CommandSpec refused = e.getCommandLine().getCommandSpec();
      return new Usage(
          e.refusal().shown(refused),
          refusedIn(refused, arguments),
          e.missingSelection(),
          refused.qualifiedName());
    } catch (ParameterException e) {
      // ArgumentOrder accepts only a line whose order picocli reads, so what picocli refuses after
      // it is a value a converter of Form refused.
      if (e.getCause() instanceof TypeConversionException) {
        CommandSpec refused = e.getCommandLine().getCommandSpec();
        Refusal value =
            ArgumentOrder.ValueLeftOut.of(typed(refused, arguments))
                .inWords(Refusal.of(UsageCause.INVALID_VALUE, notAccepted(e)));
        return new Usage(
            value.shown(refused), refusedIn(refused, arguments), false, refused.qualifiedName());
      }
      throw new EngineFault(
          "argument-order-agrees-with-picocli", Objects.requireNonNullElse(e.getMessage(), ""));
    }
  }

  /// The options of `ae` at the start of a line, before the first command word, with the value of
  /// the one that takes a value. The words are not checked, since a refused line is read too.
  static List<String> global(List<String> arguments) {
    int next = 0;
    while (next < arguments.size()) {
      boolean value = next > 0 && arguments.get(next - 1).equals(Ae.EVENTS);
      if (!value && !arguments.get(next).startsWith("-")) break;
      next += 1;
    }
    return arguments.subList(0, next);
  }

  /// The words typed after the word of `command`.
  private static UsageText.Typed typed(CommandSpec command, List<String> arguments) {
    int options = global(arguments).size();
    int depth = 0;
    for (CommandSpec above = command.parent(); above != null; above = above.parent()) {
      depth += 1;
    }
    return new UsageText.Typed(command, arguments.subList(options + depth, arguments.size()));
  }

  /// The rendering of a refusal. It is read from the words themselves, because a line can be
  /// refused before picocli has bound any option. The `--json` of a command that has one of its own
  /// counts.
  private static Rendering refusedIn(CommandSpec command, List<String> arguments) {
    List<String> global = global(arguments);
    boolean own = command.parent() != null && command.findOption(Ae.JSON) != null;
    if (global.contains(Ae.JSON) || (own && arguments.contains(Ae.JSON))) {
      return Rendering.JSON;
    }
    return global.contains(Ae.SHORT) ? Rendering.SHORT : Rendering.TEXT;
  }

  /// What to say about a value that the converter of an option or an id refused.
  private static UsageText.Text notAccepted(ParameterException refused) {
    ArgSpec argument = Objects.requireNonNull(refused.getArgSpec(), "a refused value's argument");
    String subject =
        argument instanceof OptionSpec option ? option.longestName() : argument.paramLabel();
    return UsageText.notAccepted(
        Objects.requireNonNull(refused.getValue(), "a refused value"), subject, form(argument));
  }

  /// The form of a value that can be refused: its converter, or a whole number, which picocli reads
  /// itself.
  static Form<?> form(ArgSpec argument) {
    for (ITypeConverter<?> converter : argument.converters()) {
      if (converter instanceof Form<?> form) {
        return form;
      }
    }
    if (argument.type() == int.class) {
      return new Form.WholeNumber();
    }
    throw new EngineFault(
        "every-converted-value-has-a-form", "`" + argument.paramLabel() + "` has no form");
  }
}
