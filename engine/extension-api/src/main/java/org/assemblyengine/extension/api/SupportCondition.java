package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Side;

/// A captured-support condition as a component declares it with [Registry#supportCondition]: each
/// cell of the role that an element of the kind sets leans on its neighbor on a side, and the plan
/// raises a finding unless that neighbor holds one of `blocks` or, when `sturdyFace` says so, has
/// its face toward the cell sturdy. The condition is data, which the kernel evaluates after
/// composition.
///
/// @param kind the name of an element kind of the component
/// @param role the role whose cells lean, one the component registered
/// @param side the side of each cell of the role that its neighbor is on
/// @param blocks the resource ids of the blocks the neighbor may hold
/// @param sturdyFace whether a neighbor whose face toward the cell is sturdy meets the condition
public record SupportCondition(
    Name kind, Role role, Side side, List<String> blocks, SturdyFace sturdyFace) {
  /// Whether a neighbor whose face toward the leaning cell is sturdy meets a support condition,
  /// whatever its block.
  public enum SturdyFace {
    /// Only a neighbor that holds one of the condition's blocks meets it.
    DOES_NOT_MEET,
    /// A neighbor whose face toward the cell is sturdy meets it too.
    MEETS
  }

  /// Checks the parts and copies the blocks.
  ///
  /// @throws NullPointerException when the kind, the role, the side, the list, a block or the
  ///   sturdy face is null
  public SupportCondition {
    Objects.requireNonNull(kind, "a support condition needs an element kind");
    Objects.requireNonNull(role, "a support condition needs a role");
    Objects.requireNonNull(side, "a support condition needs a side");
    blocks = List.copyOf(Objects.requireNonNull(blocks, "a support condition needs its blocks"));
    Objects.requireNonNull(sturdyFace, "a support condition needs its sturdy face");
  }
}
