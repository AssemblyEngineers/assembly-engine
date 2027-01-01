package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/// Pins what the command reference says of the commands, so documentation built from it can rely on
/// every command being there and on the order, values and usage forms it lists.
class CommandReferenceTest {
  private static final JsonBoolean YES = JsonBoolean.TRUE;
  private static final JsonBoolean NO = JsonBoolean.FALSE;

  @Test
  void everyCommandIsListedAfterTheOneThatGroupsIt() {
    var expected = new ArrayList<String>();
    addNames(new Ae().commandLine(), expected);

    assertEquals(expected, commands().stream().map(command -> string(command, "name")).toList());
    assertTrue(expected.contains("ae component add"), expected.toString());
    assertEquals(
        strings("ae component add", "ae component remove"),
        command("ae component").members().get("subcommands"));
  }

  @Test
  void optionsKeepTheOrderOfTheHelpAndSayWhatTheyTake() {
    List<JsonObject> options = objects(command("ae plan"), "options");

    assertEquals(
        List.of("--assembly", "--snapshot", "--registry", "--time-limit", "--stage", "--help"),
        options.stream().map(option -> string(option, "name")).toList());
    assertEquals(
        List.of(YES, YES, YES, NO, NO, NO),
        options.stream().map(option -> option.members().get("required")).toList());
    assertEquals("<name>", string(options.getFirst(), "value"));
    assertEquals("<hash>", string(options.get(1), "value"));
    assertFalse(options.getLast().members().containsKey("value"));
  }

  @Test
  void eachUsageFormIsOneLine() {
    assertEquals(
        strings(
            "ae component add <id> [<id> ...] --distribution <file> [--version <version>] [--replace] [--help]",
            "ae component add --file <jar> [--file <jar> ...] [--replace] [--help]"),
        command("ae component add").members().get("usage"));
    // A command with no synopsis of its own, which picocli wraps at the width of the help.
    assertEquals(
        strings(
            "ae plan --assembly <name> --snapshot <hash> --registry <hash> [--time-limit <duration>]"
                + " [--stage <cells>] [--help]"),
        command("ae plan").members().get("usage"));
  }

  @Test
  void argumentsAndOptionsSayWhetherTheyRepeatAndAreRequired() {
    var add = command("ae component add");
    JsonObject id = objects(add, "arguments").getFirst();
    JsonObject file =
        objects(add, "options").stream()
            .filter(option -> string(option, "name").equals("--file"))
            .findFirst()
            .orElseThrow();

    assertEquals("<id>", string(id, "name"));
    assertEquals(NO, id.members().get("required"));
    assertEquals(YES, id.members().get("repeatable"));
    assertEquals(YES, file.members().get("repeatable"));
    assertEquals(
        YES, objects(command("ae check"), "arguments").getFirst().members().get("required"));
    JsonObject removed = objects(command("ae component remove"), "arguments").getFirst();
    assertEquals(YES, removed.members().get("required"));
    assertEquals(YES, removed.members().get("repeatable"));
  }

  @Test
  void theReceiptOfRollbackExplainsTheStageWord() {
    // `--stage` is read before picocli sees the line, so no option describes it.
    JsonObject receipt = objects(command("ae rollback"), "arguments").getFirst();

    assertTrue(string(receipt, "description").contains("--stage"), receipt.toString());
  }

  private static void addNames(CommandLine line, List<String> names) {
    names.add(line.getCommandSpec().qualifiedName());
    line.getSubcommands().values().forEach(command -> addNames(command, names));
  }

  private static List<JsonObject> commands() {
    return objects(CommandReference.document(), "commands");
  }

  private static JsonObject command(String name) {
    return commands().stream()
        .filter(command -> string(command, "name").equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static List<JsonObject> objects(JsonObject parent, String key) {
    var array = (JsonArray) Objects.requireNonNull(parent.members().get(key));
    return array.elements().stream().map(JsonObject.class::cast).toList();
  }

  private static String string(JsonObject parent, String key) {
    return ((JsonString) Objects.requireNonNull(parent.members().get(key))).value();
  }

  private static JsonArray strings(String... values) {
    return new JsonArray(List.of(values).stream().<JsonValue>map(JsonString::new).toList());
  }
}
