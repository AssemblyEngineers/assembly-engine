package org.assemblyengine.cli;

import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.jspecify.annotations.Nullable;

/// Summarize the exact preview without printing a line for every file in a stored plan.
final class ConversionText {
  private ConversionText() {}

  /// Offer the exact command only after showing the findings and checking staging space.
  static void write(PrintStream out, Event.WorldConversion event) {
    var result = event.result().members();
    if (!(result.get("preview") instanceof JsonObject preview)) {
      out.print(text(result.get("status")) + ". " + text(result.get("reason")) + "\n");
      return;
    }
    var fields = preview.members();
    var inputs = ((JsonObject) Objects.requireNonNull(fields.get("inputs"))).members();
    boolean undo = text(fields.get("operation")).equals("undo");
    String assembly = text(fields.get("assembly"));
    out.print("entries " + inputs.size() + "\n");
    out.print(undo ? "Undo conversion\n" : "Convert to a world\n");
    out.print("Root " + text(fields.get("root")) + "\n");
    out.print("World " + text(fields.get("world")) + ", assembly " + assembly + "\n");
    changes(out, inputs, fields, event.createdFiles());
    out.print("No blocks or server records will change.\n");
    out.print(text(fields.get("undo")) + "\n");
    if (undo) out.print("Undo ends at the first change, including a design edit.\n");
    comparison(out, (JsonObject) Objects.requireNonNull(fields.get("plan")));
    findings(out, "Warning", fields.get("warnings"));
    findings(out, "Refusal", fields.get("refusals"));
    findings(out, "Refusal", result.get("client_refusals"));
    boolean space = enoughSpace(out, result.get("free_bytes"), event.stagingBytes());
    if (event.refused() || !space || !elements(result.get("client_refusals")).isEmpty()) {
      out.print(
          undo ? "Undo is blocked.\n" : "Conversion is blocked until the refusals are resolved.\n");
      return;
    }
    String command = undo ? "undo-conversion" : "convert --assembly " + assembly;
    out.print("To confirm, run this command in the root shown above.\n");
    out.print("ae world " + command + " --confirm " + text(result.get("fingerprint")) + "\n");
  }

  /// Input fingerprints distinguish files from directories, which still count as entries.
  private static void changes(
      PrintStream out, Map<String, JsonValue> inputs, Map<String, JsonValue> fields, int created) {
    var moves = new LinkedHashMap<String, Integer>();
    var outputs = (JsonObject) Objects.requireNonNull(fields.get("outputs"));
    var destinations = new LinkedHashSet<String>();
    for (var output : outputs.members().values()) destinations.add(((JsonString) output).value());
    int moved = 0;
    for (var value : elements(fields.get("moves"))) {
      var pair = elements(value);
      String from = ((JsonString) pair.getFirst()).value();
      String to = ((JsonString) pair.getLast()).value();
      boolean file = inputs.get(from) instanceof JsonString;
      if (file) moved++;
      String route =
          file && !name(from).equals(name(to))
              ? Lines.printable(from) + " -> " + Lines.printable(to)
              : route(from, to, destinations);
      moves.merge(route, file ? 1 : 0, Integer::sum);
    }
    int removed = 0;
    for (var value : elements(fields.get("remove"))) {
      if (inputs.get(((JsonString) value).value()) instanceof JsonString) removed++;
    }
    out.print("Files moved " + moved + ", created " + created + ", removed " + removed + "\n");
    moves.forEach((route, count) -> {
      String suffix = count == 0 ? "" : " (" + count + (count == 1 ? " file)" : " files)");
      out.print("  Move " + route + suffix + "\n");
    });
    var stays = new LinkedHashSet<String>();
    for (var value : elements(fields.get("unchanged"))) {
      String path = ((JsonString) value).value();
      stays.add(directory(inputs.get(path) instanceof JsonString ? parent(path) : path));
    }
    for (var path : stays) out.print("  Stay in place " + path + "\n");
  }

  /// Strip unchanged suffixes down to the output directories. Legacy plans move into history, apart
  /// from the directory where the new world will write its plans.
  private static String route(String from, String to, Set<String> destinations) {
    while (!from.isEmpty()
        && !to.isEmpty()
        && !destinations.contains(to)
        && !from.equals(".ae/plans")
        && name(from).equals(name(to))) {
      from = parent(from);
      to = parent(to);
    }
    return directory(from) + " -> " + directory(to);
  }

  private static String parent(String path) {
    return path.substring(0, Math.max(0, path.lastIndexOf('/')));
  }

  private static String name(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static String directory(String path) {
    return path.isEmpty() ? "./" : Lines.printable(path) + "/";
  }

  /// Report proposed writes separately from the file operation, which never changes blocks.
  private static void comparison(PrintStream out, JsonObject plan) {
    var fields = plan.members();
    out.print("Plan comparison " + text(fields.get("status")) + "\n");
    if (fields.get("writes") instanceof JsonInteger writes) {
      out.print(
          "  Writes "
              + writes.value()
              + ", confirmations "
              + text(fields.get("confirmations"))
              + ", releases "
              + elements(fields.get("releases")).size()
              + ", disowned "
              + text(fields.get("disowned"))
              + "\n");
    }
  }

  /// An unavailable free-space reading leaves the locked check to confirmation.
  private static boolean enoughSpace(
      PrintStream out, @Nullable JsonValue available, long required) {
    out.print("Staging space " + required + " bytes needed, " + text(available) + " available\n");
    if (available instanceof JsonInteger free && free.value() < required) {
      out.print("Refusal at . Insufficient staging space.\n");
      return false;
    }
    return true;
  }

  /// Keep each path and reason on a single line, in the order the Engine reports them.
  private static void findings(PrintStream out, String label, @Nullable JsonValue findings) {
    for (var value : elements(findings)) {
      var issue = ((JsonObject) value).members();
      out.print(label + " at " + text(issue.get("path")) + "  " + text(issue.get("reason")) + "\n");
    }
  }

  private static List<JsonValue> elements(@Nullable JsonValue value) {
    return ((JsonArray) Objects.requireNonNull(value)).elements();
  }

  private static String text(@Nullable JsonValue value) {
    if (value instanceof JsonString string) return Lines.printable(string.value());
    if (value instanceof JsonInteger integer) return Long.toString(integer.value());
    return "unavailable";
  }
}
