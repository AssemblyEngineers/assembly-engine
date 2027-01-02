package org.assemblyengine.cli;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.WorldInspection;
import org.assemblyengine.engine.layout.WorldFormat;
import org.jspecify.annotations.Nullable;

/// The verdict on a world as a person reads it. Names and paths come from files anybody can write,
/// so every one of them is escaped.
final class WorldInspectionText {
  private static final String CLOSED = "There is a world here that `ae` cannot open.\n";

  private WorldInspectionText() {}

  /// Draws the verdict. Every path in it starts at the world, and some of the commands it names do
  /// not look above the current folder, so a world further up is given with its folder.
  static String of(WorldInspection.Enclosing world) {
    return of(world.verdict())
        + world
            .above()
            .map(folder -> "\nIts folder is " + Lines.printable(folder.toString()))
            .map(line -> line + "\nGo there to work on it.\n")
            .orElse("");
  }

  /// Draws the object of the Studio handshake, which does not say where the world is.
  private static String of(JsonObject verdict) {
    var fields = verdict.members();
    return switch (text(fields.get("kind"))) {
      case "world" -> world(fields);
      case "convertible" ->
          "This is the site "
              + code(fields.get("world"))
              + ".\n\n"
              + text(fields.get("reason"))
              + "\n";
      case "interrupted" -> interrupted(fields);
      default -> closed(fields);
    };
  }

  /// A world that opens can still have work that holds up every other change.
  private static String world(Map<String, JsonValue> fields) {
    var lines = new StringBuilder("This is the world " + code(fields.get("world")) + ".\n\n");
    for (var value : elements(fields.get("assemblies"))) {
      var assembly = ((JsonObject) value).members();
      var bounds = ((JsonObject) Objects.requireNonNull(assembly.get("bounds"))).members();
      lines
          .append("Assembly " + code(assembly.get("name")))
          .append(" in " + text(assembly.get("dimension")))
          .append(", from " + position(bounds.get("min")))
          .append(" to " + position(bounds.get("max")) + "\n");
    }
    if (fields.get("reason") instanceof JsonString reason) {
      lines.append("\n" + Lines.printable(reason.value()) + "\n");
    }
    if (fields.get("settlement") instanceof JsonString command) {
      lines
          .append("\nUnfinished work: " + text(fields.get("operation")))
          .append(", in " + text(fields.get("path")) + "\n")
          .append("Planning, applying, rolling back and converting have to wait. Run ")
          .append(UsageText.code(command.value()) + " to settle it.\n");
    }
    return lines.toString();
  }

  /// An unreadable conversion journal leaves its direction unknown.
  private static String interrupted(Map<String, JsonValue> fields) {
    String operation = "A conversion or its undo";
    String next = " to go on.\n";
    if (fields.get("operation") instanceof JsonString(var direction)) {
      if (direction.equals("activation")) {
        operation = "Activation";
        next = " at the world root.\n";
      } else {
        operation = direction.equals("convert") ? "A conversion" : "The undo of a conversion";
      }
    }
    return CLOSED
        + operation
        + " was interrupted: "
        + text(fields.get("path"))
        + "\nRun "
        + code(fields.get("settlement"))
        + next;
  }

  /// The reasons about the format and the features cover both a world from a newer `ae` and a
  /// damaged file, so the text leaves both open. Any other reason is a fault in the files.
  private static String closed(Map<String, JsonValue> fields) {
    String reason = text(fields.get("reason"));
    boolean newer = List.of(WorldFormat.OTHER_FORMAT, WorldFormat.OTHER_FEATURES).contains(reason);
    return CLOSED
        + text(fields.get("path"))
        + ": "
        + reason
        + "\n"
        + (newer ? "Either this world needs a newer `ae`, or the file is damaged.\n" : "");
  }

  private static String position(@Nullable JsonValue corner) {
    return elements(corner).stream()
        .map(number -> Long.toString(((JsonInteger) number).value()))
        .collect(Collectors.joining(","));
  }

  private static List<JsonValue> elements(@Nullable JsonValue list) {
    return ((JsonArray) Objects.requireNonNull(list)).elements();
  }

  private static String code(@Nullable JsonValue value) {
    return UsageText.code(text(value));
  }

  private static String text(@Nullable JsonValue value) {
    return Lines.printable(((JsonString) Objects.requireNonNull(value)).value());
  }
}
