package org.assemblyengine.serve;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// The `initialize` result of `ae serve`: the language server's, with the namespaces `ae serve`
/// adds and their version in `capabilities.experimental.ae.serve`.
final class Capabilities {
  /// The namespaces of `ae serve`, in code point order.
  private static final List<String> NAMESPACES = List.of("job", "scene", "tool", "workspace");

  /// The version of the namespaces, raised by a change a client of this version could misread.
  private static final int PROTOCOL = 1;

  private Capabilities() {}

  /// The language server's result with the `serve` member added.
  static JsonObject withServe(JsonObject result) {
    JsonObject capabilities = object(result, "capabilities");
    JsonObject experimental = object(capabilities, "experimental");
    JsonObject ae = object(experimental, "ae");

    var namespaces = NAMESPACES.stream().<JsonValue>map(JsonString::new).toList();
    var serve =
        new JsonObject(
            Map.of("namespaces", new JsonArray(namespaces), "protocol", new JsonInteger(PROTOCOL)));
    JsonObject aeWithServe = with(ae, "serve", serve);
    JsonObject experimentalWithServe = with(experimental, "ae", aeWithServe);
    return with(result, "capabilities", with(capabilities, "experimental", experimentalWithServe));
  }

  /// A member the language server's result always has as an object.
  private static JsonObject object(JsonObject parent, String name) {
    if (parent.members().get(name) instanceof JsonObject child) {
      return child;
    }
    throw new IllegalStateException("the language server's initialize result has no " + name);
  }

  /// The object with one member set.
  private static JsonObject with(JsonObject object, String name, JsonValue value) {
    var members = new LinkedHashMap<String, JsonValue>(object.members());
    members.put(name, value);
    return new JsonObject(members);
  }
}
