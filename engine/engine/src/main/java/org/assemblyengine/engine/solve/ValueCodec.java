package org.assemblyengine.engine.solve;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;

/// The declaration bytes shared by the editor checkpoint and the solved envelope.
public final class ValueCodec {
  private ValueCodec() {}

  /// Preserve declaration order across a restart.
  public static JsonObject declarations(ValueDeclarations values) {
    return new JsonObject(
        Map.of(
            "publications",
                new JsonArray(
                    values.publications().stream()
                        .<JsonValue>map(p ->
                            new JsonArray(
                                List.of(
                                    new JsonString(p.member().text()),
                                    key(p.key()),
                                    new JsonInteger(p.limit()))))
                        .toList()),
            "reads",
                new JsonArray(values.reads().stream().<JsonValue>map(ValueCodec::key).toList()),
            "valuesOnly",
                new JsonArray(
                    values.valuesOnly().stream()
                        .<JsonValue>map(n -> new JsonString(n.text()))
                        .toList())));
  }

  /// Check the same limits and exact shape as a fresh registration.
  public static ValueDeclarations readDeclarations(JsonValue value) {
    try {
      var fields = ((JsonObject) value).members();
      var declarations =
          new ValueDeclarations(
              array(field(fields, "publications")).stream().map(ValueCodec::publication).toList(),
              array(field(fields, "reads")).stream().map(ValueCodec::readKey).toList(),
              array(field(fields, "valuesOnly")).stream()
                  .map(item -> new Name(text(item)))
                  .toList());
      if (!declarations(declarations).equals(value)) throw invalid();
      return declarations;
    } catch (ClassCastException | NullPointerException | ArithmeticException malformed) {
      throw invalid();
    }
  }

  /// Read a single solved slot and the limit it sets.
  private static ValueDeclarations.Publication publication(JsonValue value) {
    var row = array(value);
    if (row.size() != 3) throw invalid();
    return new ValueDeclarations.Publication(
        new Name(text(row.getFirst())), readKey(row.get(1)), number(row.getLast()));
  }

  /// Encode the defining component independently of the publishing kind.
  static JsonArray key(ValueKey key) {
    return new JsonArray(
        List.of(
            new JsonString(key.component()),
            new JsonString(key.name().text()),
            new JsonString(key.type().name().toLowerCase(Locale.ROOT)),
            new JsonInteger(key.version())));
  }

  /// Reject unknown type tags and versions outside the supported range.
  static ValueKey readKey(JsonValue value) {
    var row = array(value);
    if (row.size() != 4) throw invalid();
    var type =
        switch (text(row.get(2))) {
          case "integer" -> ValueKey.Type.INTEGER;
          case "positions" -> ValueKey.Type.POSITIONS;
          default -> throw invalid();
        };
    return new ValueKey(
        text(row.getFirst()), new Name(text(row.get(1))), type, number(row.getLast()));
  }

  static JsonValue field(Map<String, JsonValue> fields, String name) {
    var value = fields.get(name);
    if (value == null) throw invalid();
    return value;
  }

  static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }

  static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  static int number(JsonValue value) {
    return Math.toIntExact(((JsonInteger) value).value());
  }

  static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid published value evidence");
  }
}
