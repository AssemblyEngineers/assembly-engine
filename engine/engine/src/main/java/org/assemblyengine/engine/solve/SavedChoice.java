package org.assemblyengine.engine.solve;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.SocketFacts;
import org.assemblyengine.engine.schema.Forms;

/// A saved choice depends on its declaration and the chosen word, never the other offers.
public final class SavedChoice {
  private SavedChoice() {}

  /// The identity occupies the declaration's word-list slot.
  public static JsonObject identity(SocketFacts facts) {
    return new JsonObject(Map.of("owner", new JsonString(facts.owner()),
        "name", new JsonString(facts.name().text())));
  }

  /// The word is the result of a socket read. Fixed declarations keep their original ordinal.
  public static JsonValue observed(List<String> choices, JsonObject facts, String word) {
    var socket = SocketFacts.from(facts);
    if (socket.isEmpty()) return new JsonInteger(choices.indexOf(word));
    var source = socket.orElseThrow();
    return new JsonObject(Map.of("owner", new JsonString(source.owner()),
        "name", new JsonString(source.name().text()), "word", new JsonString(word)));
  }

  /// Validate a socket identity without consulting the current lock.
  public static Optional<JsonObject> source(String type, JsonValue value) {
    if (!(value instanceof JsonObject(var fields))) return Optional.empty();
    if (!type.equals("CHOICE") || !fields.keySet().equals(Set.of("owner", "name"))
        || !validIdentity(fields)) throw SolveInputs.invalid();
    return Optional.of((JsonObject) value);
  }

  /// A captured result has either a fixed index or an exact socket and word.
  static boolean valid(JsonValue value) {
    if (value instanceof JsonInteger(long index)) return index >= 0 && index <= Integer.MAX_VALUE;
    return value instanceof JsonObject(var fields)
        && fields.keySet().equals(Set.of("owner", "name", "word"))
        && validIdentity(fields) && validWord(fields.get("word"));
  }

  private static boolean validIdentity(Map<String, JsonValue> fields) {
    return fields.get("owner") instanceof JsonString(String owner)
        && Forms.COMPONENT_ID.matcher(owner).matches() && validWord(fields.get("name"));
  }

  /// Names use the same grammar as the offered words.
  public static boolean validWord(JsonValue value) {
    return value instanceof JsonString(String word) && word.matches("[a-z][a-z0-9_]*");
  }
}
