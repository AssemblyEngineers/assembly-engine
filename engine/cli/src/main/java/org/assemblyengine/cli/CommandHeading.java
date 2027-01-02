package org.assemblyengine.cli;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import picocli.CommandLine.Help;
import picocli.CommandLine.Help.Ansi.Text;
import picocli.CommandLine.Help.Column;
import picocli.CommandLine.Help.TextTable;
import picocli.CommandLine.Model.UsageMessageSpec;

/// A heading of `ae --help`.
///
/// @param commands the words of the commands under it, in the order the help lists them
record CommandHeading(String title, List<String> commands) {
  /// The headings in the order of the work.
  static final List<CommandHeading> ALL =
      List.of(
          of("Start a world", "world", "component"),
          of("Read the server", "info", "fetch", "query"),
          of("Design", "guide", "fmt", "fix", "validate", "kit", "solve", "explain"),
          of("Plan and look", "plan", "assets", "render"),
          of("Change the world", "receipt", "apply", "check", "rollback", "index"),
          of("Keep it small", "prune"),
          of("Keep ae current", "update"),
          of("For other programs", "batch", "lsp", "serve", "check-solve"));

  // Picocli's own list leaves two columns before a name, before a description and before the lines
  // a description wraps to.
  private static final int INDENT = 2;

  private static CommandHeading of(String title, String... commands) {
    return new CommandHeading(title, List.of(commands));
  }

  /// The command list of `ae`. The descriptions of all headings start at one column.
  static String list(Help ae) {
    int names =
        ALL.stream()
            .flatMap(heading -> heading.commands.stream())
            .mapToInt(String::length)
            .max()
            .orElseThrow();
    var list = new StringBuilder();
    for (CommandHeading heading : ALL) {
      list.append(System.lineSeparator())
          .append(ae.colorScheme().ansi().string("@|bold " + heading.title + "|@"))
          .append(System.lineSeparator())
          .append(heading.table(ae, names + INDENT));
    }
    return list.toString();
  }

  /// The commands under the heading, with their names in a column of the given width.
  private TextTable table(Help ae, int names) {
    TextTable table =
        TextTable.forColumns(
            ae.colorScheme(),
            new Column(names, INDENT, Column.Overflow.SPAN),
            new Column(
                ae.commandSpec().usageMessage().width() - names, INDENT, Column.Overflow.WRAP));
    Map<String, Help> all = ae.subcommands();
    for (String name : commands) {
      Help command = Objects.requireNonNull(all.get(name), name);
      Text text = ae.colorScheme().text(line(command.commandSpec().usageMessage()));
      table.addRowValues(command.commandNamesText(", "), text);
    }
    return table;
  }

  /// The line that describes a command in a list: its header, or else the first line of its
  /// description.
  private static String line(UsageMessageSpec usage) {
    return usage.header().length > 0 ? usage.header()[0] : usage.description()[0];
  }
}
