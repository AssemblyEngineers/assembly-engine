package org.assemblyengine.extension.api.lowering;

import java.util.List;
import org.assemblyengine.extension.api.Element;

/// Turns an element of a kind into forms. The engine calls it once for each element of the kind,
/// one call at a time.
@FunctionalInterface
public interface Lowerer {
  /// Lowers an element.
  ///
  /// @param element the element
  /// @return its forms, in the order they were emitted
  /// @throws LoweringRefusal when the element cannot be lowered, which refuses the element and lets
  ///   the others lower
  List<Form> lower(Element element) throws LoweringRefusal;
}
