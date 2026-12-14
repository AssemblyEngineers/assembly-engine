package org.assemblyengine.canonical.json;

import java.util.List;

/// A sequence of values, nested no deeper than the limit.
///
/// @param elements the elements in their order; copied, and none is null
public record JsonArray(List<JsonValue> elements) implements JsonValue {
  /// Copies the elements and refuses a nesting deeper than the limit.
  public JsonArray {
    elements = List.copyOf(elements);
    Nesting.depthOf(elements);
  }

  @Override
  public int depth() {
    return Nesting.depthOf(elements);
  }
}
