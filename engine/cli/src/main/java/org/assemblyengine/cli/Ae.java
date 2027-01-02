package org.assemblyengine.cli;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.WorldStart;
import org.assemblyengine.engine.core.Finding;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Help.Ansi;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.UsageMessageSpec;
import picocli.CommandLine.Option;

/// The `ae` command: reads a command line, runs the command and returns the exit status. A usage
/// error emits no event and says on standard error what is wrong and what to write, or with
/// `--json` writes its one finding line, and a line that asks for help prints it on standard output
/// and emits no event either. It is the root of the picocli commands, and owns the global options
/// `--json`, `--fix-confidence` and `--short`.
@Command(
    name = "ae",
    description =
        "Compiles .ae design files into exact world edits, applies them through the sync mod and"
            + " rolls them back. Finds the world at or above the current directory.",
    subcommands = {
      // In the order of [CommandHeading], so that a refusal names them as the help does.
      WorldCommand.class,
      ComponentCommand.class,
      InfoCommand.class,
      FetchCommand.class,
      QueryCommand.class,
      FmtCommand.class,
      FixCommand.class,
      KitCommand.class,
      SolveCommand.class,
      ExplainCommand.class,
      PlanCommand.class,
      AssetsCommand.class,
      RenderCommand.class,
      ReceiptCommand.class,
      ApplyCommand.class,
      CheckCommand.class,
      RollbackCommand.class,
      IndexCommand.class,
      PruneCommand.class,
      UpdateCommand.class,
      BatchCommand.class,
      LspCommand.class,
      ServeCommand.class,
      CheckSolveCommand.class
    },
    // A command word is required; picocli would write it as optional.
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class Ae {
  /// The global option that writes the events as JSON lines.
  static final String JSON = "--json";

  static final String FIX_CONFIDENCE = "--fix-confidence";

  static final String SHORT = "--short";

  /// The option that asks for the help of a command, without `--json`.
  static final String HELP = "--help";

  /// The short form of [#HELP].
  static final String HELP_LETTER = "-h";

  /// The word that asks for the help of the command named after it. Only `ae` takes it.
  static final String HELP_WORD = "help";

  /// The option that asks for the version of the tool, without `--json`.
  static final String VERSION = "--version";

  private static final String END_OF_OPTIONS = "\u0000";

  // The columns help wraps at, picocli's default, which the help fixtures were written at.
  private static final int HELP_WIDTH = 80;

  // Where `--help` sorts once any option of a command sets `order`: after all of them. Picocli
  // compares orders by subtraction, so the value stays far from the int limits.
  private static final int HELP_ORDER = 1000;

  // The solve help keeps its specified long synopsis on one line.
  private static final String SOLVE_HELP_SECTION = "solve";

  @Option(
      names = JSON,
      description =
          "Write the events as canonical JSON lines on standard output. Given before the command"
              + " word.")
  private boolean json;

  @Option(
      names = FIX_CONFIDENCE,
      description = "Include confidence for tested syntax fixes. Requires --json.")
  private boolean fixConfidence;

  @Option(names = SHORT, description = "Write one line per finding for fmt, fix, plan or solve.")
  private boolean shortFindings;

  /// Where `ae` writes: standard output and standard error, and whether help on standard output is
  /// styled with ANSI color ([Ansi#ON]) or plain ([Ansi#OFF]), which only the process that owns the
  /// streams can tell.
  ///
  /// @param protocol standard output for a protocol session that writes on a thread of its own: a
  ///   stream no other code locks, so a write blocked on a client that reads nothing holds nothing
  ///   the process needs in order to end
  record Output(PrintStream out, PrintStream err, Ansi help, OutputStream protocol) {
    /// Output whose protocol session writes to `out` itself, for a caller that ends no session it
    /// gave up on.
    Output(PrintStream out, PrintStream err, Ansi help) {
      this(out, err, help, out);
    }
  }

  /// Runs `ae` with the arguments after its name, in the site directory the command works on, for a
  /// caller whose standard output is no terminal, so any help is plain.
  static int run(List<String> arguments, Path site, PrintStream out, PrintStream err) {
    return run(arguments, site, new Output(out, err, Ansi.OFF));
  }

  /// Runs `ae` with the arguments after its name, in the site directory the command works on.
  static int run(List<String> arguments, Path site, Output output) {
    return run(arguments, site, InputStream.nullInputStream(), output);
  }

  /// Runs a command with the byte input used by a protocol session.
  static int run(List<String> arguments, Path site, InputStream input, Output output) {
    return run(arguments, site, input, output, Engine.COMPONENT_READ_TIMEOUT);
  }

  /// Runs a command as [#run(List, Path, InputStream, Output)] does, with a request of `ae
  /// component add` waiting at most `componentReadTimeout` for a byte of the host's answer.
  static int run(
      List<String> arguments,
      Path site,
      InputStream input,
      Output output,
      Duration componentReadTimeout) {
    return run(Invocation.parse(arguments), site, input, output, componentReadTimeout, null);
  }

  /// The batch caller has already checked the parsed command before giving it a shared worker.
  static int run(
      Invocation invocation,
      Path site,
      InputStream input,
      Output output,
      Duration componentReadTimeout,
      @Nullable StandaloneWorkers workers) {
    return switch (invocation) {
      case Invocation.Usage usage -> refuse(site, output, usage);
      case Invocation.Start _ -> {
        StartScreen.print(WorldStart.of(site), output);
        yield ExitCode.USAGE.status();
      }
      case Invocation.Help help -> {
        output.out().print(help.text(output.help()));
        yield ExitCode.FINISHED.status();
      }
      case Invocation.Version _ -> {
        output.out().print("ae " + ToolVersion.current() + "\n");
        yield ExitCode.FINISHED.status();
      }
      case Invocation.Run run -> {
        CommandLog.command(run.name());
        Optional<Refusal> refused = run.command().siteUsage(site);
        if (refused.isPresent()) {
          yield refuse(output, refused.orElseThrow(), run.rendering());
        }
        if (run.command() instanceof ComponentAddCommand add) {
          add.readTimeout(componentReadTimeout);
        }
        var events =
            new EventSink(
                run.rendering(),
                input,
                output.out(),
                output.err(),
                output.protocol(),
                run.fixConfidence());
        if (workers != null && run.command() instanceof SolveCommand solve) {
          yield solve.run(site, events, workers).status();
        }
        yield run.command().run(site, events).status();
      }
    };
  }

  /// A site from before assemblies existed needs conversion before an assembly can be selected.
  private static int refuse(Path site, Output output, Invocation.Usage usage) {
    CommandLog.command(usage.name());
    if (usage.missingSelection()) {
      var original = WorldLayout.conversionRequired(site);
      if (original.isPresent()) {
        var events =
            new EventSink(
                usage.rendering(), InputStream.nullInputStream(), output.out(), output.err());
        events.worldFailure(original.orElseThrow());
        return ExitCode.REFUSED.status();
      }
    }
    return refuse(output, usage.refusal(), usage.rendering());
  }

  /// Writes what a usage error says and gives its exit status. A program reads the finding's one
  /// line, and a person what is wrong and what to write.
  private static int refuse(Output output, Refusal refusal, Rendering rendering) {
    Finding finding = refusal.finding();
    CommandLog.refused(List.of(finding));
    output
        .err()
        .print(
            rendering == Rendering.JSON
                ? Lines.finding(finding) + "\n"
                : TerminalText.refused(
                    finding.code().text(),
                    refusal.text().heading(),
                    refusal.text().help(),
                    rendering));
    return ExitCode.USAGE.status();
  }

  /// The rendering the global options select.
  Rendering rendering() {
    if (json) return Rendering.JSON;
    return shortFindings ? Rendering.SHORT : Rendering.TEXT;
  }

  /// The default JSON shape omits confidence for clients that check every field.
  FixConfidence fixConfidence() {
    return fixConfidence ? FixConfidence.INCLUDE : FixConfidence.OMIT;
  }

  /// The picocli command line of `ae`, which binds its arguments to this command and to new
  /// instances of the commands under it.
  CommandLine commandLine() {
    var line = new CommandLine(this);
    // An argument that starts with `@` is that argument, never the name of a file of arguments.
    line.setExpandAtFiles(false);
    // The argument after an option that takes a value is that value whatever it starts with. A
    // value that is another option of the command is for ArgumentOrder.ValueLeftOut to refuse.
    line.setAllowOptionsAsOptionParameters(true);
    // An option and its value are two arguments; `--name=value` is an option no command takes. The
    // help writes them so too.
    line.setSeparator(" ");
    // A value is read as given. Set here, so that the system property `picocli.trimQuotes` cannot
    // change what a line means.
    line.setTrimQuotes(false);
    // No argument ends the options: `--` is an option no command takes, or the value of the option
    // before it. Picocli always has one and never reads it as a value, so it is a NUL character,
    // which no argument of a process can hold.
    line.setEndOfOptionsDelimiter(END_OF_OPTIONS);
    // Help wraps at a fixed width, never the terminal's, so plain help is the same bytes on every
    // run. Invocation.Help keeps the system property `picocli.usage.width` out too.
    line.setUsageHelpWidth(HELP_WIDTH);
    line.setUsageHelpAutoWidth(false);
    // Declared so that the help lists it, as `--help` is. [ArgumentOrder] reads it.
    line.getCommandSpec()
        .addOption(
            OptionSpec.builder(VERSION)
                .versionHelp(true)
                .order(HELP_ORDER - 1)
                .description("Print the version of ae, and run nothing. Not with --json.")
                .build());
    withHelp(line);
    return line;
  }

  /// Gives the command and every command under it `--help`, so that each help lists it. Picocli
  /// never reads the option: [ArgumentOrder] decides whether a line asks for help.
  private static void withHelp(CommandLine line) {
    var help =
        OptionSpec.builder(HELP)
            .usageHelp(true)
            .order(HELP_ORDER)
            .description("Print this help, and run nothing. Not with --json.")
            .build();
    line.getCommandSpec().addOption(help);
    // The help of a command starts with its usage line. The header of a command is only the line
    // the command list of its group shows, so the help leaves it out.
    line.getHelpSectionMap().put(UsageMessageSpec.SECTION_KEY_HEADER, _ -> "");
    // Options and the synopsis keep their declared order. Picocli's sort upper-cases the names
    // with the default locale, which orders `image` after `view` under a Turkish locale.
    line.getCommandSpec().usageMessage().sortOptions(false).sortSynopsis(false);

    if (line.getParent() == null) {
      line.getHelpSectionMap().put(UsageMessageSpec.SECTION_KEY_COMMAND_LIST, CommandHeading::list);
      // The headings of the list take the place of the one word above it.
      line.getCommandSpec()
          .usageMessage()
          .commandListHeading("")
          .footer("", "First steps: " + StartScreen.FIRST_STEPS);
    } else {
      withServerGuide(line.getCommandSpec().usageMessage());
      withExample(line);
    }

    for (CommandLine command : line.getSubcommands().values()) {
      withHelp(command);
    }
  }

  /// Ends a description that asks for a server with the address of the guide. An annotation cannot
  /// hold it, since it names the version. It is a line of its own, which picocli does not break.
  private static void withServerGuide(UsageMessageSpec usage) {
    var description = new ArrayList<>(List.of(usage.description()));
    if (!description.contains(ServerSetup.HELP)) return;
    description.add(ServerSetup.guide());
    usage.description(description.toArray(String[]::new));
  }

  /// Ends the help of a command under `ae` with its example.
  private static void withExample(CommandLine line) {
    var footer = new ArrayList<String>();
    if (line.getCommand() instanceof FmtCommand
        || line.getCommand() instanceof FixCommand
        || line.getCommand() instanceof PlanCommand) {
      footer.add("Use ae --short before the command word for one line per finding.");
    }
    if (UsageText.SHORT_COMMANDS.contains(line.getCommandName())) {
      footer.add("Use ae --json --fix-confidence before the command for tested syntax fixes.");
      footer.add("The sure field means certain or likely. Preferred ranks the suggested fixes.");
    }
    footer.addAll(HelpExample.of(line.getCommandSpec()).footer());
    line.getCommandSpec().usageMessage().footer(footer.toArray(String[]::new));

    if (line.getCommand() instanceof SolveCommand) {
      line.getHelpSectionMap()
          .put(
              SOLVE_HELP_SECTION,
              renderer -> renderer.colorScheme().ansi().string(SolveCommand.HELP));
      line.setHelpSectionKeys(List.of(SOLVE_HELP_SECTION, UsageMessageSpec.SECTION_KEY_FOOTER));
    }
  }
}
