package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;
import picocli.CommandLine.Help.Ansi;

/// Walks the commands of `ae`, so that a command with no heading, no example or an example it
/// refuses fails here without being listed.
class HelpExampleTest {
  @Test
  void everyCommandIsUnderOneHeadingInTheOrderRefusalsNameThem() {
    List<String> listed =
        CommandHeading.ALL.stream().flatMap(heading -> heading.commands().stream()).toList();

    assertEquals(List.copyOf(new Ae().commandLine().getSubcommands().keySet()), listed);
  }

  @Test
  void everyHelpEndsWithALineItsCommandAccepts() {
    for (CommandLine command : commandsUnder(new Ae().commandLine())) {
      String name = command.getCommandSpec().qualifiedName();
      List<String> examples = examples(command);

      assertTrue(examples.size() == 1 || examples.size() == 2, name + ": " + examples);
      // The example of a group is one of a command in it.
      String example = examples.getFirst() + " ";
      assertTrue(example.startsWith(name + " "), name + ": " + example);
      for (String line : examples) {
        assertTrue(parse(line) instanceof Invocation.Run, name + ": " + line);
      }
    }
  }

  @Test
  void theHelpOfAStepOfAChangeEndsWithTheStepAfterIt() {
    var next = new LinkedHashMap<String, String>();
    for (CommandLine command : commandsUnder(new Ae().commandLine())) {
      List<String> examples = examples(command);
      if (examples.size() == 2) {
        CommandLine following = reached(examples.getLast());
        next.put(
            command.getCommandSpec().qualifiedName(), following.getCommandSpec().qualifiedName());
      }
    }

    assertEquals(
        Map.of(
            "ae plan", "ae render",
            "ae render", "ae receipt note",
            "ae receipt note", "ae apply",
            "ae apply", "ae check",
            "ae check", "ae plan"),
        next);
  }

  @Test
  void theHelpOfApplySaysWhenItNeedsAReceiptNote() {
    CommandLine apply = new Ae().commandLine().getSubcommands().get("apply");
    String help = apply.getUsageMessage(Ansi.OFF).replaceAll("\\s+", " ");

    String note =
        "A live apply needs a receipt note of the plan, which ae receipt note writes. A dry run"
            + " needs none.";
    assertTrue(help.contains(note), help);
  }

  @Test
  void theHelpOfAeEndsWithTheFirstSteps() {
    String help = new Ae().commandLine().getUsageMessage(Ansi.OFF);

    assertTrue(help.endsWith("\n\nFirst steps: https://assemblyengine.org/\n"), help);
  }

  /// The commands the help shows after the options, each on one line: its example and, where there
  /// is one, the command that follows.
  private static List<String> examples(CommandLine command) {
    String help = command.getUsageMessage(Ansi.OFF);
    String heading = "\nExample:\n";
    int start = help.indexOf(heading);
    assertTrue(start > 0, help);
    return help.substring(start + heading.length())
        .replaceAll(" \\\\\n +", " ")
        .lines()
        .filter(line -> line.startsWith("  "))
        .map(String::strip)
        .toList();
  }

  private static Invocation parse(String line) {
    return Invocation.parse(words(line));
  }

  private static CommandLine reached(String line) {
    CommandLine at = new Ae().commandLine();
    for (String word : words(line)) {
      CommandLine next = at.getSubcommands().get(word);
      if (next == null) break;
      at = next;
    }
    return at;
  }

  /// The words after `ae`. No example quotes one.
  private static List<String> words(String line) {
    List<String> words = List.of(line.split(" "));
    return words.subList(1, words.size());
  }

  private static List<CommandLine> commandsUnder(CommandLine group) {
    var all = new ArrayList<CommandLine>();
    for (CommandLine command : group.getSubcommands().values()) {
      all.add(command);
      all.addAll(commandsUnder(command));
    }
    return all;
  }
}
