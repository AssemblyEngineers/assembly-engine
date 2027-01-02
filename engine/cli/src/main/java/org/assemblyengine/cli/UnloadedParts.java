package org.assemblyengine.cli;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;

/// The findings of authoring parts that could not be loaded, as the worker that read the jars sends
/// them to the command that reports them. What the worker writes to its error stream is dropped, so
/// a finding that is not sent reaches nobody.
final class UnloadedParts {
  private UnloadedParts() {}

  /// Writes the findings of a refused load, each of which names a part at its jar.
  static JsonArray message(List<Finding> findings) {
    return new JsonArray(
        findings.stream()
            .map(Finding.Named.class::cast)
            .<JsonValue>map(named ->
                new JsonObject(
                    Map.of(
                        "name",
                        new JsonString(named.name()),
                        "cause",
                        new JsonString(named.cause().text()),
                        "path",
                        new JsonString(((Place.WholeFile) named.place()).path()),
                        "reason",
                        new JsonString(named.reason()))))
            .toList());
  }

  /// Reads the findings a worker wrote.
  static List<Finding> read(JsonArray message) {
    return message.elements().stream().map(value -> finding((JsonObject) value)).toList();
  }

  /// The one finding of a part, whose code the worker leaves out since it has only one.
  private static Finding finding(JsonObject part) {
    return new Finding.Named(
        Code.AUTHORING_PART,
        Cause.valueOf(text(part, "cause").toUpperCase(Locale.ROOT)),
        new Place.WholeFile(text(part, "path")),
        text(part, "name"),
        FindingCells.NONE,
        text(part, "reason"));
  }

  private static String text(JsonObject part, String member) {
    return ((JsonString) Objects.requireNonNull(part.members().get(member))).value();
  }
}
