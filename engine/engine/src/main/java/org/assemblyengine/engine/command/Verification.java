package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;

/// How the check that a build landed ended: the world holds the plan, it differs, or the check
/// could not run. A check that could not run is never a pass.
public sealed interface Verification
    permits Verification.Landed,
        Verification.Differs,
        Verification.Floating,
        Verification.NotChecked {
  /// Every cell the applied plan writes holds its content in a snapshot read after the apply
  /// finished, in its dimension, except a cell a later scoped claim retains, and the site's designs
  /// have the applied plan's model hash.
  ///
  /// @param planId the applied plan, the receipt's `plan_id`
  /// @param notChecked the id of each quality scenario whose check this build lacks and so did not
  ///   run; none while the build runs every check
  /// @param claims the cells a later scoped claim retains, which the check set aside; empty when no
  ///   written cell is claimed
  record Landed(String planId, List<String> notChecked, Optional<Claims> claims)
      implements Verification {
    /// Copies the list.
    public Landed {
      notChecked = List.copyOf(notChecked);
    }

    /// A build with no claimed cell.
    public Landed(String planId, List<String> notChecked) {
      this(planId, notChecked, Optional.empty());
    }
  }

  /// What a landed verdict set aside.
  ///
  /// @param claimed the count of written cells of the applied plan that a later scoped claim
  ///   retains; at least one
  /// @param judged the count of written cells that are not claimed and were compared; 0 when every
  ///   written cell is claimed
  record Claims(long claimed, long judged) {
    /// Checks that the report has a claimed cell.
    public Claims {
      if (claimed < 1 || judged < 0) {
        throw new EngineFault("claims-count-cells", "claimed " + claimed + ", judged " + judged);
      }
    }
  }

  /// The world is not what the plan wrote.
  ///
  /// @param planId the applied plan, the receipt's `plan_id`
  /// @param cellsDiffering the count of cells of the applied plan that the snapshot reads and that
  ///   hold other content than the plan writes there; at least one
  record Differs(String planId, long cellsDiffering) implements Verification {}

  /// Every cell the applied plan writes holds its content, and the world after the apply holds
  /// components of blocks that float, would not have before the plan and are not ones the plan
  /// showed floating. The verdict is `differs` all the same: the world is not a build that landed
  /// well.
  ///
  /// @param planId the applied plan, the receipt's `plan_id`
  /// @param physicalFindings the count of those components; at least one
  record Floating(String planId, long physicalFindings) implements Verification {
    /// Checks that the verdict has a reason.
    public Floating {
      if (physicalFindings < 1) {
        throw new EngineFault("floating-verdict-has-a-finding", "count " + physicalFindings);
      }
    }
  }

  /// The check could not run, so nothing is claimed about the world.
  ///
  /// @param findings why, in the order the causes are checked; at least one
  record NotChecked(List<Finding> findings) implements Verification {
    /// Copies the findings, and refuses a verdict that gives no reason.
    public NotChecked {
      findings = List.copyOf(findings);

      if (findings.isEmpty()) {
        throw new EngineFault("not-checked-says-why", "a verdict of not checked has no finding");
      }
    }
  }
}
