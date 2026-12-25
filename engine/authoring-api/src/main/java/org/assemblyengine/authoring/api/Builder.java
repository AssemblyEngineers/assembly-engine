package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// The element of the design that built the block at a position, as
/// [Problem#builders(java.util.List)] gives it.
///
/// @param element the name of the element
/// @param followsTarget whether the element's references reach the target, directly or through
///   other elements. A run of `ae solve --stale` solves such an element after the target.
public record Builder(Name element, boolean followsTarget) {
  /// Creates an answer that names an element.
  ///
  /// @throws NullPointerException when the element is null
  public Builder {
    Objects.requireNonNull(element, "element");
  }
}
