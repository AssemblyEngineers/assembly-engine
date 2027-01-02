package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.extension.api.space.Position;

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
  /// @param gameChanges the writes that match by the leaves or soil rule alone
  record Landed(
      String planId, List<String> notChecked, Optional<Claims> claims, GameChanges gameChanges)
      implements Verification {
    /// Copies the list.
    public Landed {
      notChecked = List.copyOf(notChecked);
    }

    /// A build with no game changes.
    public Landed(String planId, List<String> notChecked, Optional<Claims> claims) {
      this(planId, notChecked, claims, GameChanges.NONE);
    }

    /// A build with no claimed cell or game changes.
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

  /// Counts of accepted leaf distance and soil changes, separate from differences.
  record GameChanges(long leaves, long soil) {
    public static final GameChanges NONE = new GameChanges(0, 0);

    /// The number of writes accepted by either rule.
    public long total() {
      return leaves + soil;
    }
  }

  /// The public block state of a differing cell. Block entity data never enters the report.
  record State(String block, Map<String, String> properties) {
    /// Copy the properties before exposing them to callers.
    public State {
      properties = Map.copyOf(properties);
    }
  }

  /// The pair of states at a mismatch. Equal states here mean the data alone differs.
  record Difference(State expected, State found) {
    /// Whether the mismatch is confined to block entity data.
    public boolean dataDiffers() {
      return expected.equals(found);
    }
  }

  /// A distinct pair, how often it occurred and its least coordinate in x, y, z order.
  record Group(Difference difference, long count, Position first) {}

  /// A differing cell in the bounded sample.
  record Cell(Difference difference, Position at) {}

  /// The world is not what the plan wrote.
  ///
  /// @param planId the applied plan, the receipt's `plan_id`
  /// @param cellsDiffering the count of cells of the applied plan that the snapshot reads and that
  ///   hold other content than the plan writes there; at least one
  /// @param groups the first 16 groups in descending count order, then by block IDs and coordinate
  /// @param groupsOmitted how many other groups there are
  /// @param cells the first 16 differences in group order, then by coordinate
  /// @param gameChanges the writes that match by the leaves or soil rule alone
  record Differs(
      String planId,
      long cellsDiffering,
      List<Group> groups,
      long groupsOmitted,
      List<Cell> cells,
      GameChanges gameChanges)
      implements Verification {
    /// Copy the two bounded lists.
    public Differs {
      groups = List.copyOf(groups);
      cells = List.copyOf(cells);
    }

    /// A count-only verdict from a caller without individual differences.
    public Differs(String planId, long cellsDiffering) {
      this(planId, cellsDiffering, List.of(), 0, List.of(), GameChanges.NONE);
    }

    /// The number of differing writes outside the sample.
    public long cellsOmitted() {
      return cellsDiffering - cells.size();
    }
  }

  /// Every cell the applied plan writes holds its content, and the world after the apply holds
  /// components of blocks that float, would not have before the plan and are not ones the plan
  /// showed floating. The verdict is `differs` all the same: the world is not a build that landed
  /// well.
  ///
  /// @param planId the applied plan, the receipt's `plan_id`
  /// @param physicalFindings the count of those components; at least one
  /// @param gameChanges the writes that match by the leaves or soil rule alone
  record Floating(String planId, long physicalFindings, GameChanges gameChanges)
      implements Verification {
    /// A build with no game changes.
    public Floating(String planId, long physicalFindings) {
      this(planId, physicalFindings, GameChanges.NONE);
    }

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
