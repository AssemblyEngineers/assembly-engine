package org.assemblyengine.engine.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/// The original block range and the value token of every written or inferred field in one row.
public record RowSource(
    Place.Position block, Place.Position end, Map<String, Place.Position> fields) {
  /// Copies the locations in declaration order.
  public RowSource {
    fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
  }
}
