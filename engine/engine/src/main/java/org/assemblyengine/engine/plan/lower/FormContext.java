package org.assemblyengine.engine.plan.lower;

import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;

/// What resolving forms reads besides the forms themselves.
///
/// @param bounds the site's bounds, which cell contributions are held to
/// @param minY the lowest y of the stored snapshot, where a ground scan ends
/// @param blocks the block the stored snapshot gives a cell, or none when it gives it no content
record FormContext(
    Box bounds, Registry registry, long minY, Function<Position, Optional<String>> blocks) {
  /// A context for forms that read no world. A read of it is a defect of the caller, which has to
  /// refuse such forms first.
  static FormContext withoutWorld(Box bounds, Registry registry) {
    return new FormContext(
        bounds,
        registry,
        bounds.min().y(),
        at -> {
          throw new EngineFault("forms-read-no-world", "a form read the cell " + at);
        });
  }

  /// The block the stored snapshot gives a cell, or none when it gives it no content.
  Optional<String> stored(Position at) {
    return blocks.apply(at);
  }
}
