package org.assemblyengine.engine.schema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.sync.protocol.Content;

/// Reads and writes the `Content` definition that the stored snapshot, the plan cell files, the
/// fidelity records and the sync protocol share: a block state and, for a block entity, its
/// payload.
public final class Contents {
  private static final List<String> MEMBERS = List.of("block", "properties");

  private Contents() {}

  /// Reads a content from its object.
  public static Content read(Tree node) {
    node.object(MEMBERS, List.of("payload"));

    String block = node.member("block").string();
    var properties = new LinkedHashMap<String, String>();
    for (Map.Entry<String, Tree> property : node.member("properties").entries().entrySet()) {
      properties.put(property.getKey(), property.getValue().string());
    }

    Optional<String> payload = node.optional("payload").map(Tree::string);
    return payload
        .<Content>map(value -> node.build(() -> new Content.WithPayload(block, properties, value)))
        .orElseGet(() -> node.build(() -> new Content.Plain(block, properties)));
  }

  /// A content as its object, with a payload when it has one.
  public static JsonValue write(Content content) {
    var properties = new LinkedHashMap<String, JsonValue>();
    content.properties().forEach((name, value) -> properties.put(name, new JsonString(value)));

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("block", new JsonString(content.block()));
    members.put("properties", new JsonObject(properties));
    content.optionalPayload().ifPresent(data -> members.put("payload", new JsonString(data)));
    return new JsonObject(members);
  }
}
