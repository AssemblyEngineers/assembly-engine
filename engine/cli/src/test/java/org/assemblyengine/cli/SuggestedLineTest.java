package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import picocli.CommandLine.Model.ArgSpec;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

/// Pins the rule every suggested line follows: once its placeholders are filled in, the command
/// line accepts it, and it still says every word that was typed. Each command of the model has its
/// parts left out and its words put in the wrong place, one mistake at a time.
class SuggestedLineTest {
  private static final Pattern SUGGESTION = Pattern.compile("(?:Write|Or write) `ae (.+)`\\.");

  // A flag `rollback` reads itself, so the model does not list it.
  private static final String STAGE = "--stage";

  // A word of a line as a shell reads it: quoted text, an escaped quote, and the characters that
  // mean only themselves, which include those of a placeholder.
  private static final Pattern WORD = Pattern.compile("(?:'[^']*'|\\\\'|[A-Za-z0-9_./:,=@%+<>-])+");
  private static final Pattern PART = Pattern.compile("'([^']*)'|\\\\(')|([^'\\\\]+)");

  // Values a shell has to have quoted, and values wider than a line.
  private static final List<String> ODD_VALUES =
      List.of(
          "it's a " + "long folder/".repeat(9) + "servers.json",
          "x".repeat(120),
          "=ls",
          "$HOME/*.json");

  @TestFactory
  Stream<DynamicTest> everySuggestedLineIsAcceptedAndSaysWhatWasTyped() {
    return RefusalTest.commands()
        .filter(named -> named.command().getSubcommands().isEmpty())
        .map(named -> dynamicTest(String.join(" ", named.words()), () -> check(named)));
  }

  // A word with a control or direction character cannot be written as it was typed.
  @TestFactory
  Stream<DynamicTest> noHelpShowsAWordWithAnEscapedCharacter() {
    return RefusalTest.commands()
        .filter(named -> named.command().getSubcommands().isEmpty())
        .map(named -> dynamicTest(String.join(" ", named.words()), () -> checkEscaped(named)));
  }

  private static void check(RefusalTest.Named named) {
    CommandSpec command = named.command().getCommandSpec();
    var failures = new ArrayList<String>();
    var checked = new LinkedHashSet<List<String>>();
    List<List<String>> bases = bases(named);
    var typedBases = new ArrayList<>(bases);
    for (String odd : ODD_VALUES) {
      typedBases.addAll(withValue(named, bases, odd));
    }
    for (List<String> base : typedBases) {
      for (List<String> typed : mistakes(command, base)) {
        var line = new ArrayList<>(named.words());
        line.addAll(typed);
        if (!checked.add(line)) continue;
        for (List<String> suggested : suggestions(line)) {
          String refusal = whyNot(command, line, suggested);
          if (!refusal.isEmpty()) failures.add(line + " suggests " + suggested + ": " + refusal);
        }
      }
    }
    assertEquals("", String.join("\n", failures));
    assertFalse(bases.isEmpty(), "no accepted line to start from");
  }

  private static void checkEscaped(RefusalTest.Named named) {
    CommandSpec command = named.command().getCommandSpec();
    var failures = new ArrayList<String>();
    List<List<String>> bases = bases(named);
    for (String odd : List.of("a\u0007b", "a\u202eb")) {
      for (List<String> base : withValue(named, bases, odd)) {
        for (List<String> typed : mistakes(command, base)) {
          var line = new ArrayList<>(named.words());
          line.addAll(typed);
          if (!(Invocation.parse(line) instanceof Invocation.Usage usage)) continue;
          usage.refusal().text().help().stream()
              .filter(help -> help.contains("a\\u") || help.contains(odd))
              .forEach(help -> failures.add(line + ": " + help));
        }
      }
    }
    assertEquals("", String.join("\n", failures));
  }

  /// The accepted lines made by writing `value` in place of one value that may be any text.
  private static List<List<String>> withValue(
      RefusalTest.Named named, List<List<String>> bases, String value) {
    var changed = new LinkedHashSet<List<String>>();
    var seen = new LinkedHashSet<String>();
    for (List<String> base : bases) {
      for (int at = 0; at < base.size(); at++) {
        String role = at == 0 ? "" : base.get(at - 1);
        if (!base.get(at).equals("x") || seen.contains(role)) continue;
        var other = new ArrayList<>(base);
        other.set(at, value);
        var line = new ArrayList<>(named.words());
        line.addAll(other);
        if (accepted(line)) {
          seen.add(role);
          changed.add(other);
        }
      }
    }
    return List.copyOf(changed);
  }

  /// The words after the command in lines that are accepted: the command alone or the lines it
  /// suggests for that, and each of those with one more option.
  private static List<List<String>> bases(RefusalTest.Named named) {
    CommandSpec command = named.command().getCommandSpec();
    var starts = new ArrayList<List<String>>();
    if (accepted(named.words())) starts.add(List.of());
    for (List<String> suggested : suggestions(named.words())) {
      List<String> line = filled(command, suggested);
      if (accepted(line)) starts.add(line.subList(named.words().size(), line.size()));
    }
    var bases = new ArrayList<>(starts);
    for (List<String> start : starts) {
      for (OptionSpec option : options(command)) {
        if (start.contains(option.longestName())) continue;
        var longer = new ArrayList<>(start);
        longer.add(option.longestName());
        if (option.arity().max() > 0) longer.add(RefusalTest.sample(option));
        var line = new ArrayList<>(named.words());
        line.addAll(longer);
        if (accepted(line)) bases.add(longer);
      }
      if (named.words().equals(List.of("rollback"))) {
        bases.add(Stream.concat(Stream.of(STAGE), start.stream()).toList());
      }
    }
    return bases;
  }

  private static List<OptionSpec> options(CommandSpec command) {
    return command.options().stream()
        .filter(option -> !option.usageHelp() && !option.versionHelp())
        .toList();
  }

  /// The lines one mistake away from `base`: a part left out, an option or an id moved to either
  /// end, `--json` or `--short` after the command. A moved option is also tried with another part
  /// left out, which commands with an id answer in one refusal.
  private static List<List<String>> mistakes(CommandSpec command, List<String> base) {
    List<List<String>> parts = parts(command, base);
    var lines = new ArrayList<List<String>>();
    lines.add(List.of());
    for (int at = 0; at < parts.size(); at++) {
      var without = new ArrayList<>(parts);
      List<String> part = without.remove(at);
      lines.add(joined(without));
      var first = new ArrayList<>(without);
      first.addFirst(part);
      lines.add(joined(first));
      var last = new ArrayList<>(without);
      last.addLast(part);
      lines.add(joined(last));
      if (command.positionalParameters().isEmpty()) continue;
      for (int other = 1; other < first.size(); other++) {
        var less = new ArrayList<>(first);
        less.remove(other);
        lines.add(joined(less));
      }
    }
    for (int at = 0; at <= parts.size(); at++) {
      for (String flag : List.of(Ae.JSON, Ae.SHORT)) {
        if (base.contains(flag)) continue;
        var flagged = new ArrayList<>(parts);
        flagged.add(at, List.of(flag));
        lines.add(joined(flagged));
      }
    }
    return lines;
  }

  // An option stays with its value.
  private static List<List<String>> parts(CommandSpec command, List<String> words) {
    var parts = new ArrayList<List<String>>();
    for (int at = 0; at < words.size(); at++) {
      OptionSpec option = command.findOption(words.get(at));
      boolean takesValue = option != null && option.arity().max() > 0 && at + 1 < words.size();
      parts.add(words.subList(at, takesValue ? at + 2 : at + 1));
      if (takesValue) at++;
    }
    return parts;
  }

  private static List<String> joined(List<List<String>> parts) {
    return parts.stream().flatMap(List::stream).toList();
  }

  private static boolean accepted(List<String> line) {
    return Invocation.parse(line) instanceof Invocation.Run;
  }

  /// The words after `ae` of each line a refusal says to write.
  private static List<List<String>> suggestions(List<String> line) {
    if (!(Invocation.parse(line) instanceof Invocation.Usage usage)) return List.of();
    return usage.refusal().text().help().stream()
        .map(SUGGESTION::matcher)
        .filter(matcher -> matcher.matches())
        .map(matcher -> words(matcher.group(1)))
        .toList();
  }

  /// The words a shell reads from a suggested line. A line that holds anything a shell would not
  /// read as it is written is a fault of its own.
  private static List<String> words(String line) {
    List<String> written = WORD.matcher(line).results().map(MatchResult::group).toList();
    assertEquals(line, String.join(" ", written), "not what a shell reads");
    return written.stream().map(SuggestedLineTest::unquoted).toList();
  }

  private static String unquoted(String word) {
    return PART.matcher(word)
        .results()
        .flatMap(part -> Stream.of(part.group(1), part.group(2), part.group(3)))
        .filter(Objects::nonNull)
        .collect(Collectors.joining());
  }

  private static List<String> filled(CommandSpec command, List<String> words) {
    var samples = new HashMap<String, String>();
    for (ArgSpec argument : command.args()) {
      samples.put(argument.paramLabel(), RefusalTest.sample(argument));
    }
    samples.putAll(checkedLater(command));
    return words.stream().map(word -> samples.getOrDefault(word, word)).toList();
  }

  /// Values whose form the model does not give, because the command checks them itself.
  private static Map<String, String> checkedLater(CommandSpec command) {
    return switch (command.qualifiedName()) {
      case "ae solve" ->
          Map.of(
              "<element>", new Form.Element().example(),
              "<assembly>.<element>", new Form.Element().example());
      case "ae world create" -> Map.of("<id>", new Form.Dimension().example(), "<x,y,z>", "0,64,0");
      case "ae receipt note" ->
          Map.of(
              "<path>",
              new Form.NoteRender(new Form.PlanId().example(), false, render -> true).example());
      default -> Map.of();
    };
  }

  /// Why a suggested line does not do for the line that was typed, or nothing.
  private static String whyNot(CommandSpec command, List<String> typed, List<String> suggested) {
    List<String> line = filled(command, suggested);
    if (!accepted(line)) {
      return "refused once filled in, " + Invocation.parse(line);
    }
    var left = new ArrayList<>(line);
    for (String word : typed) {
      if (!left.remove(word)) return "leaves out " + word;
    }
    for (List<String> part : parts(command, typed)) {
      if (part.size() == 2 && !parts(command, line).contains(part)) return "parts " + part;
    }
    return outOfPlace(command, typed, suggested);
  }

  // A flag of `ae` goes before the command unless the command has one of its own, and `--stage` of
  // `rollback` goes right after it.
  private static String outOfPlace(
      CommandSpec command, List<String> typed, List<String> suggested) {
    for (String flag : List.of(Ae.JSON, Ae.SHORT)) {
      boolean ofAe = typed.contains(flag) && command.findOption(flag) == null;
      if (ofAe && !suggested.getFirst().equals(flag)) return flag + " is not before the command";
    }
    if (command.name().equals("rollback")) {
      int stage = suggested.indexOf(STAGE);
      if (stage >= 0 && !suggested.get(stage - 1).equals("rollback")) return STAGE + " is late";
    }
    return "";
  }
}
