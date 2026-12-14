package org.assemblyengine.extension.api.lowering;

import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.space.Position;

/// Turns an element of a part kind into the parts the engine stamps at each point of the slot the
/// element binds to. The engine calls it once for each element of the kind, one call at a time. It
/// never sees the element's host or slot.
@FunctionalInterface
public interface PartLowerer {
  /// Lowers a part element.
  ///
  /// @param element the element
  /// @return its parts by their offsets from a point, facing east, as a stamp of no turns gives
  ///   them
  /// @throws LoweringRefusal when the element cannot be lowered, which refuses the element and lets
  ///   the others lower
  Map<Position, Part> lower(Element element) throws LoweringRefusal;
}
