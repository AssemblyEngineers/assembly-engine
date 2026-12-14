package org.assemblyengine.canonical.json;

import java.util.Collection;

/// The depth rule shared by arrays and objects: no value nests deeper than [JsonValue#MAX_DEPTH].
final class Nesting {
  private Nesting() {}

  /// The depth of a container holding these children, refusing one deeper than the limit.
  static int depthOf(Collection<JsonValue> children) {
    int deepest = 0;
    for (JsonValue child : children) {
      deepest = Math.max(deepest, child.depth());
    }
    int depth = deepest + 1;
    if (depth > JsonValue.MAX_DEPTH) {
      throw new IllegalArgumentException(
          "a value is nested " + depth + " deep, more than " + JsonValue.MAX_DEPTH);
    }
    return depth;
  }
}
