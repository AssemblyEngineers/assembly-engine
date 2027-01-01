package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.Collections;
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
/// A line without `--json` asks for help when `--help` is where a command word is due, or is an
/// argument after the words of a command that runs and not the value of one of its options, and
/// then no row below is read. With `--json`, `--help` is an option no command takes. One table
/// serves every command that runs:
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
/// An option is due after the id, after a flag and after an option's value. The argument after an
/// option that takes a value is that value whatever it starts with. `ae fmt` takes any number of
/// files among its options, so to it a word that does not start with `-` is a file.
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

  /// Checks the arguments of `ae` or of a command that groups others: the group's own flags, each
  /// once, then the word of a command it groups, or `--help` in its place, or `--version` in the
  /// place of the first word after `ae`.
  static final class CommandWord implements IParameterPreprocessor {
    @Override
    public boolean preprocess(
        Stack<String> arguments, CommandSpec command, ArgSpec argument, Map<String, Object> info) {
      List<String> ordered = inOrder(arguments);
      var flags = new LinkedHashSet<String>();
      int next = 0;
      while (next < ordered.size()
          && taken(command).containsKey(ordered.get(next))
          && flags.add(ordered.get(next))) {
        next += 1;
      }

      // The root reads `--json` before any command under it is read, so only the root itself
      // finds it among its own flags.
      boolean json = flags.contains(Ae.JSON) || chosenJson(command);
      if (flags.contains(Ae.SHORT)
          && (json
              || next >= ordered.size()
              || !List.of("fmt", "fix", "plan", "solve").contains(ordered.get(next)))) {
        throw new UsageError(command, UsageCause.UNKNOWN_OPTION, "");
      }
      if (!json && next < ordered.size() && ordered.get(next).equals(Ae.HELP)) {
        info.put(USAGE_HELP_REQUESTED, true);
        return true;
      }
      if (!json && next < ordered.size() && asksForVersion(ordered.get(next), command)) {
        info.put(VERSION_REQUESTED, true);
        return true;
      }

      Optional<UsageCause> refusal = commandWord(ordered.subList(next, ordered.size()), command);
      refusal.ifPresent(cause -> {
        throw new UsageError(command, cause, "");
      });
      return false;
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
      // World inspection requires JSON. Let picocli bind the root selection as its sole flag.
      OptionSpec json = command.findOption(Ae.JSON);
      if (arguments.isEmpty() && json != null && json.required() && chosenJson(command)) {
        arguments.push(Ae.JSON);
      }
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
  private static Optional<Rejection> afterFmt(List<String> arguments, CommandSpec command) {
    Map<String, OptionSpec> options = taken(command);
    var given = new LinkedHashSet<String>();
    for (String word : arguments) {
      if (!word.startsWith("-")) {
        continue;
      }
      if (!options.containsKey(word)) {
        return Rejection.of(UsageCause.UNKNOWN_OPTION);
      }
      if (!given.add(word)) {
        return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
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
                  .map(_ -> new Rejection(UsageCause.INVALID_VALUE, "")));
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
      if (!chosenJson(command) && inOrder(arguments).contains(Ae.HELP)) {
        info.put(USAGE_HELP_REQUESTED, true);
        return true;
      }
      return check(arguments, command, info, ArgumentOrder::afterSolve);
    }
  }

  /// Finds the first malformed token before checking missing required arguments.
  private static Optional<Rejection> afterSolve(List<String> arguments, CommandSpec command) {
    var options = new OptionSequence(arguments, taken(command), 0);
    Optional<Rejection> missingValue = Optional.empty();
    while (options.hasNext()) {
      Optional<Rejection> refusal = options.readSolveOption();
      // A missing value leaves the following option available to report a more immediate refusal.
      if (refusal.isPresent()) {
        if (refusal.orElseThrow().cause() != UsageCause.MISSING_OPTION) return refusal;
        missingValue = missingValue.or(() -> refusal);
      }
    }
    return missingValue.or(() -> solveTogether(command, options.given, options.subject));
  }

  /// A bare operand is meaningful only with a selected assembly.
  private enum SolveSubject {
    LOCAL,
    QUALIFIED,
    UNSPECIFIED
  }

  /// A complete solve selects either one assembly's pending elements or one element and its solver.
  private static Optional<Rejection> solveTogether(
      CommandSpec command, Set<String> given, SolveSubject subject) {
    Map<String, OptionSpec> options = taken(command);
    boolean scoped = given.contains(ASSEMBLY);
    if (subject == SolveSubject.LOCAL && !scoped) {
      return Optional.of(new Rejection(UsageCause.INVALID_VALUE, "", true));
    }
    if (given.contains(STALE)) {
      return scoped
          ? Optional.empty()
          : Rejection.missingAssembly("add " + withValue(options, ASSEMBLY));
    }
    List<String> wanted =
        Stream.of(COMPONENT, SOLVER)
            .filter(name -> !given.contains(name))
            .map(name -> withValue(options, name))
            .toList();
    if (subject != SolveSubject.UNSPECIFIED) {
      return wanted.isEmpty() ? Optional.empty() : Rejection.missing("add " + listed(wanted));
    }
    String stale = scoped ? STALE : withValue(options, ASSEMBLY) + " " + STALE;
    String choice =
        given.contains(COMPONENT) || given.contains(SOLVER) ? "" : "add " + stale + ", or ";
    String element = scoped ? "an element" : "an assembly-qualified element";
    String added = wanted.isEmpty() ? "" : " and add " + listed(wanted);
    var before = given.stream().filter(option -> !option.equals(ASSEMBLY)).findFirst();
    String position =
        before.map(option -> "put " + element + " before " + option).orElse("name " + element);
    return Rejection.missing(choice + position + added);
  }

  /// The reading of the table of [ArgumentOrder] that checks the value of an option at the end.
  private static Reading atTheEnd() {
    return (words, spec) -> afterCommand(words, spec, Values.AT_THE_END);
  }

  /// A reading of the arguments after the words of a command that runs.
  @FunctionalInterface
  private interface Reading {
    /// The refusal of the first row that holds, or empty when the arguments are accepted.
    Optional<Rejection> cause(List<String> arguments, CommandSpec command);
  }

  /// Why a line is refused: the cause of its finding, and for a line that leaves something out,
  /// what to add.
  record Rejection(UsageCause cause, String remedy, boolean missingAssembly) {
    private Rejection(UsageCause cause, String remedy) {
      this(cause, remedy, false);
    }

    private static Optional<Rejection> of(UsageCause cause) {
      return Optional.of(new Rejection(cause, ""));
    }

    private static Optional<Rejection> missing(String remedy) {
      return Optional.of(new Rejection(UsageCause.MISSING_OPTION, remedy));
    }

    private static Optional<Rejection> missingAssembly(String remedy) {
      return Optional.of(new Rejection(UsageCause.MISSING_OPTION, remedy, true));
    }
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

  /// The items of a sentence, the last one after "and".
  private static String listed(List<String> items) {
    int last = items.size() - 1;
    return last < 1
        ? String.join("", items)
        : String.join(", ", items.subList(0, last)) + " and " + items.get(last);
  }

  /// Checks the arguments as [#check(Stack, CommandSpec, Map)] does, with the rows of a reading.
  private static boolean check(
      Stack<String> arguments, CommandSpec command, Map<String, Object> info, Reading reading) {
    List<String> ordered = inOrder(arguments);
    if (!chosenJson(command) && asksForHelp(ordered, command)) {
      info.put(USAGE_HELP_REQUESTED, true);
      return true;
    }

    Optional<Rejection> refusal = reading.cause(ordered, command);
    refusal.ifPresent(rejection -> {
      throw new UsageError(command, rejection);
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

  /// Whether the arguments after the words of a command that runs hold `--help` other than as the
  /// value of an option the command takes.
  private static boolean asksForHelp(List<String> arguments, CommandSpec command) {
    int next = 0;
    while (next < arguments.size()) {
      String argument = arguments.get(next);
      if (argument.equals(Ae.HELP)) {
        return true;
      }
      OptionSpec option = taken(command).get(argument);
      boolean takesValue = option != null && option.arity().max() > 0;
      next += takesValue ? 2 : 1;
    }
    return false;
  }

  /// The cause for the arguments of a group after its flags: none (`missing_command`), an option it
  /// does not take or one given twice before the command word (`unknown_option`), or a word that
  /// names no command of the group (`unknown_command`).
  private static Optional<UsageCause> commandWord(List<String> arguments, CommandSpec group) {
    if (arguments.isEmpty()) {
      return Optional.of(UsageCause.MISSING_COMMAND);
    }
    String word = arguments.getFirst();
    if (word.startsWith("-")) {
      return Optional.of(UsageCause.UNKNOWN_OPTION);
    }
    if (!group.subcommands().containsKey(word)) {
      return Optional.of(UsageCause.UNKNOWN_COMMAND);
    }
    return Optional.empty();
  }

  /// The cause for the arguments of a command that runs, by the table of [ArgumentOrder].
  private static Optional<Rejection> afterCommand(
      List<String> arguments, CommandSpec command, Values values) {
    return afterCommand(arguments, command, values, ArgumentOrder::missing);
  }

  /// The cause for the arguments of `ae fetch snapshot`, which takes the four options of one box or
  /// any number of `--region`, by the table of [ArgumentOrder].
  private static Optional<Rejection> afterFetchSnapshot(
      List<String> arguments, CommandSpec command) {
    return afterCommand(arguments, command, Values.AT_THE_END, ArgumentOrder::fetchTogether);
  }

  /// What a command line shows once every argument is read: whether the options that were given go
  /// together, in the order they stand on the line.
  @FunctionalInterface
  private interface Together {
    /// The refusal of the first row that holds, or empty when the options go together.
    Optional<Rejection> cause(Map<String, OptionSpec> options, Set<String> given);
  }

  /// The cause when the options of `ae fetch snapshot` that were read do not go together. A line
  /// with `--region` takes no option of a box, which is found before any region value is read. A
  /// line without `--region` takes no `--resume`, and has all four options of a box. What a line
  /// leaves out is named at once, so that one refusal is enough to put it right.
  private static Optional<Rejection> fetchTogether(
      Map<String, OptionSpec> options, Set<String> given) {
    if (given.contains(REGION)) {
      return given.stream().anyMatch(BOX_OPTIONS::contains)
          ? Rejection.of(UsageCause.UNKNOWN_OPTION)
          : missing(options, given);
    }

    if (given.contains(RESUME)) {
      return Rejection.of(UsageCause.UNKNOWN_OPTION);
    }
    if (given.containsAll(BOX_OPTIONS)) return missing(options, given);
    List<String> wanted =
        BOX_OPTIONS.stream()
            .filter(name -> !given.contains(name))
            .map(name -> withValue(options, name))
            .toList();
    List<String> required = requiredLeftOut(options, given);
    if (wanted.size() < BOX_OPTIONS.size()) {
      return Rejection.missing(
          "add " + listed(Stream.concat(required.stream(), wanted.stream()).toList()));
    }
    // With no option of a box, a region may be what was meant.
    String region = withValue(options, REGION);
    return Rejection.missing(
        required.isEmpty()
            ? "add " + listed(wanted) + ", or " + region
            : "add "
                + String.join(", ", required)
                + " and either "
                + region
                + " or "
                + listed(wanted));
  }

  /// Reads the arguments of a command that runs by the table of [ArgumentOrder], and when all are
  /// read asks `together` whether the options that were given go together.
  private static Optional<Rejection> afterCommand(
      List<String> arguments, CommandSpec command, Values values, Together together) {
    Map<String, OptionSpec> options = taken(command);
    List<PositionalParamSpec> ids = command.positionalParameters();
    if (ids.isEmpty() && options.isEmpty()) {
      return withoutArguments(arguments, command);
    }

    if (!ids.isEmpty()) {
      Optional<Rejection> id = id(arguments, command, ids.getFirst());
      if (id.isPresent()) {
        return id;
      }
    }

    var remaining = new OptionSequence(arguments, options, ids.isEmpty() ? 0 : 1);
    while (remaining.hasNext()) {
      Optional<Rejection> refusal = remaining.readOption(values);
      if (refusal.isPresent()) return refusal;
    }
    return together.cause(options, remaining.given);
  }

  /// Commands without operands differ only in how they classify an unexpected dash word.
  private static Optional<Rejection> withoutArguments(List<String> arguments, CommandSpec command) {
    if (arguments.isEmpty()) return Optional.empty();
    return Rejection.of(
        command.userObject() instanceof DashWordIsAnOption && arguments.getFirst().startsWith("-")
            ? UsageCause.UNKNOWN_OPTION
            : UsageCause.UNEXPECTED_ARGUMENT);
  }

  /// Tracks consumed words and options in line order. Each grammar decides whether the word after
  /// an option belongs to it, and when to check its form.
  private static final class OptionSequence {
    private final List<String> arguments;
    private final Map<String, OptionSpec> options;
    private final Set<String> given = new LinkedHashSet<>();
    private SolveSubject subject = SolveSubject.UNSPECIFIED;
    private int next;

    /// Starts after the positional operand when the command's grammar has already checked it.
    private OptionSequence(List<String> arguments, Map<String, OptionSpec> options, int next) {
      this.arguments = arguments;
      this.options = options;
      this.next = next;
    }

    private boolean hasNext() {
      return next < arguments.size();
    }

    /// A value belongs to its option regardless of whether it starts with a dash.
    private Optional<Rejection> readOption(Values values) {
      String name = arguments.get(next++);
      if (!name.startsWith("-")) return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
      OptionSpec option = options.get(name);
      if (option == null) return Rejection.of(UsageCause.UNKNOWN_OPTION);
      if (!given.add(name) && !option.isMultiValue()) {
        return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
      }
      if (option.arity().max() == 0) return Optional.empty();
      if (!hasNext()) return Rejection.missing(valueAfter(option));
      String value = arguments.get(next++);
      return values == Values.AS_READ && !inForm(option, value)
          ? Rejection.of(UsageCause.INVALID_VALUE)
          : Optional.empty();
    }

    /// Mode conflicts and repeats take precedence over the value, even when it is missing.
    private Optional<Rejection> readSolveOption() {
      String name = arguments.get(next++);
      if (!name.startsWith("-")) return readSolveElement(name);
      OptionSpec option = options.get(name);
      if (option == null) return Rejection.of(UsageCause.UNKNOWN_OPTION);
      if (!given.add(name) || mixesSolveModes()) {
        return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
      }
      if (option.arity().max() == 0) return Optional.empty();
      if (!hasNext() || arguments.get(next).startsWith("-")) {
        return Rejection.missing(valueAfter(option));
      }
      return inForm(option, arguments.get(next++))
          ? Optional.empty()
          : Rejection.of(UsageCause.INVALID_VALUE);
    }

    /// The positional name can follow the option selecting its assembly.
    private Optional<Rejection> readSolveElement(String name) {
      if (subject != SolveSubject.UNSPECIFIED
          || given.stream().anyMatch(option -> !option.equals(ASSEMBLY)))
        return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
      if (new Form.Element().read(name).isEmpty()) return Rejection.of(UsageCause.INVALID_VALUE);
      subject = name.contains(".") ? SolveSubject.QUALIFIED : SolveSubject.LOCAL;
      return Optional.empty();
    }

    /// A line that solves all pending elements names none of the three that pick one solve.
    private boolean mixesSolveModes() {
      return given.contains(STALE)
          && (subject != SolveSubject.UNSPECIFIED
              || given.contains(COMPONENT)
              || given.contains(SOLVER));
    }
  }

  /// The cause for the arguments of `ae component add`. The id is any word that does not start with
  /// `-` and is not the value of an option, so it may stand among the options. The arguments are
  /// read from the left and the first that breaks a rule decides the cause: an option given twice
  /// that is taken once, an option with no value after it, an option the command does not take, a
  /// repeated id, an id or a version outside its form. Only when every argument is read are the
  /// options that go together judged.
  private static Optional<Rejection> afterAdd(List<String> arguments, CommandSpec command) {
    Map<String, OptionSpec> options = taken(command);
    // The options given, and the id once it is given.
    var given = new LinkedHashSet<String>();
    var ids = new LinkedHashSet<String>();

    int next = 0;
    while (next < arguments.size()) {
      String word = arguments.get(next);
      OptionSpec option = options.get(word);
      if (option == null && word.startsWith("-")) {
        return Rejection.of(UsageCause.UNKNOWN_OPTION);
      }
      if (option == null) {
        if (!ids.add(word)) {
          return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
        }
        given.add(ID);
        if (new Form.ComponentId().read(word).isEmpty()) {
          return Rejection.of(UsageCause.INVALID_VALUE);
        }
        next += 1;
        continue;
      }

      if (!given.add(word) && !option.isMultiValue()) {
        return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
      }
      if (word.equals(REPLACE)) {
        next += 1;
        continue;
      }
      if (next + 1 == arguments.size()) {
        return Rejection.missing(valueAfter(option));
      }
      // The argument after an option that takes a value is that value whatever it starts with.
      boolean badVersion =
          word.equals(VERSION)
              && new Form.ComponentVersion().read(arguments.get(next + 1)).isEmpty();
      if (badVersion) {
        return Rejection.of(UsageCause.INVALID_VALUE);
      }
      next += 2;
    }

    if (ids.size() > 1 && given.contains(VERSION)) {
      return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
    }
    return addTogether(options, given);
  }

  /// The cause when the options of `ae component add` that were read do not go together: files with
  /// an id, a distribution file or a version, or neither files nor an id, or an id with no
  /// distribution file.
  private static Optional<Rejection> addTogether(
      Map<String, OptionSpec> options, Set<String> given) {
    boolean id = given.contains(ID);
    boolean files = given.contains(FILE);
    if (files && (id || given.contains(DISTRIBUTION) || given.contains(VERSION))) {
      return Rejection.of(UsageCause.UNEXPECTED_ARGUMENT);
    }
    if (!id && !files) {
      // A distribution file and a version go with an id, and a line with files takes neither.
      boolean byId = given.contains(DISTRIBUTION) || given.contains(VERSION);
      return Rejection.missing(
          byId ? "add a component id" : "add a component id or " + withValue(options, FILE));
    }
    if (id && !given.contains(DISTRIBUTION)) {
      return Rejection.missing("add " + withValue(options, DISTRIBUTION));
    }
    return Optional.empty();
  }

  /// Whether a value is of the form its option's converter reads. An option with no converter of
  /// [Form] takes any value.
  private static boolean inForm(OptionSpec option, String value) {
    return !(option.converters().length == 1 && option.converters()[0] instanceof Form<?> form)
        || form.read(value).isPresent();
  }

  /// The cause for the id that comes first after the command word, if any.
  private static Optional<Rejection> id(
      List<String> arguments, CommandSpec command, PositionalParamSpec id) {
    if (arguments.isEmpty()) {
      return Rejection.missing("add " + id.paramLabel());
    }
    String first = arguments.getFirst();
    if (first.startsWith("-")) {
      return taken(command).containsKey(first)
          ? Rejection.missing("put " + id.paramLabel() + " before " + first)
          : Rejection.of(UsageCause.UNKNOWN_OPTION);
    }
    if (!(id.converters().length == 1 && id.converters()[0] instanceof Form<?> form)) {
      throw new EngineFault(
          "id-has-a-form", "the id of `" + command.qualifiedName() + "` names no single form");
    }
    return form.read(first).isEmpty() ? Rejection.of(UsageCause.INVALID_VALUE) : Optional.empty();
  }

  /// `missing_option` when required options were not given, naming all of them.
  private static Optional<Rejection> missing(Map<String, OptionSpec> options, Set<String> given) {
    List<String> wanted = requiredLeftOut(options, given);
    if (options.containsKey(ASSEMBLY)
        && options.get(ASSEMBLY).required()
        && !given.contains(ASSEMBLY)) {
      return Rejection.missingAssembly("add " + listed(wanted));
    }
    return wanted.isEmpty() ? Optional.empty() : Rejection.missing("add " + listed(wanted));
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
