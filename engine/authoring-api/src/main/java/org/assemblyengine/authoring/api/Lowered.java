package org.assemblyengine.authoring.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// The cells a list of forms lowers to, and the points of their slots.
///
/// @param cells what each cell the forms set holds. The engine gives them by y, then z, then x.
/// @param slots each slot of the sweeps by its name. The engine gives them in code point order.
/// @since 0.2.4
public record Lowered(Map<Position, LoweredCell> cells, Map<Name, LoweredSlot> slots)
    implements Lowering {
  /// Copies both maps in their own order, so iterating either is repeatable.
  ///
  /// @throws NullPointerException when a map is null or holds null
  public Lowered {
    cells = Collections.unmodifiableMap(new LinkedHashMap<>(cells));
    slots = Collections.unmodifiableMap(new LinkedHashMap<>(slots));
    refuseNull(cells);
    refuseNull(slots);
  }

  /// Refuses a null key or value, which the ordered copies above would keep.
  private static void refuseNull(Map<?, ?> copied) {
    copied.forEach((key, value) -> {
      Objects.requireNonNull(key, "a lowering holds no null");
      Objects.requireNonNull(value, "a lowering holds no null");
    });
  }
}
