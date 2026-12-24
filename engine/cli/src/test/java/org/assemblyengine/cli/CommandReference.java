package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import picocli.CommandLine;
import picocli.CommandLine.Help;
import picocli.CommandLine.Help.Ansi;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;

/// Writes the commands of `ae` as canonical JSON, for documentation that lists their options. It
/// reads the same picocli model that parses a line and prints `--help`, so the three agree. The
/// Gradle task `:cli:commandReference` runs it. It is no part of the shipped tool.
///
/// The document has one member, `commands`: the root first, and each command before the ones it
/// groups. A command has its full `name`, a `description`, and a list each of `usage` forms,
/// `arguments`, `options` and the names of its `subcommands`, in the order help gives them.
final class CommandReference {
  private CommandReference() {}

  /// Writes the document to the file its one argument names.
  public static void main(String[] arguments) throws IOException {
    Path file = Path.of(arguments[0]);
    Files.createDirectories(file.toAbsolutePath().getParent());
    Files.write(file, CanonicalJson.write(document()));
  }

  /// The document for every command of `ae`.
  static JsonObject document() {
    var commands = new ArrayList<JsonValue>();
    describe(new Ae().commandLine(), commands);
    return new JsonObject(Map.of("commands", new JsonArray(commands)));
  }

  private static void describe(CommandLine line, List<JsonValue> commands) {
    var spec = line.getCommandSpec();
    // Picocli does not promise an order for options bound to methods, so help sorts them by their
    // declared `order`. The sort is stable, which keeps the declared order of the rest.
    var options =
        spec.options().stream()
            .sorted(Comparator.comparingInt(OptionSpec::order))
            .map(CommandReference::option)
            .toList();
    var arguments = spec.positionalParameters().stream().map(CommandReference::argument).toList();
    var subcommands = List.copyOf(line.getSubcommands().values());

    commands.add(
        new JsonObject(
            Map.of(
                "name",
                new JsonString(spec.qualifiedName()),
                "description",
                text(spec.usageMessage().description()),
                "usage",
                strings(usage(line)),
                "arguments",
                new JsonArray(arguments),
                "options",
                new JsonArray(options),
                "subcommands",
                strings(
                    subcommands.stream()
                        .map(command -> command.getCommandSpec().qualifiedName())
                        .toList()))));
    subcommands.forEach(command -> describe(command, commands));
  }

  /// The forms of the usage line, each on one line. Help wraps a long form and indents what
  /// follows, and only a line that starts with the command's name starts another form.
  private static List<String> usage(CommandLine line) {
    var spec = line.getCommandSpec();
    // Plain whatever terminal Gradle runs in.
    var help = line.getHelpFactory().create(spec, Help.defaultColorScheme(Ansi.OFF));
    var forms = new ArrayList<String>();
    help.synopsis(0)
        .lines()
        .map(String::strip)
        .filter(part -> !part.isEmpty())
        .forEach(part -> {
          if (forms.isEmpty() || part.startsWith(spec.qualifiedName() + " ")) {
            forms.add(part);
          } else {
            forms.add(forms.removeLast() + " " + part);
          }
        });
    return forms;
  }

  /// An option, with `value` only when it takes one.
  private static JsonValue option(OptionSpec option) {
    var members = new TreeMap<String, JsonValue>();
    members.put("name", new JsonString(option.longestName()));
    members.put("description", text(option.description()));
    members.put("required", bool(option.required()));
    members.put("repeatable", bool(option.isMultiValue()));
    if (option.arity().max() > 0) {
      members.put("value", new JsonString(option.paramLabel()));
    }
    return new JsonObject(members);
  }

  /// An argument. Its description is empty when help hides it because the usage forms explain it.
  private static JsonValue argument(PositionalParamSpec argument) {
    return new JsonObject(
        Map.of(
            "name", new JsonString(argument.paramLabel()),
            "description", text(argument.description()),
            "required", bool(argument.required()),
            "repeatable", bool(argument.isMultiValue())));
  }

  private static JsonBoolean bool(boolean value) {
    return value ? JsonBoolean.TRUE : JsonBoolean.FALSE;
  }

  private static JsonString text(String... lines) {
    return new JsonString(String.join(" ", lines));
  }

  private static JsonArray strings(List<String> values) {
    return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
  }
}
