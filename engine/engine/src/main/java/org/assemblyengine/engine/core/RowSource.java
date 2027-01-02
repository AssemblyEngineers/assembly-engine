package org.assemblyengine.engine.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/// The original block range and the value token of every written or inferred field in one row.
public record RowSource(
    Place.Position block, Place.Position end, Map<String, Place.Position> fields) {
  /// Copies the locations in declaration order.
  public RowSource {
    fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
  }

  /// The block and its individual fields may have been supplied in different files.
  public Optional<Place.Position> start(String field) {
    return Optional.ofNullable(fields.get(field));
  }
}
