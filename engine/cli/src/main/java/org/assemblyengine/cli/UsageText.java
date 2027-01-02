package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine;
import picocli.CommandLine.Help.Ansi;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

/// What a person reads about a refused command line: a heading that names what is wrong, and lines
/// that say what to write. A typed word is escaped and cut in a heading. In a line to write it is
/// whole, and [Refusal#shown] replaces a line that would hold a character to escape, so nothing
/// typed can control the terminal.
final class UsageText {
  // The columns of a typed word that a heading shows before it is cut.
  private static final int WORD_COLUMNS = 80;

  // A word a shell reads as it is written. zsh reads one that starts with `=` as the path of a
  // command.
  private static final Pattern PLAIN_WORD = Pattern.compile("(?!=)[A-Za-z0-9_./:,=@%+-]+");

  /// The commands that take `--short`.
  static final List<String> SHORT_COMMANDS = List.of("fmt", "fix", "plan", "solve");

  private static final String USAGE = "Usage: ";

  // A width for help that no usage line reaches, so that none is wrapped.
  private static final int UNWRAPPED = 10_000;

  private UsageText() {}

  /// The heading of a refusal and its lines of help.
  record Text(String heading, List<String> help) {}

  /// A command and the words that were typed after it.
  record Typed(CommandSpec command, List<String> words) {
    /// The line as typed, with `added` written after it as it is.
    String with(List<String> added) {
      return line(command, Stream.concat(words.stream().map(UsageText::shell), added.stream()));
    }
  }

  /// The line of a command with words that are already written as a shell reads them. A leading
  /// flag that was typed goes right after the command, wherever it stands among them.
  static String line(CommandSpec command, Stream<String> written) {
    var line = new ArrayList<String>();
    line.add(command.qualifiedName());
    Optional<String> flag =
        command.userObject() instanceof ArgumentOrder.LeadingFlag leading
            ? leading.typedFlag()
            : Optional.empty();
    flag.ifPresent(line::add);
    List<String> words = written.toList();
    line.addAll(
        flag.map(name -> without(command, name, words, new LinkedHashSet<>())).orElse(words));
    return String.join(" ", line);
  }

  /// A typed word as a heading shows it.
  static String typed(String word) {
    return TerminalColumns.cut(word, WORD_COLUMNS);
  }

  /// A typed word as it can be written on a line again. It is whole, since a word that is cut or
  /// escaped is another word.
  static String shell(String word) {
    return PLAIN_WORD.matcher(word).matches() ? word : "'" + word.replace("'", "'\\''") + "'";
  }

  /// A piece of a command line, marked as such in a sentence.
  static String code(String text) {
    return "`" + text + "`";
  }

  static Text of(String heading, String... help) {
    return new Text(heading, List.of(help));
  }

  /// A word where a command of `group` belongs that is no command of it.
  static Text noCommand(CommandSpec group, String word) {
    String command = group.qualifiedName();
    String heading = code(command) + " has no command " + code(typed(word)) + ".";
    // `help` is a word of `ae` alone, and no command of a group is meant by it.
    Optional<String> close =
        word.equals(Ae.HELP_WORD)
            ? Optional.empty()
            : Engine.closestName(word, group.subcommands().keySet());
    return of(
        heading,
        close
            .map(name -> "Did you mean " + code(command + " " + name) + "?")
            .orElseGet(() ->
                "Run "
                    + code(command + " " + Ae.HELP)
                    + (group.subcommands().isEmpty() ? " for its help." : " for the commands.")));
  }

  /// A group of commands with no command after it.
  static Text needsCommand(CommandSpec group) {
    String command = group.qualifiedName();
    var names = group.subcommands().keySet();
    String help =
        names.size() == 1
            ? "Run "
                + code(command + " " + names.iterator().next() + " " + Ae.HELP)
                + " to see how to write it."
            : "Write " + code(command) + " and then " + either(names) + ".";
    return of(code(command) + " needs a command after it.", help);
  }

  /// `--short` with no command after it, so only commands that have a short form are named.
  static Text needsShortCommand(CommandSpec root) {
    String command = root.qualifiedName() + " " + Ae.SHORT;
    return of(
        code(command) + " needs a command after it.",
        "Write " + code(command) + " and then " + either(SHORT_COMMANDS) + ".");
  }

  /// `--short` before a command or an option that has no short form.
  static Text notShort(String what) {
    return of(code(Ae.SHORT) + " does not go with " + code(what) + ".", shortOnly());
  }

  /// `--json` before or after `ae update`, which has no events for a program.
  static Text updateWithoutJson() {
    return of(
        code(Ae.JSON) + " does not go with " + code("ae update") + ".",
        "Leave out " + code(Ae.JSON) + ".");
  }

  /// An option the command does not take, with the words that were typed after the command.
  static Text option(CommandSpec command, String word, List<String> words) {
    Optional<String> clashing = besideJson(command, word, words);
    if (clashing.isPresent()) {
      String heading = code(clashing.get()) + " does not go with " + code(Ae.JSON) + ".";
      return of(heading, "Give one of them.");
    }
    if (word.equals(Ae.JSON) && command.userObject() instanceof UpdateCommand) {
      return updateWithoutJson();
    }
    if (word.equals(Ae.EVENTS) && !(command.userObject() instanceof UpdateCommand)) {
      if (command.parent() == null) return twice(word);
      return shortChosen(command) || words.contains(Ae.SHORT)
          ? eventsNeedJson()
          : beforeCommand(command, word, words);
    }
    boolean shortElsewhere = word.equals(Ae.SHORT) && !SHORT_COMMANDS.contains(command.name());
    if (word.equals(Ae.JSON) || (word.equals(Ae.SHORT) && !shortElsewhere)) {
      return beforeCommand(command, word, words);
    }
    String heading = code(command.qualifiedName()) + " has no option " + code(typed(word)) + ".";
    return shortElsewhere ? of(heading, shortOnly()) : unlisted(command, word, heading);
  }

  /// A word that starts like an option and is not one: an option joined to its value, or a name
  /// written wrong.
  private static Text unlisted(CommandSpec command, String word, String heading) {
    int equals = word.indexOf('=');
    String name = equals > 0 ? word.substring(0, equals) : word;
    // The command reads this flag itself, so the model does not list it.
    Optional<String> own =
        command.userObject() instanceof ArgumentOrder.LeadingFlag leading
            ? Optional.of(leading.flag())
            : Optional.empty();
    if (equals > 0 && own.filter(name::equals).isPresent()) return noValue(name);
    OptionSpec option = command.findOption(name);
    if (equals > 0 && option != null) {
      return twoWords(option, word, word.substring(equals + 1));
    }
    List<String> names =
        Stream.concat(command.options().stream().map(OptionSpec::longestName), own.stream())
            .toList();
    return of(
        heading,
        Engine.closestName(name, names)
            .map(close -> "Did you mean " + code(close) + "?")
            .orElseGet(() ->
                "Run " + code(command.qualifiedName() + " " + Ae.HELP) + " for its options."));
  }

  /// The flag of the line that does not go with `--json`, when the word is that flag or is `--json`
  /// beside it. Moving `--json` before the command would give a line that is refused too.
  private static Optional<String> besideJson(CommandSpec command, String word, List<String> words) {
    boolean shortBefore = shortChosen(command);
    boolean json = word.equals(Ae.JSON);
    boolean jsonBesideShort = json && (shortBefore || words.contains(Ae.SHORT));
    boolean shortBesideJson = word.equals(Ae.SHORT) && words.contains(Ae.JSON);
    if (SHORT_COMMANDS.contains(command.name()) && (shortBesideJson || jsonBesideShort)) {
      return Optional.of(Ae.SHORT);
    }
    boolean helpBesideJson = word.equals(Ae.HELP_LETTER) && words.contains(Ae.JSON);
    boolean jsonBesideHelp = json && words.contains(Ae.HELP_LETTER);
    return helpBesideJson || jsonBesideHelp ? Optional.of(Ae.HELP_LETTER) : Optional.empty();
  }

  /// Whether `--short` stood before the command.
  private static boolean shortChosen(CommandSpec command) {
    return command.root().userObject() instanceof Ae ae && ae.rendering() == Rendering.SHORT;
  }

  /// `--events` on a line that has no JSON events.
  static Text eventsNeedJson() {
    return of(code(Ae.EVENTS) + " needs " + code(Ae.JSON) + ".", "Give both before the command.");
  }

  /// An option among the words after `ae help`, with the line that asks for the help without it.
  static Text notWithHelp(String option, String line) {
    return of(
        code(typed(option)) + " does not go with " + code(Ae.HELP_WORD) + ".",
        "Write " + code(line) + ".");
  }

  /// A flag that stands right after its command, written further on, with the line in order.
  static Text flagLate(CommandSpec command, String flag, String line) {
    return of(
        code(flag) + " goes right after " + code(command.qualifiedName()) + ".",
        "Write " + code(line) + ".");
  }

  /// An option, or a word that may be given only once, as it is shown.
  static Text twice(String given) {
    return of(code(given) + " is given twice.", "Give it once.");
  }

  /// A version given beside more than one id, when a version is that of one component.
  static Text versionOfSeveral(CommandSpec command) {
    return new Text(code("--version") + " does not go with more than one id.", usage(command));
  }

  /// A word the command does not take.
  static Text notTaken(CommandSpec command, String word) {
    return new Text(
        code(command.qualifiedName()) + " does not take " + code(typed(word)) + ".",
        usage(command));
  }

  /// Two parts of a line, already written as a shell reads them, that do not go together.
  static Text apart(CommandSpec command, String first, String second) {
    return new Text(code(first) + " does not go with " + code(second) + ".", usage(command));
  }

  static Text needsValue(OptionSpec option) {
    return of(
        code(option.longestName()) + " needs a value.",
        "Write " + code(option.longestName() + " " + option.paramLabel()) + ".");
  }

  /// A value outside its form, for the option or the id it was given for.
  static Text notAccepted(String value, String subject, Form<?> form) {
    return of(
        refusedValue(value, subject),
        form.accepts() + " For example, " + code(form.example()) + ".");
  }

  static String refusedValue(String value, String subject) {
    String shown = value.isEmpty() ? "An empty value" : code(typed(value));
    return shown + " is not accepted for " + code(subject) + ".";
  }

  /// A box whose lowest corner is past its highest on some axis.
  static Text corners() {
    return of(
        code("--min") + " and " + code("--max") + " are not accepted together.",
        "Each coordinate of "
            + code("--min")
            + " is at most that of "
            + code("--max")
            + ". For example, "
            + code("--min 0,0,0 --max 255,127,255")
            + ".");
  }

  /// A line that leaves something out.
  ///
  /// @param items what is left out, each marked as code, and a choice written with "or"
  /// @param lines the lines to write, one for each form of the command that can still be meant
  static Text needs(CommandSpec command, List<String> items, List<String> lines) {
    int last = items.size() - 1;
    // A comma keeps a choice apart from what is needed beside it.
    String all =
        last > 0 && items.get(last).contains(" or ")
            ? String.join(", ", items.subList(0, last)) + ", and " + items.get(last)
            : listed(items, "and");
    var help = new ArrayList<String>();
    for (String line : lines) {
      help.add((help.isEmpty() ? "Write " : "Or write ") + code(line) + ".");
    }
    return new Text(code(command.qualifiedName()) + " needs " + all + ".", help);
  }

  /// The items of a sentence, the last one after `conjunction`.
  static String listed(List<String> items, String conjunction) {
    int last = items.size() - 1;
    return last < 1
        ? String.join("", items)
        : String.join(", ", items.subList(0, last)) + " " + conjunction + " " + items.get(last);
  }

  /// The usage lines of the command's help, each on one line.
  static List<String> usage(CommandSpec command) {
    // The help page is wrapped to its width; a usage line in a refusal is whole.
    int width = command.usageMessage().width();
    command.usageMessage().width(UNWRAPPED);
    String help;
    try {
      help = new Invocation.Help(command.commandLine()).text(Ansi.OFF);
    } finally {
      command.usageMessage().width(width);
    }
    var lines = new ArrayList<String>();
    for (String line : help.split("\n", -1)) {
      if (lines.isEmpty()) {
        if (line.startsWith(USAGE)) lines.add(line.strip());
        continue;
      }
      if (!line.startsWith(" ")) break;
      String part = line.strip();
      if (part.startsWith(command.root().name() + " ")) {
        lines.add(USAGE + part);
      } else {
        lines.set(lines.size() - 1, lines.getLast() + " " + part);
      }
    }
    return lines;
  }

  private static String either(Iterable<String> names) {
    var items = new ArrayList<String>();
    names.forEach(name -> items.add(code(name)));
    return listed(items, "or");
  }

  private static String shortOnly() {
    return "Only "
        + listed(SHORT_COMMANDS.stream().map(UsageText::code).toList(), "and")
        + " have a short form.";
  }

  /// An option of `ae` written after the command, with the line written as it is meant. A group
  /// with nothing after it still needs one of its commands.
  private static Text beforeCommand(CommandSpec command, String flag, List<String> words) {
    String root = command.root().name();
    var before = new LinkedHashSet<String>();
    List<String> kept = without(command, flag, words, before);
    String rest =
        line(command, kept.stream().map(UsageText::shell)).substring(root.length()).strip();
    String missing = !command.subcommands().isEmpty() && kept.isEmpty() ? "<command>" : "";
    String line =
        String.join(
            " ",
            Stream.of(List.of(root), before, List.of(rest, missing))
                .flatMap(Collection::stream)
                .filter(part -> !part.isEmpty())
                .toList());
    return of(code(flag) + " goes before the command.", "Write " + code(line) + ".");
  }

  /// The words without `flag` where it stands as itself. As the value of an option it stays. After
  /// a group, the words can name one of its commands, whose options then count. `--events` needs
  /// `--json`, so a line with one of them loses both here.
  ///
  /// @param before collects what the line needs before the command instead, in order
  private static List<String> without(
      CommandSpec command, String flag, List<String> words, Set<String> before) {
    before.add(flag.equals(Ae.EVENTS) ? Ae.JSON : flag);
    var kept = new ArrayList<String>();
    CommandSpec named = command;
    boolean value = false;
    ListIterator<String> rest = words.listIterator();
    while (rest.hasNext()) {
      String word = rest.next();
      if (!canBeValue(named, word)) value = false;
      if (!value && before.contains(word)) continue;
      if (!value && word.equals(Ae.EVENTS) && before.contains(Ae.JSON)) {
        before.add(Ae.EVENTS + " " + form(rest));
        continue;
      }
      OptionSpec option = named.findOption(word);
      CommandLine below = value ? null : named.subcommands().get(word);
      value = !value && option != null && option.arity().max() > 0;
      if (below != null) named = below.getCommandSpec();
      kept.add(word);
    }
    return kept;
  }

  /// The form that follows `--events`, taken from the words. Where none follows, the next word
  /// stays and a placeholder stands for the form.
  private static String form(ListIterator<String> rest) {
    if (rest.hasNext()) {
      String next = rest.next();
      if (!next.startsWith("-")) return shell(next);
      rest.previous();
    }
    return "<form>";
  }

  /// Whether the command reads the word as a value after an option that takes one. No value of a
  /// solve starts with `-`.
  static boolean canBeValue(CommandSpec command, String word) {
    return !(command.userObject() instanceof SolveCommand && word.startsWith("-"));
  }

  private static Text noValue(String name) {
    return of(code(name) + " takes no value.", "Write " + code(name) + ".");
  }

  /// An option joined to a value with `=`, which no command reads.
  private static Text twoWords(OptionSpec option, String word, String value) {
    String name = option.longestName();
    if (option.arity().max() == 0) return noValue(name);
    return of(
        code(typed(word)) + " has to be two words.",
        "Write " + code(name + " " + (value.isEmpty() ? option.paramLabel() : shell(value))) + ".");
  }
}
