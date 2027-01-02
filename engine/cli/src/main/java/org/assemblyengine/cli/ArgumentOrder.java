package org.assemblyengine.cli;

import static org.assemblyengine.cli.UsageText.code;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Stack;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.UsageCause;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.IParameterPreprocessor;
import picocli.CommandLine.Model.ArgSpec;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;

/// Finds whether a command line asks for help, and otherwise the cause of a usage error: by reading
/// the arguments after a command word from the left and stopping at the first one where a row of
/// the command's table holds.
///
/// Picocli finds the errors of a line in an order of its own, and it accepts lines the command line
/// refuses, such as an option before a command's id or `--name=value`. So each command reads its
/// arguments here, as picocli's preprocessor for the command, before picocli reads any of them, and
/// picocli only binds a line whose shape is already accepted. The commands' options and ids are
/// read from picocli's model of the command, so the rows are written once for every command. What
/// only a value shows, at the end of the line, is left to the converters of [Form], except for a
/// command that [ValuesAsRead] checks, which reads the value of an option where it is given.
///
/// A line without `--json` asks for help when `--help` or `-h` is where a command word is due, or
/// is an argument after the words of a command that runs and not the value of one of its options,
/// and then no row below is read. `ae help` followed by the words of a command asks for the help of
/// that command. With `--json`, `--help` is an option no command takes. One table serves every
/// command that runs:
///
/// | Arguments | Cause |
/// |---|---|
/// | A command that takes an id, and none | `missing_option` |
/// | The first, where the id is due, is an option the command takes | `missing_option` |
/// | The first, where the id is due, starts with `-` | `unknown_option` |
/// | The first, where the id is due, is not of the id's form | `invalid_value` |
/// | A [DashWordIsAnOption] command, which takes no argument, and the first starts with `-` | `unknown_option` |
/// | A command that takes no argument at all, and any | `unexpected_argument` |
/// | An argument where an option is due does not start with `-` | `unexpected_argument` |
/// | An option the command does not take | `unknown_option` |
/// | An option that is taken once, given a second time | `unexpected_argument` |
/// | An option that takes a value, with none after it | `missing_option` |
/// | For a command read by [ValuesAsRead], the value of an option is not of its form | `invalid_value` |
/// | At the end, a required option is not given | `missing_option` |
///
/// [ValueLeftOut] refuses an option that has another option of the command as its value, also one
/// joined to a value as in `--name=value`. [Invocation] asks it last, once the table, the forms of
/// the values and the command accept the line.
///
/// An option is due after the id, after a flag and after an option's value. The argument after an
/// option that takes a value is read as that value whatever it starts with. `ae fmt` takes any
/// number of files among its options, so to it a word that does not start with `-` is a file.
final class ArgumentOrder {
  // What picocli's preprocessor sets to have the help of the command printed.
  private static final String USAGE_HELP_REQUESTED = "usageHelpRequested";

  // What picocli's preprocessor sets to have the version of the tool printed.
  private static final String VERSION_REQUESTED = "versionHelpRequested";

  // The options of `ae component add`.
  private static final String DISTRIBUTION = "--distribution";
  private static final String VERSION = "--version";
  private static final String FILE = "--file";
  private static final String REPLACE = "--replace";
  // Stands for the id among the options given, which no option is called.
  private static final String ID = "<id>";

  // The options of `ae solve`.
  private static final String STALE = "--stale";
  private static final String ASSEMBLY = "--assembly";
  private static final String COMPONENT = "--component";
  private static final String SOLVER = "--solver";

  // The options of `ae fetch snapshot`.
  private static final String REGION = "--region";
  private static final String RESUME = "--resume";
  private static final List<String> BOX_OPTIONS = List.of("--cx", "--cz", "--count-x", "--count-z");

  private ArgumentOrder() {}

  /// A command that takes no argument and reads a word starting with `-` as an option it does not
  /// take, where another command that takes nothing reads any word as an argument it does not take.
  interface DashWordIsAnOption {}

  /// A command with a flag that it reads itself, right after its name and nowhere else. Picocli
  /// does not know the flag, so a line written again has to be told to keep it.
  interface LeadingFlag {
    /// The name of the flag, which the command reads itself.
    String flag();

    /// The flag, when the line has it anywhere other than as the value of an option.
    Optional<String> typedFlag();

    /// Whether the flag stood where the command takes it.
    boolean flagLed();
  }

  /// A command with options that are given all together or not at all, which no option says of
  /// itself.
  interface OptionsTogether {
    /// The names of those options.
    List<String> together();
  }

  /// Checks the arguments of `ae` or of a command that groups others: the group's own flags, each
  /// once, then the word of a command it groups, or `--help` in its place, or `help` or `--version`
  /// in the place of the first word after `ae`.
  static final class CommandWord implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      List<String> ordered = inOrder(arguments);
      var flags = new LinkedHashSet<String>();
      List<String> words = afterFlags(ordered, command, flags);
      boolean json = checkModes(command, flags, words);
      if (!json && !words.isEmpty()) {
        if (isHelp(words.getFirst(), words)) {
          info.put(USAGE_HELP_REQUESTED, true);
          return true;
        }
        if (command.parent() == null && words.getFirst().equals(Ae.HELP_WORD)) {
          askForHelp(arguments, command, words.subList(1, words.size()));
          return false;
        }
        if (asksForVersion(words.getFirst(), command)) {
          info.put(VERSION_REQUESTED, true);
          return true;
        }
      }

      commandWord(words, command)
          .ifPresent(refusal -> {
            throw new UsageError(command, refusal);
          });
      return false;
    }

    /// The words after the group's own flags, each of which is added to `flags`. A flag given twice
    /// ends them.
    private static List<String> afterFlags(
        List<String> ordered, CommandSpec command, Set<String> flags) {
      Map<String, OptionSpec> options = taken(command);
      int next = 0;
      while (next < ordered.size()) {
        OptionSpec option = options.get(ordered.get(next));
        if (option == null || !flags.add(ordered.get(next))) break;
        next += 1;
        if (option.arity().max() == 0) continue;
        if (next == ordered.size() || ordered.get(next).startsWith("-")) {
          throw new UsageError(command, noValue(option).orElseThrow());
        }
        String value = ordered.get(next);
        if (!inForm(option, value)) {
          throw new UsageError(
              command, notAccepted(value, option.longestName(), form(option)).orElseThrow());
        }
        next += 1;
      }
      return ordered.subList(next, ordered.size());
    }

    /// Refuses a flag for the shape of the output that does not go with the others or the command,
    /// and returns whether the line asks for JSON.
    private static boolean checkModes(CommandSpec command, Set<String> flags, List<String> words) {
      // The root reads `--json` before any command under it is read, so only the root itself
      // finds it among its own flags.
      boolean json = flags.contains(Ae.JSON) || chosenJson(command);
      if (flags.contains(Ae.SHORT)
          && (json || words.isEmpty() || !UsageText.SHORT_COMMANDS.contains(words.getFirst()))) {
        throw new UsageError(
            command, Refusal.of(UsageCause.UNKNOWN_OPTION, refusedShort(command, flags, words)));
      }
      if (flags.contains(Ae.EVENTS) && !json) {
        throw new UsageError(
            command, Refusal.of(UsageCause.UNKNOWN_OPTION, UsageText.eventsNeedJson()));
      }
      return json;
    }

    /// Why `--short` does not stand where it does.
    private static UsageText.Text refusedShort(
        CommandSpec root, Set<String> flags, List<String> words) {
      if (words.isEmpty()) return UsageText.needsShortCommand(root);
      String first = words.getFirst();
      if (flags.contains(first)) return UsageText.twice(first);
      if (first.equals(Ae.HELP_WORD) || isHelp(first) || root.findOption(first) != null) {
        return UsageText.notShort(first);
      }
      if (first.startsWith("-")) return UsageText.option(root, first, words);
      return root.subcommands().containsKey(first)
          ? UsageText.notShort(root.qualifiedName() + " " + first)
          : UsageText.noCommand(root, first);
    }

    /// Reads the words after `ae help` as the words of a command, and leaves picocli the line that
    /// asks that command for its help. To every command `help` is no word of `ae`, so a line this
    /// refuses has an unknown command, whatever stands in it.
    private static void askForHelp(Stack<String> arguments, CommandSpec root, List<String> words) {
      CommandSpec reached = root;
      var path = new ArrayList<String>();
      for (int at = 0; at < words.size(); at++) {
        String word = words.get(at);
        if (isHelp(word)) continue;
        if (!reached.subcommands().containsKey(word)) {
          UsageText.Text text =
              word.startsWith("-")
                  ? notWithHelp(root, path, words.subList(at, words.size()))
                  : UsageText.noCommand(reached, word);
          throw new UsageError(reached, Refusal.of(UsageCause.UNKNOWN_COMMAND, text));
        }
        path.add(word);
        reached = reached.subcommands().get(word).getCommandSpec();
      }
      // Picocli keeps the next argument on the top of the stack.
      arguments.clear();
      arguments.push(Ae.HELP);
      for (String word : path.reversed()) {
        arguments.push(word);
      }
    }

    /// Why the first of the words left, an option, does not stand after `ae help` and the words of
    /// `path`, with the line that leaves the options out. The other words stay if they name a
    /// command.
    private static UsageText.Text notWithHelp(
        CommandSpec root, List<String> path, List<String> left) {
      var others = new ArrayList<>(path);
      left.stream().filter(word -> !word.startsWith("-")).forEach(others::add);
      Stream<String> command = namesACommand(root, others) ? others.stream() : Stream.empty();
      String line = UsageText.line(root, Stream.concat(Stream.of(Ae.HELP_WORD), command));
      return UsageText.notWithHelp(left.getFirst(), line);
    }

    /// Whether the words are a command of `root`, each a command of the one before it. No words
    /// name `root` itself.
    private static boolean namesACommand(CommandSpec root, List<String> words) {
      CommandSpec reached = root;
      for (String word : words) {
        if (!reached.subcommands().containsKey(word)) return false;
        reached = reached.subcommands().get(word).getCommandSpec();
      }
      return true;
    }

    /// Whether a word is the option of this command that asks for the version. Only `ae` has one.
    private static boolean asksForVersion(String word, CommandSpec command) {
      return command.options().stream()
          .anyMatch(option -> option.versionHelp() && option.longestName().equals(word));
    }
  }

  /// Checks the arguments of a command that runs by the table of [ArgumentOrder].
  static final class Arguments implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      return check(arguments, command, info);
    }
  }

  /// Checks the arguments of a command that runs by the table of [ArgumentOrder], and reads the
  /// value of each option where the option is given, so a value outside its form is the cause only
  /// if no row above it holds at an argument to its left: the row `invalid_value` stands between
  /// `missing_option` for a value that is not there and the required options not given at the end.
  static final class ValuesAsRead implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      return check(
          arguments, command, info, (words, spec) -> afterCommand(words, spec, Values.AS_READ));
    }
  }

  /// When the value of an option is checked against its form.
  private enum Values {
    /// After the whole line is accepted, by the converter picocli runs on the value.
    AT_THE_END,
    /// At the option, before the arguments to its right are read.
    AS_READ
  }

  /// Checks the arguments still to read of a command that runs: returns whether they ask for its
  /// help, which picocli then prints without reading them, and otherwise throws the usage error of
  /// the first row of the table of [ArgumentOrder] that holds.
  static boolean check(Stack<String> arguments, CommandSpec command, Map<String, Object> info) {
    return check(arguments, command, info, atTheEnd());
  }

  /// Checks the arguments of `ae fmt`, which takes its files among its flag in any place.
  static final class FmtArguments implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      return check(arguments, command, info, ArgumentOrder::afterFmt);
    }
  }

  /// The cause for the arguments of `ae fmt`: the first option the command does not take, or one
  /// given a second time. Whether the site holds a file is for the command to say once the line is
  /// accepted.
  private static Optional<Refusal> afterFmt(List<String> arguments, CommandSpec command) {
    Map<String, OptionSpec> options = taken(command);
    var given = new LinkedHashSet<String>();
    for (String word : arguments) {
      if (!word.startsWith("-")) {
        continue;
      }
      if (!options.containsKey(word)) {
        return unknown(command, word, arguments);
      }
      if (!given.add(word)) {
        return twice(word);
      }
    }
    return Optional.empty();
  }

  /// Checks the arguments of `ae fetch snapshot`, whose box or regions decide which options go
  /// together, by the table of [ArgumentOrder] and [#fetchTogether].
  static final class FetchSnapshotArguments implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      return check(arguments, command, info, ArgumentOrder::afterFetchSnapshot);
    }
  }

  /// Checks the arguments of `ae prune scene` by the table of [ArgumentOrder], and refuses a line
  /// that any row refuses with `invalid_value`: its command line has one form, an option given
  /// twice or one it does not take among the lines outside it, and every such line is refused with
  /// that one cause.
  static final class OneFormArguments implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      return check(
          arguments,
          command,
          info,
          (words, spec) ->
              afterCommand(words, spec, Values.AT_THE_END)
                  .map(refusal -> refusal.because(UsageCause.INVALID_VALUE)));
    }
  }

  /// Checks the arguments of `ae component remove`, which takes one or more distinct ids.
  static final class RemoveArguments implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      return check(arguments, command, info, ArgumentOrder::removed);
    }
  }

  /// Checks the arguments of `ae component add`, which takes ids among its options in any place, by
  /// reading them from the left in the order [#afterAdd] gives.
  static final class AddArguments implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      return check(arguments, command, info, ArgumentOrder::afterAdd);
    }
  }

  /// Reads solve arguments left to right, leaving missing values to the final check.
  static final class SolveArguments implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      // No value of a solve starts with `-`, so a word that asks for help never is one.
      List<String> ordered = inOrder(arguments);
      if (!chosenJson(command) && ordered.stream().anyMatch(word -> isHelp(word, ordered))) {
        info.put(USAGE_HELP_REQUESTED, true);
        return true;
      }
      return check(arguments, command, info, ArgumentOrder::afterSolve);
    }
  }

  /// Finds the first malformed token before checking missing required arguments.
  private static Optional<Refusal> afterSolve(List<String> arguments, CommandSpec command) {
    var options = new OptionSequence(command, arguments, 0);
    Optional<Refusal> missingValue = Optional.empty();
    while (options.hasNext()) {
      Optional<Refusal> refusal = options.readSolveOption();
      // A missing value leaves the following option available to report a more immediate refusal.
      if (refusal.isPresent()) {
        if (refusal.orElseThrow().cause() != UsageCause.MISSING_OPTION) return refusal;
        missingValue = missingValue.or(() -> refusal);
      }
    }
    var line = new UsageText.Typed(command, arguments);
    return missingValue.or(
        () -> solveTogether(line, options.given, options.subject, options.element));
  }

  /// A bare operand is meaningful only with a selected assembly.
  private enum SolveSubject {
    LOCAL,
    QUALIFIED,
    UNSPECIFIED
  }

  /// A complete solve selects either one assembly's pending elements or one element and its solver.
  private static Optional<Refusal> solveTogether(
      UsageText.Typed line, Set<String> given, SolveSubject subject, String element) {
    Map<String, OptionSpec> options = taken(line.command());
    boolean scoped = given.contains(ASSEMBLY);
    String assembly = withValue(options, ASSEMBLY);
    List<String> wanted =
        Stream.of(COMPONENT, SOLVER)
            .filter(name -> !given.contains(name))
            .map(name -> withValue(options, name))
            .toList();
    if (subject == SolveSubject.LOCAL && !scoped) {
      List<String> all = Stream.concat(Stream.of(assembly), wanted.stream()).toList();
      var needed = needsAll(line, all);
      var text =
          UsageText.of(
              needed.heading(),
              needed.help().getFirst(),
              "Or name the element as " + code("<assembly>." + UsageText.shell(element)) + ".");
      return Optional.of(new Refusal(UsageCause.INVALID_VALUE, "", true, text));
    }
    if (given.contains(STALE)) {
      return scoped
          ? Optional.empty()
          : Optional.of(
              Refusal.missingAssembly("add " + assembly, needsAll(line, List.of(assembly))));
    }
    if (subject != SolveSubject.UNSPECIFIED) {
      return wanted.isEmpty()
          ? Optional.empty()
          : Optional.of(
              Refusal.missing("add " + UsageText.listed(wanted, "and"), needsAll(line, wanted)));
    }
    return Optional.of(noSubject(line, given, wanted));
  }

  /// The refusal of a solve that names neither an element nor `--stale`.
  private static Refusal noSubject(UsageText.Typed line, Set<String> given, List<String> wanted) {
    Map<String, OptionSpec> options = taken(line.command());
    boolean scoped = given.contains(ASSEMBLY);
    String stale = scoped ? STALE : withValue(options, ASSEMBLY) + " " + STALE;
    boolean either = !given.contains(COMPONENT) && !given.contains(SOLVER);
    String element = scoped ? "an element" : "an assembly-qualified element";
    String added = wanted.isEmpty() ? "" : " and add " + UsageText.listed(wanted, "and");
    var before = given.stream().filter(option -> !option.equals(ASSEMBLY)).findFirst();
    String position =
        before.map(option -> "put " + element + " before " + option).orElse("name " + element);
    String remedy = (either ? "add " + stale + ", or " : "") + position + added;

    String placeholder = scoped ? "<element>" : "<assembly>.<element>";
    List<String> items =
        Stream.concat(Stream.of(placeholder), wanted.stream()).map(UsageText::code).toList();
    var written = withElement(line.words().stream().map(UsageText::shell).toList(), placeholder);
    written.addAll(wanted);
    var lines = new ArrayList<String>();
    lines.add(UsageText.line(line.command(), written.stream()));
    if (either) {
      items = List.of(UsageText.listed(items, "and") + ", or " + code(stale));
      lines.add(line.with(List.of(stale)));
    }
    return Refusal.missing(remedy, UsageText.needs(line.command(), items, lines));
  }

  /// The words of a solve as they are written again with its element, which stands before the first
  /// option that is not the one selecting its assembly.
  private static List<String> withElement(List<String> words, String element) {
    int place = 0;
    while (place < words.size() && words.get(place).equals(ASSEMBLY)) {
      place = Math.min(place + 2, words.size());
    }
    var written = new ArrayList<>(words);
    written.add(place, element);
    return written;
  }

  /// The reading of the table of [ArgumentOrder] that checks the value of an option at the end.
  private static Reading atTheEnd() {
    return (words, spec) -> afterCommand(words, spec, Values.AT_THE_END);
  }

  /// A reading of the arguments after the words of a command that runs.
  @FunctionalInterface
  private interface Reading {
    /// The refusal of the first row that holds, or empty when the arguments are accepted.
    Optional<Refusal> cause(List<String> arguments, CommandSpec command);
  }

  // An option as a line gives it, with the label of its value.
  private static String withValue(OptionSpec option) {
    return option.arity().max() == 0
        ? option.longestName()
        : option.longestName() + " " + option.paramLabel();
  }

  // The named option of the command, as a line gives it.
  private static String withValue(Map<String, OptionSpec> options, String name) {
    return withValue(Objects.requireNonNull(options.get(name), name));
  }

  /// Checks the arguments as [#check(Stack, CommandSpec, Map)] does, with the rows of a reading.
  private static boolean check(
      Stack<String> arguments, CommandSpec command, Map<String, Object> info, Reading reading) {
    List<String> ordered = inOrder(arguments);
    if (!chosenJson(command) && asksForHelp(ordered, command)) {
      info.put(USAGE_HELP_REQUESTED, true);
      return true;
    }

    Optional<Refusal> refusal = reading.cause(ordered, command);
    refusal.ifPresent(refused -> {
      throw new UsageError(command, refused);
    });
    return false;
  }

  // Picocli keeps the next argument on the top of the stack.
  private static List<String> inOrder(Stack<String> arguments) {
    var ordered = new ArrayList<>(arguments);
    Collections.reverse(ordered);
    return ordered;
  }

  // Whether the root has read `--json`, which help, being text, never mixes with.
  private static boolean chosenJson(CommandSpec command) {
    return command.root().userObject() instanceof Ae ae && ae.rendering() == Rendering.JSON;
  }

  // Whether a word asks for help, where it is not the value of an option.
  private static boolean isHelp(String word) {
    return word.equals(Ae.HELP) || word.equals(Ae.HELP_LETTER);
  }

  // With `--json` anywhere on the line only `--help` asks for help, so `-h` is refused there.
  private static boolean isHelp(String word, List<String> line) {
    return isHelp(word) && (word.equals(Ae.HELP) || !line.contains(Ae.JSON));
  }

  /// The options a command takes. `--help` is an option of every command for picocli, so that its
  /// help lists it, and `--version` is one of `ae`, but the table reads them as options no command
  /// takes.
  private static Map<String, OptionSpec> taken(CommandSpec command) {
    var options = new LinkedHashMap<String, OptionSpec>();
    for (OptionSpec option : command.options()) {
      if (!option.usageHelp() && !option.versionHelp()) {
        options.put(option.longestName(), option);
      }
    }
    return options;
  }

  /// Whether the arguments after the words of a command that runs ask for help other than as the
  /// value of an option the command takes.
  private static boolean asksForHelp(List<String> arguments, CommandSpec command) {
    int next = 0;
    while (next < arguments.size()) {
      String argument = arguments.get(next);
      if (isHelp(argument, arguments)) {
        return true;
      }
      OptionSpec option = taken(command).get(argument);
      boolean takesValue = option != null && option.arity().max() > 0;
      next += takesValue ? 2 : 1;
    }
    return false;
  }

  /// The refusal of the words of a group after its flags: none (`missing_command`), an option it
  /// does not take or one given twice before the command word (`unknown_option`), or a word that
  /// names no command of the group (`unknown_command`).
  private static Optional<Refusal> commandWord(List<String> words, CommandSpec group) {
    if (words.isEmpty()) {
      return Optional.of(Refusal.of(UsageCause.MISSING_COMMAND, UsageText.needsCommand(group)));
    }
    String word = words.getFirst();
    if (word.startsWith("-") || !group.subcommands().containsKey(word)) {
      return Optional.of(notACommand(group, words));
    }
    return Optional.empty();
  }

  /// Why the first of these words, where a command word is due, names no command.
  private static Refusal notACommand(CommandSpec group, List<String> words) {
    String word = words.getFirst();
    return word.startsWith("-")
        ? Refusal.of(UsageCause.UNKNOWN_OPTION, UsageText.option(group, word, words))
        : Refusal.of(UsageCause.UNKNOWN_COMMAND, UsageText.noCommand(group, word));
  }

  /// An option the command does not read where it stands. A leading flag is an option it has, so
  /// such a word is given twice, or stands too late and the line is written with it in order.
  private static Optional<Refusal> unknown(
      CommandSpec command, String word, List<String> arguments) {
    UsageText.Text text;
    if (command.userObject() instanceof LeadingFlag leading
        && leading.typedFlag().filter(word::equals).isPresent()) {
      text =
          leading.flagLed()
              ? UsageText.twice(word)
              : idNotFirst(
                  new UsageText.Typed(command, arguments),
                  command.positionalParameters().getFirst());
    } else {
      text = UsageText.option(command, word, arguments);
    }
    return Optional.of(Refusal.of(UsageCause.UNKNOWN_OPTION, text));
  }

  private static Optional<Refusal> twice(String option) {
    return Optional.of(Refusal.of(UsageCause.UNEXPECTED_ARGUMENT, UsageText.twice(option)));
  }

  private static Optional<Refusal> notTaken(CommandSpec command, String word) {
    return Optional.of(
        Refusal.of(UsageCause.UNEXPECTED_ARGUMENT, UsageText.notTaken(command, word)));
  }

  private static Optional<Refusal> apart(CommandSpec command, String first, String second) {
    return Optional.of(
        Refusal.of(UsageCause.UNEXPECTED_ARGUMENT, UsageText.apart(command, first, second)));
  }

  private static Optional<Refusal> notAccepted(String value, String subject, Form<?> form) {
    return Optional.of(
        Refusal.of(UsageCause.INVALID_VALUE, UsageText.notAccepted(value, subject, form)));
  }

  // The refusal of an option that ends a line, or stands before another, with no value.
  private static Optional<Refusal> noValue(OptionSpec option) {
    return Optional.of(Refusal.missing(valueAfter(option), UsageText.needsValue(option)));
  }

  /// What a line leaves out, and the line with all of it added.
  private static UsageText.Text needsAll(UsageText.Typed line, List<String> wanted) {
    return UsageText.needs(
        line.command(), wanted.stream().map(UsageText::code).toList(), List.of(line.with(wanted)));
  }

  /// The cause for the arguments of a command that runs, by the table of [ArgumentOrder].
  private static Optional<Refusal> afterCommand(
      List<String> arguments, CommandSpec command, Values values) {
    return afterCommand(arguments, command, values, ArgumentOrder::missing);
  }

  /// The cause for the arguments of `ae fetch snapshot`, which takes the four options of one box or
  /// any number of `--region`, by the table of [ArgumentOrder].
  private static Optional<Refusal> afterFetchSnapshot(List<String> arguments, CommandSpec command) {
    return afterCommand(arguments, command, Values.AT_THE_END, ArgumentOrder::fetchTogether);
  }

  /// What a command line shows once every argument is read: whether the options that were given go
  /// together, in the order they stand on the line.
  @FunctionalInterface
  private interface Together {
    /// The refusal of the first row that holds, or empty when the options go together.
    Optional<Refusal> cause(UsageText.Typed line, Set<String> given);
  }

  /// The cause when the options of `ae fetch snapshot` that were read do not go together. A line
  /// with `--region` takes no option of a box, which is found before any region value is read. A
  /// line without `--region` takes no `--resume`, and has all four options of a box. What a line
  /// leaves out is named at once, so that one refusal is enough to put it right.
  private static Optional<Refusal> fetchTogether(UsageText.Typed line, Set<String> given) {
    CommandSpec command = line.command();
    if (given.contains(REGION)) {
      var box = given.stream().filter(BOX_OPTIONS::contains).findFirst();
      return box.isPresent()
          ? Optional.of(
              Refusal.of(
                  UsageCause.UNKNOWN_OPTION, UsageText.apart(command, REGION, box.orElseThrow())))
          : missing(line, given);
    }

    if (given.contains(RESUME)) {
      String heading = code(RESUME) + " goes only with " + code(REGION) + ".";
      var text = new UsageText.Text(heading, UsageText.usage(command));
      return Optional.of(Refusal.of(UsageCause.UNKNOWN_OPTION, text));
    }
    if (given.containsAll(BOX_OPTIONS)) return missing(line, given);
    return Optional.of(noBox(line, given));
  }

  /// The refusal of a fetch with neither a whole box nor a region.
  private static Refusal noBox(UsageText.Typed line, Set<String> given) {
    Map<String, OptionSpec> options = taken(line.command());
    List<String> wanted =
        BOX_OPTIONS.stream()
            .filter(name -> !given.contains(name))
            .map(name -> withValue(options, name))
            .toList();
    List<String> required = requiredLeftOut(options, given);
    List<String> boxed = Stream.concat(required.stream(), wanted.stream()).toList();
    if (wanted.size() < BOX_OPTIONS.size()) {
      return Refusal.missing("add " + UsageText.listed(boxed, "and"), needsAll(line, boxed));
    }
    // With no option of a box, a region may be what was meant.
    String region = withValue(options, REGION);
    String remedy =
        required.isEmpty()
            ? "add " + UsageText.listed(wanted, "and") + ", or " + region
            : "add "
                + String.join(", ", required)
                + " and either "
                + region
                + " or "
                + UsageText.listed(wanted, "and");
    var items = new ArrayList<>(required.stream().map(UsageText::code).toList());
    String box = UsageText.listed(wanted.stream().map(UsageText::code).toList(), "and");
    items.add(code(region) + ", or " + box);
    var regions = Stream.concat(required.stream(), Stream.of(region)).toList();
    return Refusal.missing(
        remedy,
        UsageText.needs(line.command(), items, List.of(line.with(regions), line.with(boxed))));
  }

  /// Reads the arguments of a command that runs by the table of [ArgumentOrder], and when all are
  /// read asks `together` whether the options that were given go together.
  private static Optional<Refusal> afterCommand(
      List<String> arguments, CommandSpec command, Values values, Together together) {
    List<PositionalParamSpec> ids = command.positionalParameters();
    if (ids.isEmpty() && taken(command).isEmpty()) {
      return withoutArguments(arguments, command);
    }

    var line = new UsageText.Typed(command, arguments);
    if (!ids.isEmpty()) {
      Optional<Refusal> id = id(line, ids.getFirst());
      if (id.isPresent()) {
        return id;
      }
    }

    var remaining = new OptionSequence(command, arguments, ids.isEmpty() ? 0 : 1);
    while (remaining.hasNext()) {
      Optional<Refusal> refusal = remaining.readOption(values);
      if (refusal.isPresent()) return refusal.map(remaining.leftOut::inWords);
    }
    return together.cause(line, remaining.given).map(remaining.leftOut::inWords);
  }

  /// Commands without operands differ only in how they classify an unexpected dash word.
  private static Optional<Refusal> withoutArguments(List<String> arguments, CommandSpec command) {
    if (arguments.isEmpty()) return Optional.empty();
    String first = arguments.getFirst();
    if (!first.startsWith("-")) return notTaken(command, first);
    UsageCause cause =
        command.userObject() instanceof DashWordIsAnOption
            ? UsageCause.UNKNOWN_OPTION
            : UsageCause.UNEXPECTED_ARGUMENT;
    return Optional.of(Refusal.of(cause, UsageText.option(command, first, arguments)));
  }

  /// Finds the first option of a line that took another option as its value. In `--assembly
  /// --snapshot 0a1b2c3d` the table refuses the hash, as a word no option takes, but the value left
  /// out before it is what went wrong, so a person is told that. The cause stays that of the table.
  /// In `--file --replace` the table refuses nothing, and would read a file named `--replace`.
  static final class ValueLeftOut {
    private final Map<String, OptionSpec> options;
    private @Nullable OptionSpec found;

    private ValueLeftOut(Map<String, OptionSpec> options) {
      this.options = options;
    }

    /// Reads a whole line that the table accepts, in which the word after an option that takes a
    /// value is always that value.
    static ValueLeftOut of(UsageText.Typed line) {
      var leftOut = new ValueLeftOut(taken(line.command()));
      Iterator<String> words = line.words().iterator();
      while (words.hasNext()) {
        OptionSpec option = leftOut.options.get(words.next());
        if (option != null && option.arity().max() > 0 && words.hasNext()) {
          leftOut.read(option, words.next());
        }
      }
      return leftOut;
    }

    /// Notes what an option took. An option may be joined to its own value, as in `--name=value`.
    private void read(OptionSpec option, String value) {
      int joined = value.indexOf('=');
      String name = joined < 0 ? value : value.substring(0, joined);
      if (found == null && options.containsKey(name)) found = option;
    }

    /// The refusal as a person should read it, given everything read so far.
    Refusal inWords(Refusal refusal) {
      return found == null ? refusal : refusal.saying(UsageText.needsValue(found));
    }

    /// The refusal of a line with no other mistake. It comes after the forms of the values and the
    /// command's own check, so that the cause a program reads stays that of the other mistake.
    Optional<Refusal> alone() {
      return found == null ? Optional.empty() : noValue(found);
    }
  }

  /// Tracks consumed words and options in line order. Each grammar decides whether the word after
  /// an option belongs to it, and when to check its form.
  private static final class OptionSequence {
    private final CommandSpec command;
    private final List<String> arguments;
    private final Map<String, OptionSpec> options;
    private final Set<String> given = new LinkedHashSet<>();
    private SolveSubject subject = SolveSubject.UNSPECIFIED;
    // The element of a solve as it was typed, once it is read.
    private String element = "";
    private final ValueLeftOut leftOut;
    private int next;

    /// Starts after the positional operand when the command's grammar has already checked it.
    private OptionSequence(CommandSpec command, List<String> arguments, int next) {
      this.command = command;
      this.arguments = arguments;
      this.options = taken(command);
      this.leftOut = new ValueLeftOut(options);
      this.next = next;
    }

    private boolean hasNext() {
      return next < arguments.size();
    }

    /// A value belongs to its option regardless of whether it starts with a dash.
    private Optional<Refusal> readOption(Values values) {
      String name = arguments.get(next++);
      if (!name.startsWith("-")) return notTaken(command, name);
      OptionSpec option = options.get(name);
      if (option == null) return unknown(command, name, arguments);
      if (!given.add(name) && !option.isMultiValue()) return twice(name);
      if (option.arity().max() == 0) return Optional.empty();
      if (!hasNext()) return noValue(option);
      String value = arguments.get(next++);
      leftOut.read(option, value);
      return values == Values.AS_READ && !inForm(option, value)
          ? notAccepted(value, name, form(option))
          : Optional.empty();
    }

    /// Mode conflicts and repeats take precedence over the value, even when it is missing.
    private Optional<Refusal> readSolveOption() {
      String name = arguments.get(next++);
      if (!name.startsWith("-")) return readSolveElement(name);
      OptionSpec option = options.get(name);
      if (option == null) return unknown(command, name, arguments);
      if (!given.add(name)) return twice(name);
      if (mixesSolveModes()) return apart(command, STALE, besideStale());
      if (option.arity().max() == 0) return Optional.empty();
      if (!hasNext() || arguments.get(next).startsWith("-")) return noValue(option);
      String value = arguments.get(next++);
      return inForm(option, value) ? Optional.empty() : notAccepted(value, name, form(option));
    }

    /// The positional name can follow the option selecting its assembly.
    private Optional<Refusal> readSolveElement(String name) {
      if (subject != SolveSubject.UNSPECIFIED) return notTaken(command, name);
      var earlier = given.stream().filter(option -> !option.equals(ASSEMBLY)).findFirst();
      if (earlier.isPresent()) {
        return given.contains(STALE)
            ? apart(command, STALE, UsageText.typed(name))
            : Optional.of(
                Refusal.of(
                    UsageCause.UNEXPECTED_ARGUMENT, elementLate(name, earlier.orElseThrow())));
      }
      var form = new Form.Element();
      if (form.read(name).isEmpty()) return notAccepted(name, "<element>", form);
      subject = name.contains(".") ? SolveSubject.QUALIFIED : SolveSubject.LOCAL;
      element = name;
      return Optional.empty();
    }

    /// The element just read stands after an option it has to stand before. The line to write also
    /// has what the solve still lacks.
    private UsageText.Text elementLate(String name, String option) {
      var others = new ArrayList<>(arguments);
      others.remove(next - 1);
      Rest rest = rest(command, others, options);
      var written = withElement(rest.written(), UsageText.shell(name));
      rest.bare().map(UsageText::shell).ifPresent(written::add);
      Stream.of(ASSEMBLY, COMPONENT, SOLVER)
          .filter(wanted -> !rest.given().contains(wanted))
          .filter(wanted -> !wanted.equals(ASSEMBLY) || !name.contains("."))
          .map(wanted -> withValue(options, wanted))
          .forEach(written::add);
      return UsageText.of(
          code(command.qualifiedName())
              + " takes "
              + code(UsageText.typed(name))
              + " only before "
              + code(option)
              + ".",
          "Write " + code(UsageText.line(command, written.stream())) + ".");
    }

    /// A line that solves all pending elements names none of the three that pick one solve.
    private boolean mixesSolveModes() {
      return given.contains(STALE)
          && (subject != SolveSubject.UNSPECIFIED
              || given.contains(COMPONENT)
              || given.contains(SOLVER));
    }

    // Which of the three that pick one solve stands with `--stale`.
    private String besideStale() {
      if (subject != SolveSubject.UNSPECIFIED) return UsageText.typed(element);
      return given.contains(COMPONENT) ? COMPONENT : SOLVER;
    }
  }

  /// The cause for the arguments of `ae component add`. The id is any word that does not start with
  /// `-` and is not the value of an option, so it may stand among the options. The arguments are
  /// read from the left and the first that breaks a rule decides the cause: an option given twice
  /// that is taken once, an option with no value after it, an option the command does not take, a
  /// repeated id, an id or a version outside its form. Only when every argument is read are the
  /// options that go together judged.
  private static Optional<Refusal> afterAdd(List<String> arguments, CommandSpec command) {
    Map<String, OptionSpec> options = taken(command);
    var leftOut = new ValueLeftOut(options);
    return readAdd(arguments, command, options, leftOut).map(leftOut::inWords);
  }

  /// Reads the line in the order [#afterAdd] gives, and notes what each option took.
  private static Optional<Refusal> readAdd(
      List<String> arguments,
      CommandSpec command,
      Map<String, OptionSpec> options,
      ValueLeftOut leftOut) {
    // The options given, and the id once it is given.
    var given = new LinkedHashSet<String>();
    var ids = new LinkedHashSet<String>();

    int next = 0;
    while (next < arguments.size()) {
      String word = arguments.get(next);
      OptionSpec option = options.get(word);
      if (option == null && word.startsWith("-")) {
        return unknown(command, word, arguments);
      }
      if (option == null) {
        if (!ids.add(word)) {
          return twice(UsageText.typed(word));
        }
        given.add(ID);
        var form = new Form.ComponentId();
        if (form.read(word).isEmpty()) {
          return notAccepted(word, ID, form);
        }
        next += 1;
        continue;
      }

      if (!given.add(word) && !option.isMultiValue()) {
        return twice(word);
      }
      if (word.equals(REPLACE)) {
        next += 1;
        continue;
      }
      if (next + 1 == arguments.size()) {
        return noValue(option);
      }
      // The argument after an option that takes a value is that value whatever it starts with.
      leftOut.read(option, arguments.get(next + 1));
      var version = new Form.ComponentVersion();
      if (word.equals(VERSION) && version.read(arguments.get(next + 1)).isEmpty()) {
        return notAccepted(arguments.get(next + 1), VERSION, version);
      }
      next += 2;
    }

    if (ids.size() > 1 && given.contains(VERSION)) {
      return Optional.of(
          Refusal.of(UsageCause.UNEXPECTED_ARGUMENT, UsageText.versionOfSeveral(command)));
    }
    var line = new UsageText.Typed(command, arguments);
    return addTogether(line, given, ids.stream().findFirst().orElse(""));
  }

  /// The cause for the arguments of `ae component remove`, which are read from the left: an option,
  /// since it takes none, a repeated id, an id outside its form, and at the end no id at all.
  private static Optional<Refusal> removed(List<String> arguments, CommandSpec command) {
    var ids = new LinkedHashSet<String>();
    var form = new Form.ComponentId();
    for (String word : arguments) {
      if (word.startsWith("-")) return unknown(command, word, arguments);
      if (!ids.add(word)) return twice(UsageText.typed(word));
      if (form.read(word).isEmpty()) return notAccepted(word, ID, form);
    }
    return ids.isEmpty()
        ? Optional.of(
            Refusal.missing(
                "add a component id",
                needsAll(new UsageText.Typed(command, arguments), List.of(ID))))
        : Optional.empty();
  }

  /// The cause when the options of `ae component add` that were read do not go together: files with
  /// an id, a distribution file or a version, or neither files nor an id, or an id with no
  /// distribution file.
  private static Optional<Refusal> addTogether(UsageText.Typed line, Set<String> given, String id) {
    Map<String, OptionSpec> options = taken(line.command());
    boolean named = given.contains(ID);
    boolean files = given.contains(FILE);
    String distribution = withValue(options, DISTRIBUTION);
    if (files && (named || given.contains(DISTRIBUTION) || given.contains(VERSION))) {
      // `--replace` goes with files, so it is never what stands against them.
      String other =
          given.stream()
              .filter(name -> !name.equals(FILE) && !name.equals(REPLACE))
              .findFirst()
              .orElseThrow();
      return apart(line.command(), other.equals(ID) ? UsageText.typed(id) : other, FILE);
    }
    if (!named && !files) {
      // A distribution file and a version go with an id, and a line with files takes neither.
      boolean byId = given.contains(DISTRIBUTION) || given.contains(VERSION);
      String remedy =
          byId ? "add a component id" : "add a component id or " + withValue(options, FILE);
      return Optional.of(Refusal.missing(remedy, noComponent(line, given)));
    }
    if (named && !given.contains(DISTRIBUTION)) {
      return Optional.of(
          Refusal.missing("add " + distribution, needsAll(line, List.of(distribution))));
    }
    return Optional.empty();
  }

  /// What `ae component add` needs when it names neither an id nor a file.
  private static UsageText.Text noComponent(UsageText.Typed line, Set<String> given) {
    Map<String, OptionSpec> options = taken(line.command());
    String distribution = withValue(options, DISTRIBUTION);
    var wanted = new ArrayList<String>();
    if (!given.contains(DISTRIBUTION)) wanted.add(distribution);
    var written = new ArrayList<String>();
    written.add(ID);
    line.words().forEach(word -> written.add(UsageText.shell(word)));
    written.addAll(wanted);
    String byId = UsageText.line(line.command(), written.stream());
    var items = new ArrayList<String>();
    items.add(code(ID));
    wanted.forEach(option -> items.add(code(option)));
    if (given.contains(DISTRIBUTION) || given.contains(VERSION)) {
      return UsageText.needs(line.command(), items, List.of(byId));
    }
    String file = withValue(options, FILE);
    return UsageText.needs(
        line.command(),
        List.of(UsageText.listed(items, "and") + ", or " + code(file)),
        List.of(byId, line.with(List.of(file))));
  }

  /// Whether a value is of the form its option's converter reads. An option with no converter of
  /// [Form] takes any value.
  private static boolean inForm(OptionSpec option, String value) {
    return !(option.converters().length == 1 && option.converters()[0] instanceof Form<?> form)
        || form.read(value).isPresent();
  }

  // The form of an option that has refused a value.
  private static Form<?> form(OptionSpec option) {
    return (Form<?>) option.converters()[0];
  }

  /// The cause for the id that comes first after the command word, if any.
  private static Optional<Refusal> id(UsageText.Typed line, PositionalParamSpec id) {
    CommandSpec command = line.command();
    if (line.words().isEmpty()) {
      return Optional.of(Refusal.missing("add " + id.paramLabel(), idNotFirst(line, id)));
    }
    String first = line.words().getFirst();
    if (first.startsWith("-")) {
      return taken(command).containsKey(first)
          ? Optional.of(
              Refusal.missing("put " + id.paramLabel() + " before " + first, idNotFirst(line, id)))
          : unknown(command, first, line.words());
    }
    if (!(id.converters().length == 1 && id.converters()[0] instanceof Form<?> form)) {
      throw new EngineFault(
          "id-has-a-form", "the id of `" + command.qualifiedName() + "` names no single form");
    }
    return form.read(first).isEmpty()
        ? notAccepted(first, id.paramLabel(), form)
        : Optional.empty();
  }

  /// What a line needs when no id stands first: the id may stand later, after options, and then
  /// only has to move. A leading flag that stands later has to move too, and is said first.
  private static UsageText.Text idNotFirst(UsageText.Typed line, PositionalParamSpec id) {
    CommandSpec command = line.command();
    Map<String, OptionSpec> options = taken(command);
    Rest rest = rest(command, line.words(), options);
    List<String> lacking = lacking(command, options, rest.given());
    var written = new ArrayList<String>();
    written.add(rest.bare().map(UsageText::shell).orElse(id.paramLabel()));
    written.addAll(rest.written());
    written.addAll(lacking);
    String whole = UsageText.line(command, written.stream());
    if (command.userObject() instanceof LeadingFlag leading
        && leading.typedFlag().isPresent()
        && !leading.flagLed()) {
      return UsageText.flagLate(command, leading.typedFlag().orElseThrow(), whole);
    }
    if (rest.bare().isPresent()) {
      return UsageText.of(
          code(command.qualifiedName())
              + " needs "
              + code(id.paramLabel())
              + " before "
              + code(line.words().getFirst())
              + ".",
          "Write " + code(whole) + ".");
    }
    List<String> items =
        Stream.concat(Stream.of(id.paramLabel()), lacking.stream()).map(UsageText::code).toList();
    return UsageText.needs(command, items, List.of(whole));
  }

  /// The words of a line apart from its id or element.
  ///
  /// @param given the options the command takes that the words have
  /// @param bare the first word that is neither an option nor the value of one
  /// @param written every other word as it is written again, and last the label of a value the last
  ///   option still needs
  private record Rest(Set<String> given, Optional<String> bare, List<String> written) {}

  /// Reads the words by the options the command takes, without refusing any of them.
  private static Rest rest(
      CommandSpec command, List<String> words, Map<String, OptionSpec> options) {
    var given = new LinkedHashSet<String>();
    var written = new ArrayList<String>();
    Optional<String> bare = Optional.empty();
    int next = 0;
    while (next < words.size()) {
      String word = words.get(next++);
      OptionSpec option = options.get(word);
      if (option == null && !word.startsWith("-") && bare.isEmpty()) {
        bare = Optional.of(word);
        continue;
      }
      written.add(UsageText.shell(word));
      if (option == null) continue;
      given.add(word);
      if (option.arity().max() > 0) {
        boolean hasValue = next < words.size() && UsageText.canBeValue(command, words.get(next));
        written.add(hasValue ? UsageText.shell(words.get(next++)) : option.paramLabel());
      }
    }
    return new Rest(given, bare, written);
  }

  /// The options a line still has to give, as a line gives them: the required ones, and the others
  /// of a set of which it has one.
  private static List<String> lacking(
      CommandSpec command, Map<String, OptionSpec> options, Set<String> given) {
    var lacking = new ArrayList<>(requiredLeftOut(options, given));
    if (command.userObject() instanceof OptionsTogether set
        && set.together().stream().anyMatch(given::contains)) {
      set.together().stream()
          .filter(name -> !given.contains(name))
          .map(name -> withValue(options, name))
          .forEach(lacking::add);
    }
    return lacking;
  }

  /// `missing_option` when required options were not given, naming all of them.
  private static Optional<Refusal> missing(UsageText.Typed line, Set<String> given) {
    Map<String, OptionSpec> options = taken(line.command());
    List<String> wanted = requiredLeftOut(options, given);
    if (wanted.isEmpty()) return Optional.empty();
    boolean assembly =
        options.containsKey(ASSEMBLY)
            && options.get(ASSEMBLY).required()
            && !given.contains(ASSEMBLY);
    // A world change also needs a mode, which no option alone requires.
    UsageText.Text text =
        (line.command().userObject() instanceof WorldConversionCommand.Convert
                    || line.command().userObject() instanceof WorldAssemblyCommand)
                && !WorldConversionCommand.Choice.isGiven(given)
            ? WorldConversionCommand.Choice.needed(line, wanted)
            : needsAll(line, wanted);
    String remedy = "add " + UsageText.listed(wanted, "and");
    return Optional.of(new Refusal(UsageCause.MISSING_OPTION, remedy, assembly, text));
  }

  /// The required options that were not given, as a line gives them.
  private static List<String> requiredLeftOut(Map<String, OptionSpec> options, Set<String> given) {
    return options.values().stream()
        .filter(option -> option.required() && !given.contains(option.longestName()))
        .map(ArgumentOrder::withValue)
        .toList();
  }

  // What a line lacks when its last option that takes a value has none.
  private static String valueAfter(OptionSpec option) {
    return "add " + option.paramLabel() + " after " + option.longestName();
  }
}
