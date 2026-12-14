package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;

/// A terminal-seam condition as a component declares it with [Registry#seamCondition]: the plan
/// finds the seam cell of each end of each sweep that an element of the kind lowers to, and raises
/// a finding unless an element of one of `kinds` owns that cell or it holds one of `blocks`. The
/// condition is data, which the kernel evaluates after composition.
///
/// @param kind the name of an element kind of the component
/// @param kinds the names of the element kinds whose elements may own the seam cell
/// @param blocks the resource ids of the blocks the seam cell may hold
public record SeamCondition(Name kind, List<Name> kinds, List<String> blocks) {
  /// Checks the kind and copies the lists.
  ///
  /// @throws NullPointerException when the kind, a list or an element of a list is null
  public SeamCondition {
    Objects.requireNonNull(kind, "a seam condition needs an element kind");
    kinds = List.copyOf(Objects.requireNonNull(kinds, "a seam condition needs its kinds"));
    blocks = List.copyOf(Objects.requireNonNull(blocks, "a seam condition needs its blocks"));
  }
}
