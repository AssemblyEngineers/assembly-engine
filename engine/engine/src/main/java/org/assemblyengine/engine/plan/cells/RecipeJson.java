package org.assemblyengine.engine.plan.cells;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;

/// Common checkpoint values and their strict readers.
final class RecipeJson {
  private RecipeJson() {}

  static JsonString string(String value) {
    return new JsonString(value);
  }

  static JsonInteger integer(long value) {
    return new JsonInteger(value);
  }

  static <T> JsonArray array(Iterable<T> values, Function<T, JsonValue> write) {
    var result = new ArrayList<JsonValue>();
    values.forEach(value -> result.add(write.apply(value)));
    return new JsonArray(result);
  }

  static JsonObject strings(Map<String, String> values) {
    var result = new LinkedHashMap<String, JsonValue>();
    values.forEach((key, value) -> result.put(key, string(value)));
    return new JsonObject(result);
  }

  static Map<String, String> readStrings(Tree node) {
    var result = new LinkedHashMap<String, String>();
    node.nameEntries().forEach((key, value) -> result.put(key, value.name()));
    return result;
  }

  static List<String> readList(Tree node) {
    return node.array().stream().map(Tree::nonEmptyString).toList();
  }

  static Optional<String> readOptional(Tree node) {
    return node.value() == JsonNull.NULL ? Optional.empty() : Optional.of(node.string());
  }

  static JsonValue position(Position at) {
    return new JsonArray(List.of(integer(at.x()), integer(at.y()), integer(at.z())));
  }

  static Position readPosition(Tree node) {
    List<Tree> axes = node.array();
    if (axes.size() != 3) throw node.mismatch("must hold three coordinates");
    return new Position(axes.get(0).integer(), axes.get(1).integer(), axes.get(2).integer());
  }

  /// Preserves a content's block, state and optional payload.
  static JsonValue content(Content content) {
    return new JsonObject(
        Map.of(
            "block", string(content.block()),
            "properties", strings(content.properties()),
            "payload",
                content
                    .optionalPayload()
                    .<JsonValue>map(RecipeJson::string)
                    .orElse(JsonNull.NULL)));
  }

  /// Checks a content through its protocol model.
  static Content readContent(Tree node) {
    node.object(List.of("block", "properties", "payload"), List.of());
    String block = node.member("block").resourceId();
    Map<String, String> properties = readStrings(node.member("properties"));
    Optional<String> payload = readOptional(node.member("payload"));
    return node.build(() ->
        payload
            .<Content>map(value -> new Content.WithPayload(block, properties, value))
            .orElseGet(() -> new Content.Plain(block, properties)));
  }
}
