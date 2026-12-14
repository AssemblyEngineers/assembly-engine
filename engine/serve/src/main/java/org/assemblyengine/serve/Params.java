package org.assemblyengine.serve;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// The parameters of a message, or of a member nested in them, read as far as `ae serve` reads
/// them: an absent value and a value that is not an object have no members.
///
/// @param value the value, or empty when the message or the member has none
record Params(Optional<JsonValue> value) {
  /// The parameters of a message that has none.
  static final Params NONE = new Params(Optional.empty());

  /// The member of this name, as parameters of its own.
  Params at(String name) {
    return new Params(member(name));
  }

  /// The member of this name, or empty when there is none.
  Optional<JsonValue> member(String name) {
    return value.flatMap(present ->
        present instanceof JsonObject object
            ? Optional.ofNullable(object.members().get(name))
            : Optional.empty());
  }

  /// Whether the member of this name is a string.
  boolean string(String name) {
    return member(name).filter(JsonString.class::isInstance).isPresent();
  }

  /// Whether the member of this name is an integer from zero.
  boolean count(String name) {
    return member(name)
        .filter(member -> member instanceof JsonInteger(long count) && count >= 0)
        .isPresent();
  }

  /// The canonical text of the member of this name, which tells two values apart exactly, or a text
  /// no present value has when it is absent.
  String text(String name) {
    return member(name)
        .map(member -> new String(CanonicalJson.write(member), StandardCharsets.UTF_8))
        .orElse("absent");
  }
}
