package org.assemblyengine.engine.schema;

import java.util.List;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.space.Position;

/// Writes a cell position as the array of three integers [Tree#position] reads. The sync protocol's
/// position type has its own overload, so a writer that works on it converts nothing.
public final class PositionJson {
  private PositionJson() {}

  /// The position as its array of three integers, `[x, y, z]`.
  public static JsonValue write(Position at) {
    return array(at.x(), at.y(), at.z());
  }

  /// The sync protocol position as its array of three integers, `[x, y, z]`.
  public static JsonValue write(org.assemblyengine.sync.protocol.Position at) {
    return array(at.x(), at.y(), at.z());
  }

  private static JsonValue array(long x, long y, long z) {
    return new JsonArray(List.of(new JsonInteger(x), new JsonInteger(y), new JsonInteger(z)));
  }
}
